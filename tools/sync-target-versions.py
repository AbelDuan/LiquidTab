"""Sync informational app versions and render the public table. No device access by default."""
import argparse
import html
import io
import json
import re
import runpy
import subprocess
import sys
import tempfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/java/io/github/offlineglass/ui/AppVersions.kt"
TABLE = ROOT / "docs/APP_VERSIONS.md"
ADB = Path(r"D:\platform-tools\adb.exe")
SERVER = [str(ADB), "-H", "127.0.0.1", "-P", "5037"]
VERSION = re.compile(r"OS(\d+\.\d+\.\d+)(?:\.|$)")
ENTRY = re.compile(r'    "([\w.]+)" to ("(?:[^"\\]|\\.)*"),(?:\s*//.*)?')
HEADERS = ("分类 / Group", "应用 / App", "适配版本 / Version", "包名 / Package")


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate key {key!r}")
        result[key] = value
    return result


def catalog():
    coverage = runpy.run_path(str(ROOT / "tools/test-offline-coverage.py"))
    registry = coverage["targets"]()
    reviews = coverage["DOCUMENT"].read_text(encoding="utf-8-sig")
    labels = unique(((key, package), label.strip()) for label, key, package in re.findall(
        r"^\| ([^|]+) \| \x60(\w+)\x60 \| \x60([A-Za-z0-9_.]+)\x60 \|", reviews, re.M))
    names = unique((pkg, labels[key, pkg]) for key, (pkg, _) in registry.items())
    require(all(re.fullmatch(r"[A-Za-z0-9_]+(?:\.[A-Za-z0-9_]+)+", p) for p in names),
            "Invalid package in target registry")
    settings = (ROOT / "app/distribution.properties").read_text(encoding="utf-8-sig")
    policy = unique((key, {v.strip() for v in values.split(",") if v.strip()})
                    for key, values in re.findall(r"^(\w+)\s*=(.*)$", settings, re.M))
    require(names.keys().isdisjoint(policy["pausedPackages"] | policy["retiredPackages"]),
            "Paused/retired package still active")
    # Theme selection is a manager entry hosted by the same HyperOS adapter,
    # not a separate LSPosed scope.
    owners = {owner for pkg, owner in registry.values() if pkg in policy["hyperOsScopes"]}
    return names, {pkg for pkg, owner in registry.values() if owner in owners}


def adb(*args):
    result = subprocess.run([*SERVER, *args], capture_output=True, timeout=30)
    if result.returncode:
        raise ValueError((result.stdout + result.stderr).decode("utf-8", "replace"))
    return result.stdout.decode("utf-8")


def active_version(dump, package):
    # Updated system apps may have a second, factory copy under Hidden system packages.
    section = re.search(r"^Packages:[ \t]*\r?\n(.*?)(?=^\S|\Z)", dump, re.M | re.S)
    require(section is not None, f"No Packages section for {package}")
    blocks = re.split(r"(?m)^[ \t]+Package \[", section.group(1))
    active = [block for block in blocks[1:] if block.startswith(package + "]")]
    require(len(active) == 1, f"Missing or ambiguous package {package}")
    versions = re.findall(r"^[ \t]*versionName=([^\r\n]*)", active[0], re.M)
    require(len(versions) == 1, f"Missing or ambiguous versionName for {package}")
    return versions[0].strip()


def collect(serial, names, hyper):
    listing = ""
    try:
        listing = adb("devices", "-l")
        online = re.findall(r"^(\S+)[ \t]+device(?:[ \t]|\r?$)", listing, re.M)
        if not serial:
            require(len(online) == 1, "Specify exactly one online device using --device SERIAL")
            serial = online[0]
        require(serial in online, "Requested device is not online")
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        raise ValueError(f"{error}\n{listing}\nTest-Path '{ADB}' = {ADB.is_file()}") from error

    def shell(*args):
        return adb("-s", serial, "shell", *args)

    user = shell("am", "get-current-user").strip()
    require(user.isdecimal(), "Cannot identify current Android user")
    installed = set(re.findall(r"^package:([^\s]+)", shell("pm", "list", "packages", "--user", user), re.M))
    require(installed, "Cannot read installed packages")
    build = shell("getprop", "ro.build.version.incremental").strip()
    xiaomi = "com.miui.home" in installed and (
        build.startswith("OS") or shell("getprop", "ro.mi.os.version.name").strip().startswith("OS"))
    os_version = VERSION.match(build) if xiaomi else None
    versions = {p: active_version(shell("dumpsys", "package", p), p) for p in names
                if p in installed and (p not in hyper or xiaomi)}
    return {"packages": versions, "hyperOsVersion": os_version.group(1) if os_version else None}


