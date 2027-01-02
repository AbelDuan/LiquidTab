"""One LiquidTab tree. Local checks never contact the phone or GitHub."""
import argparse
import hashlib
import json
import os
import re
import runpy
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

from release_source import write_source, PREFIX, DISTRIBUTION

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist/candidates"
SCRATCH = Path(os.environ.get("LIQUIDTAB_TEMP", ROOT / "dist/tmp"))
APP = "io.github.offlineglass"
REPO = "big-dictator/LiquidTab"
SDK = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "D:/CodexAndroidBuild/sdk")
BT = SDK / "build-tools/37.0.0"
PY = [sys.executable, "-B"]
SIGNING = ("LIQUIDTAB_KEYSTORE", "LIQUIDTAB_KEY_ALIAS", "LIQUIDTAB_STORE_PASS", "LIQUIDTAB_KEY_PASS")


def require(ok, msg):
    if not ok:
        raise ValueError(msg)


def run(*cmd, cwd=ROOT, capture=False, **kw):
    return subprocess.run([str(x) for x in cmd], cwd=cwd, check=True,
                          stdout=subprocess.PIPE if capture else None,
                          encoding="utf-8", errors="replace", **kw).stdout


def digest(path):
    with path.open("rb") as stream:
        h = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1048576), b""):
            h.update(chunk)
        return h.hexdigest()


def properties(text):
    return dict(line.split("=", 1) for line in text.splitlines() if "=" in line and not line.startswith("#"))


def update_policy(before, **values):
    path = ROOT / DISTRIBUTION
    text = path.read_text(encoding="utf-8-sig")
    require(properties(text) == before, "Distribution settings changed. Check candidate before continuing.")
    for key, value in values.items():
        text, count = re.subn("^" + key + "=.*$", f"{key}={value}", text, flags=re.M)
        require(count == 1, "Unexpected setting " + key)
    temp = path.with_suffix(".properties.tmp")
    with temp.open("x", encoding="utf-8", newline="\n") as stream:
        stream.write(text)
    temp.replace(path)


