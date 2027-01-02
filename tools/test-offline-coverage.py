"""Derive the standard scope from active targets and audit either distribution channel."""
import argparse
import re
import runpy
import zipfile
from pathlib import Path


ROOT = Path(__file__).resolve().parent.parent
JAVA = ROOT / "app/src/main/java/io/github/offlineglass"
ADAPTERS = JAVA / "hook/adapters"
DOCUMENT = ROOT / "design/适配页面与控件性能核查.md"


def read(path):
    return path.read_text(encoding="utf-8-sig")


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def quoted(text):
    return re.findall(r'"(\w+)"', text)


def shared_constants():
    constants = {}
    for source in ["ConfigContract", "WallpaperSwitches"]:
        text = read(JAVA / "config" / (source + ".kt"))
        for key, value in re.findall(r'const val (\w+)\s*=\s*"([^"]+)"', text):
            constants[source + "." + key] = value
    return constants


def targets():
    registry = read(JAVA / "targets/TargetSpecRegistry.kt")
    catalog = read(JAVA / "targets/AppCatalog.kt")
    order = quoted(registry.split("listOf(", 1)[1].split(").mapNotNull", 1)[0])
    archived = set(quoted(catalog.split("archivedKeys = setOf(", 1)[1].split(")", 1)[0]))
    require(order and len(order) == len(set(order)) and archived <= set(order), "Check registry order and archive")
    constants = shared_constants()
    mapped = {}
    for key, rhs, owner in re.findall(
        r'^\s*"(\w+)",\s*([^\n]+?)\s*->.*?\.hook\.adapters\.(\w+)\.', registry, re.M
    ):
        if key in archived:
            continue
        require(key not in mapped, "Duplicate registration for " + key)
        package = rhs.strip('"') if rhs.count('"') == 2 else constants.get(rhs)
        require(package and (ADAPTERS / owner).is_dir(), "Unresolved owner for " + key)
        mapped[key] = package, owner
    require(set(mapped) == set(order) - archived, "Target lookup and display order disagree")
    return {key: mapped[key] for key in order if key in mapped}


def verify_declarations():
    """Check the actual Kotlin identifiers, including shared adapters and imported constants."""
    registry = read(JAVA / "targets/TargetSpecRegistry.kt")
    shared = shared_constants()
    expected = {}
    for key, pkg, owner, field in re.findall(
            r'^\s*"(\w+)",\s*([^\n]+?)\s*->.*?\.hook\.adapters\.(\w+)\.(\w+)', registry, re.M):
        name = owner, field
        require(name not in expected, f"Duplicate target field {name}")
        primary = pkg.split(",", 1)[0].strip()
        expected[name] = key, shared.get(primary, primary.strip('"'))
    actual = {}
    for folder in ADAPTERS.iterdir():
        if not folder.is_dir():
            continue
        constants = shared.copy()
        fields = []
        for path in folder.glob("*.kt"):
            text = read(path)
            for name in re.findall(r'import io\.github\.offlineglass\.config\.(\w+\.\w+)', text):
                if name in shared:
                    constants[name.split(".")[-1]] = shared[name]
            for key, value in re.findall(r'const val (\w+)\s*=\s*"([^"]+)"', text):
                constants[key] = constants[path.stem + "." + key] = value
            fields += re.findall(r'val (\w+)(?:\s*:\s*TargetSpec)?\s*=\s*TargetSpec\(\s*(?:key\s*=\s*)?([^,]+),'
                                 r'\s*(?:packageName\s*=\s*)?([^,]+),', text)
        for field, key, pkg in fields:
            name = folder.name, field
            require(name not in actual, f"Duplicate declaration {name}")
            actual[name] = constants.get(key, key.strip('"')), constants.get(pkg, pkg.strip('"'))
    drift = expected.items() ^ actual.items()
    require(not drift, f"Registry and Kotlin declarations differ: {sorted(drift)}")
    signals = re.findall(r'hook\.adapters\.(\w+)\.hookSignals', read(ADAPTERS / "TargetHookSignalsRegistry.kt"))
    require(len(signals) == len(set(signals)) and all((ADAPTERS / name / "HookSignals.kt").is_file()
            for name in signals), "Duplicate or missing adapter hook signals")