def snapshot_versions(snapshot, names):
    require(isinstance(snapshot, dict) and isinstance(snapshot.get("packages"), dict),
            'Expected {"packages": {"package.name": "version"}, "hyperOsVersion": "4.0.8"}')
    system = snapshot.get("hyperOsVersion")
    require(system is None or isinstance(system, str) and re.fullmatch(r"\d+\.\d+\.\d+", system),
            "Invalid HyperOS version")
    observed = {}
    for name in names:
        value = snapshot["packages"].get(name)
        if value is None:
            continue
        require(isinstance(value, str) and value.isprintable(), f"Invalid version for {name}")
        if value.strip() not in ("", "null"):
            observed[name] = value.strip()
    require(observed, "No active target versions found")
    return observed, system


def quote(value):
    return json.dumps(value, ensure_ascii=False).replace("$", r"\$")


def update_source(data, names, observed, system):
    # Rewrite only the manager display map and HyperOS list. Keep comments, BOM and line endings.
    text = data.decode("utf-8")
    nl = "\r\n" if "\r\n" in text else "\n"
    start = "private val supportedVersions = mapOf(" + nl
    require(text.count(start) == 1, "Cannot identify supportedVersions")
    prefix, rest = text.split(start)
    body, suffix = rest.split(nl + ")", 1)
    versions, lines = {}, []
    for line in body.splitlines():
        entry = ENTRY.fullmatch(line)
        require(entry, f"Unexpected supportedVersions row {line!r}")
        pkg, old = entry.groups()
        if pkg not in names:
            continue
        require(pkg not in versions, f"Duplicate version for {pkg}")
        current = json.loads(old.replace(r"\$", "$"))
        versions[pkg] = observed.get(pkg, current)
        lines.append(line[:entry.start(2)] + quote(versions[pkg]) + line[entry.end(2):])
    for pkg in names:
        if pkg not in versions and pkg in observed:
            versions[pkg] = observed[pkg]
            lines.append(f'    "{pkg}" to {quote(observed[pkg])},')
    os_list = re.findall(r'private val hyperOsVersions = listOf\(([^)]*)\)', suffix)
    require(len(os_list) == 1, "Cannot identify hyperOsVersions")
    systems = json.loads("[" + os_list[0] + "]")
    if system and system not in systems:
        systems.append(system)
        suffix = suffix.replace("listOf(" + os_list[0] + ")", "listOf(" + ", ".join(map(quote, systems)) + ")", 1)
    return (prefix + start + nl.join(lines) + nl + ")" + suffix).encode("utf-8"), versions, systems


def records(names, hyper, versions, systems):
    rows = [("HyperOS", "HyperOS", " / ".join(systems), "—")]
    for grouped, group in [(True, "HyperOS"), (False, "应用")]:
        rows.extend((group, label, versions.get(p, "—"), p)
                    for p, label in names.items() if (p in hyper) == grouped)
    return rows


def markdown(rows):
    lines = ["# LiquidTab 适配版本 / Supported versions", "",
             "版本号仅供核对。缺少本机数据时沿用上次记录，尚无记录的项目显示为「—」。", "",
             "Versions are informational. Missing apps keep their last recorded version. A dash means no version is on file.", ""]
    for group, heading in [("HyperOS", "HyperOS"), ("应用", "应用 / Apps")]:
        lines.extend([f"## {heading}", "", "| 应用 / App | 版本 / Version | 包名 / Package |", "| --- | --- | --- |"])
        for kind, label, version, package in rows:
            if kind == group:
                safe = html.escape(version).replace("|", "&#124;")
                lines.append(f"| {label} | <code>{safe}</code> | <code>{package}</code> |")
        lines.append("")
    return "\n".join(lines).encode("utf-8")


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        tmp.write(data)
    try:
        Path(tmp.name).replace(path)
    finally:
        Path(tmp.name).unlink(missing_ok=True)


