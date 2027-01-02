"""Create a deterministic LiquidTab source ZIP from the live project, without using Git's index."""
import ast
import re
import stat
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

PREFIX = "LiquidTab-source/"
MAIN = "app/src/main"
JAVA = MAIN + "/java/io/github/offlineglass"
ADAPTERS = JAVA + "/hook/adapters"
HOME = ADAPTERS + "/mi_home/native"
GALLERY = ADAPTERS + "/mi_gallery/native"
DISTRIBUTION = "app/distribution.properties"

# Include the actual build inputs. In particular neither a checkout of HEAD
# nor a recursive copy of app/ is representative of the development tree.
FILES = """
.gitignore LICENSE NOTICE.md README.md RELEASE.md THIRD_PARTY_ASSETS.md licenses/Apache-2.0.txt
build.gradle.kts settings.gradle.kts gradle.properties gradlew gradlew.bat
gradle/wrapper/gradle-wrapper.jar gradle/wrapper/gradle-wrapper.properties
app/build.gradle.kts app/distribution.properties app/xposed-scope.list
app/proguard-rules.pro app/proguard-systemui.pro app/proguard-exclude-systemui.pro
app/src/debug/AndroidManifest.xml app/src/main/AndroidManifest.xml xposed-stubs/build.gradle.kts
docs/APP_VERSIONS.md design/适配页面与控件性能核查.md
tools/audit-home-lsp-apk.py tools/audit-liquidtab-apk.ps1 tools/build-gallery-material.py
tools/compact_glasmio.py tools/test-offline-coverage.py tools/sync-target-versions.py
tools/release_source.py tools/release.py tools/tests/assistant_widget_apk.py tools/tests/release-source.py
tools/tests/test_release.py tools/tests/test_sync_target_versions.py tools/verify-adapter-workspaces.ps1
tools/tests/GalleryFooterTest.cpp tools/tests/GalleryMenuTest.cpp tools/tests/GalleryMenuMotionTest.cpp
tools/tests/GalleryMenuContourTest.cpp tools/tests/GalleryMenuRestTest.cpp
""".split()

RESOURCES = """
assets/flutter_engine_license.txt assets/manager_tabs.ttf assets/taobao/cart-controller.js
assets/mi_gallery_bridge/libliquidtab_gallery.so assets/mi_gallery_bridge/loader
resources/META-INF/xposed/java_init.list resources/META-INF/xposed/native_init.list resources/META-INF/xposed/module.prop
res/drawable/cc_media_cover_note.xml res/drawable/ic_liquidtab_monochrome.xml
res/drawable-nodpi/bilibili_search_contributor.jpg res/drawable-nodpi/donation_qr.png
res/drawable-nodpi/glasmio_contributor.jpg res/drawable-nodpi/ic_liquidtab_foreground.png
res/drawable-nodpi/ic_xiaomi_hyperos.png res/drawable-nodpi/module_author.jpg
res/drawable-nodpi/topbar_layout_contributor.jpg res/mipmap-anydpi/ic_launcher.xml
res/mipmap-anydpi/ic_launcher_round.xml res/values/arrays.xml res/values/colors.xml
res/values/strings.xml res/values/styles.xml
""".split()