def scope(data, expected, name):
    actual = [s.strip() for s in data.splitlines() if s.strip() and not s.startswith("#")]
    require(len(actual) == len(set(actual)), "Duplicate package in " + name)
    require(set(actual) == expected, f"{name} disagrees with owners: {sorted(expected ^ set(actual))}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, help="Standard beta or stable APK")
    parser.add_argument("--write-scope", action="store_true", help="Refresh the Gradle scope input from the catalog")
    parser.add_argument("--backup", type=Path, help="Optional pre-optimization project source zip")
    args = parser.parse_args()
    active = targets()
    verify_declarations()
    rows = re.findall(r"^\| .+? \| `(\w+)` \| `([^`]+)` \| ([^|]+) \| ([^|]+) \|$", read(DOCUMENT), re.M)
    require(len(rows) == len(active) and {r[0] for r in rows} == set(active),
            "Add or update a distinct page and control review row for each registered app")
    for key, package, work, check in rows:
        require(package == active[key][0] and work.strip() and check.strip(), "Check review row " + key)
    # Theme selection lives in the AOD editor. The Android and interconnect
    # services are additional consumers, not two extra manager entries.
    expected = {v[0] for k, v in active.items() if k != "mi_personalization"} | {"android", "com.milink.service"}
    policy = dict(line.split("=", 1) for line in read(ROOT / "app/distribution.properties").splitlines()
                  if line and not line.startswith("#"))
    inactive = set((policy["pausedPackages"] + "," + policy["retiredPackages"]).split(","))
    hyper = set(policy["hyperOsScopes"].split(","))
    require(not (inactive & (expected | {v[0] for v in active.values()})), "Inactive target registered")
    require({"com.miui.home", "com.miui.gallery", "com.miui.personalassistant",
             "com.android.systemui", "android", "com.milink.service"} <= hyper <= expected,
            "Invalid HyperOS scope or missing Gallery/Assistant")
    require(active.get("mi_gallery") == ("com.miui.gallery", "mi_gallery"), "Gallery registration missing")
    template = ROOT / "app/xposed-scope.list"
    if args.write_scope:
        ordered = [p for p in read(template).splitlines() if p in expected] if template.exists() else []
        ordered = list(dict.fromkeys(ordered)) + sorted(expected - set(ordered))
        output = ("\n".join(ordered) + "\n").encode()
        if not template.exists() or template.read_bytes() != output:
            template.write_bytes(output)
    scope(read(template), expected, "source")
    if args.apk:
        with zipfile.ZipFile(args.apk) as archive:
            scope(archive.read("assets/liquidtab_hyperos_scope").decode(), hyper, "HyperOS")
            for path in ["META-INF/xposed/scope.list", "assets/xposed_scope"]:
                scope(archive.read(path).decode("utf-8-sig"), expected - hyper, path)
            for filename in ("loader", "libliquidtab_gallery.so"):
                asset = "assets/mi_gallery_bridge/" + filename
                data = archive.read(asset)
                require(data.startswith(b"\x7fELF") and data == (ROOT / "app/src/main" / asset).read_bytes(),
                        "Missing, invalid or stale Gallery payload: " + filename)
            descriptors = runpy.run_path(str(ROOT / "tools/tests/assistant_widget_apk.py"))["class_descriptors"]
            missing = {b"Lio/github/offlineglass/hook/adapters/mi_gallery/" + name + b";"
                       for name in (b"GalleryRootHost", b"GalleryFramePulse", b"GalleryStartupReceiver")}
            for item in archive.namelist():
                if re.fullmatch(r"classes\d*\.dex", item):
                    dex = archive.read(item)
                    require(not any(pkg.encode() in dex for pkg in inactive) and b"/adapters/xiaoai/" not in dex,
                            "Inactive adapter compiled into " + item)
                    missing.difference_update(descriptors(dex))
            require(not missing, f"Missing Gallery entry points: {missing}")
    # The common installer registers back handling only for adapters declaring that capability.
    for owner in sorted({o for _, o in active.values()}):
        files = [read(p) for p in (ADAPTERS / owner).rglob("*.kt")]
        for body in files:
            if "override fun isOpticalSurfaceTab(" in body:
                require(re.search(r"override val uses(?:OpticalSurfacePipeline|DirectOpticalBackdropMode)\s*=\s*true", body),
                        "Optical tab needs its hybrid shader capability in " + owner)
        if any("override fun handleSystemBack(" in body for body in files):
            require(any(re.search(r"override val (handlesNavigationBack\s*=\s*true|backPeekDurationMs\s*=\s*[1-9])", body)
                        for body in files), "No back subscription for " + owner)
    if args.backup:
        with zipfile.ZipFile(args.backup) as archive:
            names = set(archive.namelist())
            modified = set()
            for p in ADAPTERS.rglob("*"):
                if p.suffix not in {".java", ".kt", ".cpp", ".h"} or not p.is_file():
                    continue
                rel = p.relative_to(ROOT).as_posix()
                if rel not in names or archive.read(rel) != p.read_bytes():
                    modified.add(p.relative_to(ADAPTERS).parts[0])
            shared = {"mi_calendar": "mi_navigation", "mi_clock": "mi_navigation",
                      "securitycore": "dialogs", "permissiondialog": "dialogs"}
            for key, (_, owner) in active.items():
                require(owner in modified or shared.get(owner) in modified, "Review unchanged paths for " + key)
    print(f"PASS {len(active)} active targets, {len(expected)} scope packages, back subscriptions and review rows")
    print("Static coverage only. Use real first-frame, exit and collapse measurements for acceptance.")


if __name__ == "__main__":
    main()