def workbook(rows):
    from openpyxl import Workbook
    from openpyxl.styles import Alignment, Font, PatternFill

    book = Workbook()
    sheet = book.active
    sheet.title = "LiquidTab"
    sheet.freeze_panes = "C2"
    sheet.sheet_view.showGridLines = False
    sheet.append(HEADERS)
    for row in rows:
        sheet.append(row)
    sheet.auto_filter.ref = sheet.dimensions
    for col, width in zip("ABCD", [18, 30, 48, 44]):
        sheet.column_dimensions[col].width = width
    for i, row in enumerate(sheet.rows, 1):
        heading = i == 1
        sheet.row_dimensions[i].height = 31 if heading else 25
        color = "183458" if heading else ("EEF5FC" if i % 2 == 0 else "FFFFFF")
        for cell in row:
            cell.data_type = "s"  # Preserve leading zeros and literal values, including '=...'.
            cell.number_format = "@"
            cell.alignment = Alignment(horizontal="left", vertical="center", indent=1, shrink_to_fit=True)
            cell.font = Font(name="Microsoft YaHei", size=11, bold=heading or cell.column == 2,
                             color="FFFFFF" if heading else "183458")
            cell.fill = PatternFill("solid", fgColor=color)
    buffer = io.BytesIO()
    book.save(buffer)
    return buffer.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_mutually_exclusive_group()
    actions.add_argument("--check", action="store_true", help="Report drift without applying it (default)")
    actions.add_argument("--apply", action="store_true", help="Update the manager map and public tables")
    inputs = parser.add_mutually_exclusive_group()
    inputs.add_argument("--device", nargs="?", const="", metavar="SERIAL", help="Read current user via ADB")
    inputs.add_argument("--snapshot", type=Path, help="Read a previously saved JSON snapshot instead")
    parser.add_argument("--save-snapshot", type=Path, help="Export active packages only (requires --device)")
    parser.add_argument("--xlsx", type=Path, help="Also generate or verify an Excel version table")
    args = parser.parse_args()
    if args.save_snapshot and (args.device is None or args.save_snapshot.suffix.lower() != ".json"):
        parser.error("--save-snapshot needs --device and a .json path")
    if args.xlsx:
        if args.xlsx.suffix.lower() != ".xlsx":
            parser.error("--xlsx expects an .xlsx path")
        try:
            from openpyxl import load_workbook
        except ImportError:
            # Restart before any device access or writes. The optional local
            # runtime supplies openpyxl even when Windows py -3 has no extras.
            alternate = Path.home() / ".cache/codex-runtimes/codex-primary-runtime/dependencies/python/python.exe"
            require(alternate.is_file() and not alternate.samefile(sys.executable),
                    "Excel export needs openpyxl. Run this tool with a Python that has it installed.")
            return subprocess.call([str(alternate), "-B", str(Path(__file__).resolve()), *sys.argv[1:]])

    names, hyper = catalog()
    observed, system = {}, None
    if args.snapshot or args.device is not None:
        snapshot = (json.loads(args.snapshot.read_text(encoding="utf-8-sig"), object_pairs_hook=unique)
                    if args.snapshot else collect(args.device, names, hyper))
        observed, system = snapshot_versions(snapshot, names)
    before = SOURCE.read_bytes()
    after, versions, systems = update_source(before, names, observed, system)
    rows = records(names, hyper, versions, systems)
    missing = [name for name in names if name not in (observed or versions)]
    print(f"{len(names)} targets, {len(observed)} observed, {len(versions)} recorded.")
    for name in missing:
        print(f"No observation for {name}, keeping {versions.get(name, 'unrecorded')}")

    updates = {SOURCE: after, TABLE: markdown(rows)}
    if args.xlsx:
        if args.apply:
            updates[args.xlsx] = workbook(rows)
        elif args.xlsx.is_file():
            book = load_workbook(args.xlsx, read_only=True)
            try:
                if book.sheetnames != ["LiquidTab"] or list(book.active.values) != [HEADERS, *rows]:
                    print(f"Out of sync {args.xlsx}")
                    return 1
            finally:
                book.close()
        else:
            print(f"Missing {args.xlsx}")
            return 1
    if args.save_snapshot:
        data = json.dumps({"packages": observed, "hyperOsVersion": system}, indent=2, ensure_ascii=False)
        write(args.save_snapshot, (data + "\n").encode("utf-8"))
    require(before == SOURCE.read_bytes(), "Manager versions changed during sync. Please retry.")
    drift = False
    for path, data in updates.items():
        if not path.is_file() or path.read_bytes() != data:
            drift = True
            if args.apply:
                write(path, data)
            print("Updated" if args.apply else "Out of sync", path)
    return int(drift and not args.apply)


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (ValueError, KeyError, OSError, subprocess.SubprocessError) as error:
        print(f"Version sync failed: {error}", file=sys.stderr)
        sys.exit(2)