def _checked(path, directory=False):
    mode = path.lstat()
    expected = stat.S_ISDIR if directory else stat.S_ISREG
    if not expected(mode.st_mode) or getattr(mode, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
        raise ValueError(f"Refusing link or special file: {path}")
    return path


def _jobs(source):
    """Read the launcher's selected source/assembly pairs without running its build."""
    tree = ast.parse(source)
    jobs, = [node.value for node in tree.body if isinstance(node, ast.Assign)
             and any(isinstance(t, ast.Name) and t.id == "jobs" for t in node.targets)]
    roots = {"P": HOME + "/payload", "I": HOME + "/inprocess", "N": HOME}
    if not isinstance(jobs, ast.List) or not jobs.elts:
        raise ValueError("Missing launcher build inputs")
    for job in jobs.elts:
        _, source, assembly = job.elts
        for item in (source, assembly):
            if isinstance(item, ast.Constant) and item.value is None and item is assembly:
                continue
            if not (isinstance(item, ast.BinOp) and isinstance(item.op, ast.Div)
                    and isinstance(item.left, ast.Name) and item.left.id in roots
                    and isinstance(item.right, ast.Constant)
                    and re.fullmatch(r"[a-zA-Z0-9_]+\.(?:cpp|c|S)", item.right.value)):
                raise ValueError("Unexpected launcher input; review the source allowlist")
            yield roots[item.left.id] + "/" + item.right.value


def _inputs(project):
    # Check each ancestor before traversing it. Don't descend into analysis,
    # trash, personal workspace trees or generated directories even for listing.
    checked = {project}

    def directory(path):
        if path not in checked:
            directory(path.parent)
            checked.add(_checked(path, directory=True))
        return path

    def file(name):
        path = project / name
        directory(path.parent)
        return _checked(path)

    def matching(folder, pattern):
        names = [folder + "/" + p.name for p in directory(project / folder).iterdir()
                 if re.fullmatch(pattern, p.name)]
        if not names:
            raise ValueError(f"No build inputs in {folder}")
        return names

    names = set(FILES)
    names.update(MAIN + "/" + item for item in RESOURCES)
    for folder in ("assets/mi_market_icons", "resources/mi_market_icons"):
        names.update(matching(MAIN + "/" + folder, r"(home|game|mine|rank)_(normal|selected)_(light|dark)\.(png|webp)"))
    names.update(matching(MAIN + "/assets/tiktok", r"((friends|home|inbox|profile)(_fill)?|publish)\.png"))
    names.update(matching(MAIN + "/assets/weibo", r"tabbar_(icon_)?(home|message|profile|video|discover)(?:_center)?(?:_highlighted|_normal)?(?:_dark)?_v2\.(png|webp)"))
    names.update(matching(MAIN + "/resources/qq_icons", r"(contact|dynamic|message)_(normal|selected)\.png"))
    stubs = "xposed-stubs/src/main/java/de/robv/android/xposed"
    names.update(stubs + "/" + stub + ".java" for stub in
                 "IXposedHookLoadPackage XC_MethodHook XposedBridge XposedHelpers XSharedPreferences callbacks/XC_LoadPackage".split())
    registry = file(JAVA + "/targets/TargetSpecRegistry.kt").read_text(encoding="utf-8-sig")
    owners = set(re.findall(r"\bio\.github\.offlineglass\.hook\.adapters\.([a-z0-9_]+)\.", registry))
    if not {"mi_home", "mi_gallery", "personalassistant"} <= owners or owners & {"network", "vpn", "netpilot", "xjtu", "xiaoai"}:
        raise ValueError("Invalid distribution targets")
    owners.update("dialogs shortfeed bilibili_ambient bilibili_island mi_navigation home_glass xhs/glasmio".split())
    folders = "config hook hook/compat hook/compat/callbacks hook/glasmio hook/navigation hook/topbar hook/adapters rendering targets ui ui/ios"
    names.update({JAVA + "/LiquidTabApplication.kt", JAVA + "/MainActivity.kt"})
    for folder in [JAVA + "/" + f for f in folders.split()] + [ADAPTERS + "/" + f for f in owners]:
        names.update(matching(folder, r"[A-Za-z][A-Za-z0-9_]*\.(kt|java)"))

    # Only active native jobs, their contract data and shader sources. No
    # historical loaders, engine dumps or prebuilt launcher payloads.
    builder = HOME + "/inprocess/build.py"
    names.update(_jobs(file(builder).read_bytes()))
    names.update(HOME + "/" + n for n in """
        compile_desktop_shader.py DesktopGlasmioOptics.kt native_contour.glsl resolve_contract.py
        payload/kyant_folder_scene.frag inprocess/build.py inprocess/engine_consumers.py
        inprocess/engine_contract.py inprocess/engine_contracts.json inprocess/engine_field_roles.json
        inprocess/engine_removed_probe_evidence.json inprocess/engine_rewrite_evidence.json
        inprocess/xz/COPYING
    """.split())
    for folder in (HOME, HOME + "/payload", HOME + "/inprocess"):
        names.update(matching(folder, r"[a-zA-Z0-9_]+(?:\.generated)?\.(h|inc)"))
    names.update(matching(HOME + "/inprocess/xz", r"xz[a-z0-9_]*\.(c|h)"))
    names.update(matching(GALLERY, r"gallery(?:_[a-z0-9_]+)?(?:\.generated)?\.(cpp|c|S|h|frag)"))
    return [(name, file(name)) for name in sorted(names)]


def _public_properties(data, name, overrides):
    # Drop workstation paths, global signing options, credentials and comments.
    gradle = name == "gradle.properties"
    allowed = set(("android.useAndroidX android.suppressUnsupportedCompileSdk "
                   "android.experimental.enableNewResourceShrinker.preciseShrinking "
                   "org.gradle.jvmargs org.gradle.parallel org.gradle.caching org.gradle.vfs.watch "
                   "kotlin.code.style" if gradle else
                   "version channel versionCode lastPublishedCode lastPublishedVersion certificateSha256 "
                   "hyperOsScopes pausedPackages retiredPackages").split())
    entries = {}
    for line in data.decode("utf-8-sig").splitlines():
        key, sep, value = line.partition("=")
        key = key.strip()
        if not sep or key not in allowed:
            continue
        value = value.strip()
        pattern = r"-Xmx\d+[mMgG] -Dfile.encoding=UTF-8" if key == "org.gradle.jvmargs" else r"[\w.,-]+"
        if key in entries or not re.fullmatch(pattern, value, re.ASCII):
            raise ValueError(f"Review {key} in {name}")
        entries[key] = value
    if not gradle:
        if entries.keys() != allowed:
            raise ValueError("Incomplete distribution settings")
        entries.update(overrides)
    return "".join(f"{k}={v}\n" for k, v in entries.items()).encode()


def write_source(project: Path, output: Path, *, version=None, version_code=None, channel=None):
    """Write a new archive without changing the working tree or overwriting a previous snapshot."""
    overrides = {}
    if any(value is not None for value in (version, version_code, channel)):
        if (channel not in ("beta", "stable") or not re.fullmatch(r"\d+\.\d+\.\d+", str(version), re.ASCII)
                or not re.fullmatch(r"[1-9][0-9]*", str(version_code)) or int(version_code) > 2_100_000_000):
            raise ValueError("Supply version, version_code and channel together")
        overrides = dict(version=version, versionCode=version_code, channel=channel)
    paths = _inputs(Path(project).resolve(strict=True))
    output = Path(output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with output.open("xb") as stream:
        try:
            with ZipFile(stream, "w") as archive:
                for name, path in paths:
                    content = path.read_bytes()
                    if name in ("gradle.properties", DISTRIBUTION):
                        content = _public_properties(content, name, overrides)
                    if re.search(rb"-----BEGIN [A-Z ]*PRIVATE KEY-----|github_pat_[A-Za-z0-9_]{30,}|gh[pousr]_[A-Za-z0-9]{32,}", content):
                        raise ValueError(f"Unexpected signing or access material in {name}")
                    if name.startswith(JAVA + "/") and name.endswith((".java", ".kt")):
                        package = name.removeprefix(MAIN + "/java/").rsplit("/", 1)[0].replace("/", ".")
                        if name == HOME + "/DesktopGlasmioOptics.kt":
                            package = package.removesuffix(".native")
                        declared = re.search(rb"(?m)^package\s+([\w.]+)", content)
                        if not declared or declared.group(1) != package.encode("ascii"):
                            raise ValueError(f"Unexpected source package: {name}")
                    if name.startswith("app/") and name.endswith((".java", ".kt", ".xml", ".js", ".list")):
                        if re.search(rb"com\.miui\.voiceassist|adapters\.xiaoai|com\.supwisdom\.xjtu|"
                                     rb"io\.github\.(netpilot|offlineglass\.(network|vpn))|"
                                     rb"TikTokRegion(Spoof|Hooks)|NetworkHookEntry|PrivateNetworkFeature", content):
                            raise ValueError(f"Inactive or unrelated target in {name}")
                    info = ZipInfo(PREFIX + name)  # stable order, timestamp and POSIX permissions
                    info.create_system = 3
                    info.external_attr = (0o100755 if name == "gradlew" else 0o100644) << 16
                    archive.writestr(info, content, compress_type=ZIP_DEFLATED, compresslevel=4)
        except BaseException:
            stream.close()
            output.unlink(missing_ok=True)
            raise
    return output