def version_tuple(value):
    require(re.fullmatch(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)", value), "Use x.y.z")
    return tuple(map(int, value.split(".")))


def next_code(policy, version, channel, dist):
    require(channel in ("stable", "beta"), "Unknown channel")
    require(version_tuple(version) > version_tuple(policy["lastPublishedVersion"]), "Version already published")
    used = [int(d.name) for d in dist.glob("*") if d.name.isdecimal()]
    code = max(int(policy["versionCode"]), int(policy["lastPublishedCode"]), *used) + 1
    require(code <= 2100000000, "versionCode exhausted")
    return code


def check_source(root):
    run(*PY, "tools/test-offline-coverage.py", cwd=root)
    run(*PY, "tools/sync-target-versions.py", "--check", cwd=root)


def verify_certificate(report, expected):
    certs = re.findall(r"(?im)^(?:V[\d.]+ )?signer(?: #\d+)?:? certificate SHA-256 digest:\s*([a-f0-9]{64})\s*$", report)
    require({x.lower() for x in certs} == {expected}, "Unexpected signing certificate")


def audit(root, apk, policy, unsigned=False):
    require(apk.is_file(), f"Missing {apk}")
    expected = policy["version"] + ("beta" if policy["channel"] == "beta" else "")
    aapt = BT / "aapt2.exe"
    info = run(aapt, "dump", "badging", apk, capture=True)
    require(f"package: name='{APP}' versionCode='{policy['versionCode']}' versionName='{expected}'" in info
            and "application-debuggable" not in info, "Unexpected package/version or debuggable APK")
    if not unsigned:
        report = run(BT / "apksigner.bat", "verify", "--print-certs", apk, capture=True)
        verify_certificate(report, policy["certificateSha256"])
    run("pwsh", "-NoProfile", "-File", "tools/audit-liquidtab-apk.ps1", "-Apk", apk, "-Aapt2", aapt, cwd=root)
    for tool in ("audit-home-lsp-apk.py", "tests/assistant_widget_apk.py"):
        run(*PY, "tools/" + tool, apk, cwd=root)
    run(*PY, "tools/test-offline-coverage.py", "--apk", apk, cwd=root)
    print(expected, policy["versionCode"], "unsigned check" if unsigned else "signed verified", digest(apk))


def build(root):
    env = {k: v for k, v in os.environ.items() if k not in SIGNING and k not in ("GH_TOKEN", "GITHUB_TOKEN")}
    env["ANDROID_HOME"] = str(SDK)
    env.setdefault("ANDROID_NDK_HOME", str(SDK / "ndk/android-ndk-r30"))
    env.setdefault("FLUTTER_SHADER_TOOLS", str(ROOT.parents[1] / "analysis/mi-gallery-20261018/flutter-tools"))
    run(root / "gradlew.bat", ":app:assembleRelease", "--offline", "--no-parallel", "--no-daemon",
        "--max-workers=1", "-Dorg.gradle.jvmargs=-Xmx5500m -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=2",
        "-Pkotlin.compiler.execution.strategy=in-process", "--console=plain", cwd=root, env=env)
    return root / "app/build/outputs/apk/release/app-release-unsigned.apk"


def sign(unsigned, apk):
    run(BT / "apksigner.bat", "sign", "--ks", os.environ["LIQUIDTAB_KEYSTORE"],
        "--ks-key-alias", os.environ["LIQUIDTAB_KEY_ALIAS"], "--ks-pass", "env:LIQUIDTAB_STORE_PASS",
        "--key-pass", "env:LIQUIDTAB_KEY_PASS", "--v4-signing-enabled", "false", "--out", apk, unsigned)


def notes(zh, en):
    chinese, english = [p.read_text(encoding="utf-8-sig").strip() for p in (zh, en)]
    require(re.search(r"[\u4e00-\u9fff]", chinese) and re.search("[a-zA-Z]", english), "Need bilingual notes")
    return f"## 中文\n\n{chinese}\n\n## English\n\n{english}\n"


def unpack(source, directory):
    with zipfile.ZipFile(source) as archive:
        for name in archive.namelist():
            require(name.startswith(PREFIX) and "\\" not in name and ":" not in name
                    and ".." not in name.split("/") and "/.git/" not in name.lower(), "Invalid source path")
        archive.extractall(directory)
    return Path(directory) / PREFIX


def save_manifest(folder):
    entries = {f.name: digest(f) for f in sorted(folder.iterdir()) if f.is_file()}
    (folder / "SHA256SUMS.txt").write_bytes("".join(f"{v}  {k}\n" for k, v in entries.items()).encode())
    return digest(folder / "SHA256SUMS.txt")


def check_scratch():
    require(str(SCRATCH.resolve()).isascii(), "Use a short ASCII path for LIQUIDTAB_TEMP")


def prepare(args, policy):
    version = args.version or policy["version"]
    code = next_code(policy, version, args.channel, DIST)
    stable = args.channel == "stable"
    require(not stable or (args.zh and args.en), "Stable preparation requires --zh and --en")
    require(bool(args.zh) == bool(args.en), "Pass both languages together")
    text = notes(args.zh, args.en) if args.zh else None
    require(all(os.environ.get(k) for k in SIGNING), "Configure signing environment. See RELEASE.md.")
    require(Path(os.environ["LIQUIDTAB_KEYSTORE"]).is_file(), "Missing keystore")
    name = "LiquidTab-v" + version + ("" if stable else "beta")
    dest = DIST / str(code)
    DIST.mkdir(parents=True, exist_ok=True)
    SCRATCH.mkdir(parents=True, exist_ok=True)
    check_scratch()
    with tempfile.TemporaryDirectory(dir=DIST) as stage, tempfile.TemporaryDirectory(prefix="lt", dir=SCRATCH) as temp:
        private = Path(stage)
        public = private / "public"
        public.mkdir()
        if text:
            (public / "NOTES.md").write_text(text, encoding="utf-8")
        if args.cover:
            suffix = args.cover.suffix.lower()
            require(suffix in (".png", ".jpg", ".jpeg", ".webp"), "Unexpected cover format")
            shutil.copyfile(args.cover, public / ("cover" + suffix))
        run(*PY, "tools/test-offline-coverage.py", "--write-scope")
        table = public / (name + "-APP_VERSIONS.xlsx")
        sync = [*PY, "tools/sync-target-versions.py", "--apply", "--xlsx", table]
        if stable:
            sync += ["--save-snapshot", private / "device.json", "--device"]
            if args.serial:
                sync.append(args.serial)
        run(*sync)
        # Catch new adapters or resources omitted by the source allowlist before starting Gradle.
        run(*PY, "tools/tests/release-source.py")
        source = public / (name + "-source.zip")
        write_source(ROOT, source, version=version, version_code=code, channel=args.channel)
        root = unpack(source, temp)
        check_source(root)
        run(*PY, "tools/sync-target-versions.py", "--check", "--xlsx", table, cwd=root)
        apk = public / (name + ".apk")
        sign(build(root), apk)
        actual = properties((root / DISTRIBUTION).read_text(encoding="utf-8"))
        require(actual == dict(policy, version=version, versionCode=str(code), channel=args.channel),
                "Unexpected archive policy")
        audit(root, apk, actual)
        mapping = root / "app/build/outputs/mapping/release/mapping.txt"
        if mapping.exists():
            shutil.copyfile(mapping, private / "mapping.txt")
        (private / "prepared.txt").write_text(save_manifest(public), encoding="ascii")
        require(not dest.exists(), f"Already reserved {code}")
        private.rename(dest)
        update_policy(policy, versionCode=code, version=version, channel="beta")
        print("Prepared locally", dest, digest(dest / "public" / apk.name))


def verify_manifest(public):
    files = sorted(public.iterdir())
    require(all(p.is_file() and not p.is_symlink() for p in files), "Unexpected file in candidate")
    manifest = public / "SHA256SUMS.txt"
    expected = "".join(f"{digest(p)}  {p.name}\n" for p in files if p != manifest)
    require(expected and manifest.read_text(encoding="utf-8") == expected, "Candidate changed")
    return digest(manifest)


def acceptance(info, policy, accepted, apk_hash, receipt, manifest_hash):
    require(info["channel"] == "stable", "Cannot publish beta")
    require(info["versionCode"] == policy["versionCode"] and
            int(info["versionCode"]) > int(policy["lastPublishedCode"]) and
            version_tuple(info["version"]) > version_tuple(policy["lastPublishedVersion"]),
            "Candidate stale or already published")
    require(accepted.lower() == apk_hash and receipt == f"{apk_hash} {manifest_hash}",
            "Requires the installed and accepted APK, notes, table and source")


def install(apk, serial):
    sync = runpy.run_path(str(ROOT / "tools/sync-target-versions.py"))
    adb = sync["adb"]
    devices = ""
    try:
        devices = adb("devices", "-l")
        online = re.findall(r"^(\S+)[ \t]+device(?:[ \t]|\r?$)", devices, re.M)
        if not serial and len(online) == 1:
            serial = online[0]
        require(serial in online, "Select exactly one connected device")
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        raise ValueError(f"{exc}\n{devices}\nTest-Path {sync['ADB']} = {sync['ADB'].is_file()}") from exc
    device = ["-s", serial]
    result = run(*sync["SERVER"], *device, "install", "-r", apk, capture=True, timeout=180)
    require("Success" in result.splitlines(), result)
    paths = adb(*device, "shell", "pm", "path", APP).splitlines()
    base, = [line[8:] for line in paths if line.startswith("package:") and line.endswith("/base.apk")]
    require(re.fullmatch(r"/data/app/[\w=./~+-]+", base), "Unexpected APK path")
    require(adb(*device, "shell", "sha256sum", base).split()[0] == digest(apk), "Device digest mismatch")


def publish(root, public, info):
    # Work only in a fresh checkout. The developer branch, working tree and index stay untouched.
    gh = shutil.which("gh")
    require(gh, "Install GitHub CLI and authenticate before publication")
    run(gh, "auth", "status", "--hostname", "github.com", capture=True)
    tag = "v" + info["version"]
    with tempfile.TemporaryDirectory(prefix="ltgit") as folder:
        checkout = Path(folder)
        run("git", "clone", "--no-checkout", "--depth=1", f"https://github.com/{REPO}.git", checkout)

        def git(*args, **kw):
            return run("git", "-c", "core.autocrlf=false", *args, cwd=checkout, **kw)

        branch = git("symbolic-ref", "--short", "HEAD", capture=True).strip()
        git("read-tree", "HEAD")
        # Replace managed sources only. Preserve repository-only history, workflows and media.
        old = git("ls-files", "-z", "--", "app/src/main", "app/src/debug", "app/src/paused",
                  "xposed-stubs/src/main", ":(exclude)**/*.md", capture=True)
        if old:
            git("update-index", "--force-remove", "-z", "--stdin", input=old)
        with zipfile.ZipFile(next(public.glob("*-source.zip"))) as source:
            paths = [n[len(PREFIX):] for n in source.namelist()]
        for name in paths:
            path = checkout / name
            path.parent.mkdir(exist_ok=True, parents=True)
            shutil.copyfile(root / name, path)
        git("add", "-f", "--pathspec-from-file=-", "--pathspec-file-nul", input="\0".join(paths) + "\0")
        git("update-index", "--chmod=+x", "gradlew")
        tree = git("write-tree", capture=True).strip()
        same = tree == git("rev-parse", "HEAD^{tree}", capture=True).strip()
        if not same:
            git("commit", "-m", f"LiquidTab {tag}")
        commit = git("rev-parse", "HEAD", capture=True).strip()
        remote = git("ls-remote", "origin", f"refs/tags/{tag}", capture=True).split()
        if remote:
            require(remote[0] == commit and same, "Existing tag differs. No overwrite.")
        else:
            git("tag", tag)
            git("push", "--atomic", "origin", f"HEAD:refs/heads/{branch}", f"refs/tags/{tag}")
    assets = list(public.iterdir())
    repo = ["--repo", REPO]
    existing = json.loads(run(gh, "release", "list", *repo, "--limit", "100",
                              "--json", "tagName", capture=True))
    if not any(r["tagName"] == tag for r in existing):
        run(gh, "release", "create", tag, *repo, "--verify-tag", "--draft",
            "--title", "LiquidTab " + tag, "--notes-file", public / "NOTES.md")

    def view():
        data = json.loads(run(gh, "release", "view", tag, *repo, "--json", "assets,body,isDraft,url", capture=True))
        require(data["body"].strip().replace("\r\n", "\n") == (public / "NOTES.md").read_text(encoding="utf-8").strip(),
                "Remote release notes differ")
        remote = {a["name"]: a.get("digest") for a in data["assets"]}
        if any(not value for value in remote.values()):
            # Some CLI versions omit digests. Compare the downloaded draft files
            # without ever replacing a local candidate.
            with tempfile.TemporaryDirectory(dir=SCRATCH) as trial:
                run(gh, "release", "download", tag, *repo, "--dir", trial)
                copies = {p.name: "sha256:" + digest(p) for p in Path(trial).iterdir()}
                require(copies.keys() == remote.keys(), "Incomplete verification download")
                remote = copies
        return data, remote

    expected = {p.name: "sha256:" + digest(p) for p in assets}
    data, uploaded = view()
    require(uploaded.items() <= expected.items(), "Unrecognized or modified remote asset")
    missing = [p for p in assets if p.name not in uploaded]
    if missing:
        require(data["isDraft"], "Cannot overwrite an existing release")
        run(gh, "release", "upload", tag, *repo, *missing)
        data, uploaded = view()
    require(uploaded == expected, "Uploaded digests do not match")
    if data["isDraft"]:
        run(gh, "release", "edit", tag, *repo, "--draft=false")
    data, uploaded = view()
    require(not data["isDraft"] and uploaded == expected, "Cannot verify release")
    print(data["url"])


def promote(args, policy):
    folder = DIST / str(args.code)
    public = folder / "public"
    manifest_hash = verify_manifest(public)
    require((folder / "prepared.txt").read_text(encoding="ascii") == manifest_hash, "Not the original candidate")
    apk, = public.glob("*.apk")
    source, = public.glob("*-source.zip")
    receipt = folder / "installed.txt"
    apk_hash = digest(apk)
    SCRATCH.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="ltverify", dir=SCRATCH) as temp:
        root = unpack(source, temp)
        info = properties((root / DISTRIBUTION).read_text(encoding="utf-8"))
        require(info["versionCode"] == str(args.code) and info["certificateSha256"] == policy["certificateSha256"],
                "Wrong candidate or certificate")
        if args.command == "publish":
            acceptance(info, policy, args.accepted_sha256, apk_hash, receipt.read_text().strip(), manifest_hash)
            require((public / "NOTES.md").is_file(), "Missing release notes")
        audit(root, apk, info)
        require(verify_manifest(public) == manifest_hash, "Candidate changed during audit")
        if args.command == "install":
            install(apk, args.serial)
            receipt.write_text(f"{apk_hash} {manifest_hash}\n", encoding="utf-8")
            print("Installed. Visual acceptance pending.", apk_hash)
        else:
            publish(root, public, info)
            major, minor, patch = version_tuple(info["version"])
            update_policy(policy, lastPublishedCode=args.code, lastPublishedVersion=info["version"],
                          version=f"{major}.{minor}.{patch + 1}", versionCode=args.code + 1, channel="beta")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command")
    local = commands.add_parser("check", help="Offline, no writes or device access")
    local.add_argument("--apk", type=Path)
    local.add_argument("--unsigned", action="store_true", help="Local verification only")
    prep = commands.add_parser("prepare", help="Build a local signed candidate, never install or publish")
    prep.add_argument("--channel", choices=("beta", "stable"), required=True)
    prep.add_argument("--version")
    prep.add_argument("--serial")
    for key in ("zh", "en", "cover"):
        prep.add_argument("--" + key, type=Path)
    test = commands.add_parser("install", help="Install and verify one local candidate")
    test.add_argument("code", type=int)
    test.add_argument("--serial")
    upload = commands.add_parser("publish", help="Push approved source, tag and GitHub release")
    upload.add_argument("code", type=int)
    upload.add_argument("--accepted-sha256", required=True)
    args = parser.parse_args(argv or ["check"])
    policy = properties((ROOT / DISTRIBUTION).read_text(encoding="utf-8-sig"))
    if args.command == "check":
        check_source(ROOT)
        if args.apk:
            audit(ROOT, args.apk.resolve(), policy, args.unsigned)
    elif args.command == "prepare":
        prepare(args, policy)
    else:
        promote(args, policy)


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except (OSError, ValueError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
