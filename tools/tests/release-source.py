"""Offline regression for the exact tree used to compile a LiquidTab candidate."""
import hashlib
from pathlib import Path
import sys
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
from release_source import ADAPTERS, DISTRIBUTION, HOME, JAVA, MAIN, PREFIX, write_source


def check(ok, message):
    if not ok:
        raise AssertionError(message)


def rejects(project, output, error, **args):
    try:
        write_source(project, output, **args)
    except error:
        return
    raise AssertionError(f"Expected {error.__name__}")


def run(folder):
    initial = (ROOT / DISTRIBUTION).read_bytes()
    published = [line for line in initial.splitlines() if line.startswith(b"lastPublished")]
    options = dict(version="99.0.5", version_code=2100000000, channel="stable")
    first = folder / "candidate.zip"
    write_source(ROOT, first, **options)
    check(initial == (ROOT / DISTRIBUTION).read_bytes(), "Changed project version")
    with ZipFile(first) as archive:
        names = set(archive.namelist())
        check(len(names) == len(archive.infolist()) and all(n.startswith(PREFIX) and
              ".." not in Path(n).parts for n in names), "Invalid ZIP layout")
        for item in ["mi_gallery_bridge/loader", "mi_gallery_bridge/libliquidtab_gallery.so"]:
            rel = MAIN + "/assets/" + item
            check(archive.read(PREFIX + rel) == (ROOT / rel).read_bytes(), item)
        config = archive.read(PREFIX + DISTRIBUTION).splitlines()
        for entry in [b"version=99.0.5", b"channel=stable", b"versionCode=2100000000", *published]:
            check(entry in config, "Version stamp mismatch")
        for marker in ("/xiaoai/", "/xjtu/", "/netpilot/", "/network/", "/mi_home_bridge/",
                       "/mi_home_inprocess/", "/jniLibs/", "/session/", "/__pycache__/", ".bak"):
            check(not any(marker.lower() in n.lower() for n in names), marker)
        # Source and asset directories can evolve independently of the export
        # allowlist. An unexpected omission must be consciously reviewed.
        for directory in (JAVA, MAIN + "/res", MAIN + "/resources", MAIN + "/assets"):
            for path in (ROOT / directory).rglob("*"):
                if directory == JAVA and path.suffix not in {".java", ".kt"}:
                    continue
                if {"mi_home_bridge", "mi_home_inprocess", "xiaoai", "xjtu", "network", "netpilot"} & set(path.parts):
                    continue
                if path.is_file():
                    rel = path.relative_to(ROOT).as_posix()
                    check(PREFIX + rel in names, f"Review newly added source or resource: {rel}")
        archive.extractall(folder)

    project = folder / PREFIX
    for private in ("local.properties", "secrets.jks", ".env", "app/build/private.txt",
                    HOME + "/payload/old_assembly.S", ADAPTERS + "/xiaoai/Inactive.kt",
                    JAVA + "/features/Private.kt", MAIN + "/assets/mi_home_bridge/loader"):
        path = project / private
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b"excluded")
    with (project / "gradle.properties").open("ab") as properties:
        properties.write(b"signingPassword=excluded\n")
    second = folder / "repeat.zip"
    write_source(project, second)
    check(first.read_bytes() == second.read_bytes(), "Snapshot depends on its location or private files")
    rejects(project, second, FileExistsError)
    failed = folder / "failed.zip"
    rejects(project, failed, ValueError, version="3.0.3")
    rejects(project, failed, ValueError, **{**options, "channel": "incorrect"})
    rejects(project, failed, ValueError, **{**options, "version_code": 0})
    unrelated = project / JAVA / "config/Unrelated.kt"
    unrelated.write_bytes(b"package io.github.offlineglass.network\n")
    rejects(project, failed, ValueError)
    unrelated.unlink()
    loader = project / MAIN / "assets/mi_gallery_bridge/loader"
    loader.unlink()
    rejects(project, failed, FileNotFoundError)
    try:
        loader.symlink_to(project / "local.properties")
    except OSError:
        pass  # Windows may disallow creating symbolic links.
    else:
        rejects(project, failed, ValueError)
    check(not failed.exists(), "A failed export left a usable ZIP")
    print("PASS: deterministic snapshot, version stamp, complete source tree, private inputs excluded",
          hashlib.sha256(first.read_bytes()).hexdigest()[:12])


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temp:
        run(Path(temp))
