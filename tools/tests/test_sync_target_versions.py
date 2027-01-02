"""Offline version sync regression. All writes go to a disposable fixture."""
import importlib.util
import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "sync-target-versions.py"
spec = importlib.util.spec_from_file_location("version_sync", SCRIPT)
sync = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sync)

GALLERY = "com.miui.gallery"
ASSISTANT = "com.miui.personalassistant"
BLOCKED = {"com.miui.voiceassist", "com.supwisdom.xjtu"}


def dump(package, version):
    return (f"Packages:\n  Package [{package}] (face):\n    versionName={version}\n"
            f"Hidden system packages:\n  Package [{package}] (face):\n    versionName=factory\n")


class VersionTest(unittest.TestCase):
    def test_registry(self):
        names, hyper = sync.catalog()
        self.assertTrue({GALLERY, ASSISTANT} <= names.keys() & hyper)
        self.assertFalse(names.keys() & BLOCKED)
        self.assertIn("com.android.thememanager", hyper)

    def test_ambiguous_devices_and_packages(self):
        with patch.object(sync, "adb", return_value="phone1 device\nphone2 device\n") as adb:
            with self.assertRaisesRegex(ValueError, "Test-Path"):
                sync.collect("", {}, set())
            adb.assert_called_once_with("devices", "-l")
        with self.assertRaisesRegex(ValueError, "ambiguous"):
            sync.active_version(dump("wrong.package", "00"), GALLERY)
        with self.assertRaisesRegex(ValueError, "ambiguous"):
            sync.active_version(dump(GALLERY, "a\n    versionName=b"), GALLERY)

    def test_fake_device(self):
        commands = {
            ("devices", "-l"): "List of devices attached\r\nphone\tdevice product:z\r\nother offline\n",
            ("-s", "phone", "shell", "am", "get-current-user"): "0\n",
            ("-s", "phone", "shell", "pm", "list", "packages", "--user", "0"):
                "package:com.miui.home\npackage:com.miui.gallery\npackage:some.unrelated\n",
            ("-s", "phone", "shell", "getprop", "ro.build.version.incremental"): "OS4.0.8.0.CN\n",
            ("-s", "phone", "shell", "dumpsys", "package", GALLERY): dump(GALLERY, "5.4.3.14-1211-cn"),
        }
        with patch.object(sync, "adb", side_effect=lambda *args: commands[args]):
            result = sync.collect("", [GALLERY, ASSISTANT], {GALLERY, ASSISTANT})
        self.assertEqual(result, {"packages": {GALLERY: "5.4.3.14-1211-cn"}, "hyperOsVersion": "4.0.8"})
        commands[("-s", "phone", "shell", "getprop", "ro.build.version.incremental")] = "other-platform"
        commands[("-s", "phone", "shell", "getprop", "ro.mi.os.version.name")] = ""
        with patch.object(sync, "adb", side_effect=lambda *args: commands[args]):
            result = sync.collect("phone", [GALLERY], {GALLERY})
        self.assertEqual(result, {"packages": {}, "hyperOsVersion": None})

    def test_all_removed_or_unknown(self):
        with self.assertRaisesRegex(ValueError, "No active target versions"):
            sync.snapshot_versions({"packages": {p: "stale" for p in BLOCKED}}, [GALLERY])

    def test_cli_roundtrip(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            script = root / "tools" / SCRIPT.name
            script.parent.mkdir()
            shutil.copyfile(SCRIPT, script)
            # Use the real registry reader with a small copy of its inputs.
            for rel in ("app/distribution.properties", "tools/test-offline-coverage.py",
                        "design/适配页面与控件性能核查.md"):
                (root / rel).parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(sync.ROOT / rel, root / rel)
            java = sync.SOURCE.parents[1]
            for path in (sync.SOURCE, java / "targets/TargetSpecRegistry.kt", java / "targets/AppCatalog.kt",
                         java / "config/ConfigContract.kt", java / "config/WallpaperSwitches.kt"):
                dest = root / path.relative_to(sync.ROOT)
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(path, dest)
            for app in (java / "hook/adapters").iterdir():
                if app.is_dir():
                    (root / app.relative_to(sync.ROOT)).mkdir(parents=True)
            source = root / sync.SOURCE.relative_to(sync.ROOT)
            table = root / sync.TABLE.relative_to(sync.ROOT)
            before = source.read_bytes()
            version = '01.02.03 + beta $abc "test" \\rev'
            snapshot = root / "device.json"
            observed = {GALLERY: version, **{pkg: "blocked" for pkg in BLOCKED}}
            snapshot.write_text(json.dumps({"packages": observed, "hyperOsVersion": "99.8.7"}))
            book = root / "应用版本.xlsx"

            def run(*flags, status=0):
                result = subprocess.run([sys.executable, "-B", str(script), "--snapshot", str(snapshot), *flags],
                                        capture_output=True, text=True, encoding="utf-8", errors="replace")
                self.assertEqual(result.returncode, status, result.stderr + result.stdout)
                return result.stdout

            run("--check", status=1)
            self.assertFalse(table.exists())
            self.assertEqual(source.read_bytes(), before)
            output = run("--apply", "--xlsx", str(book))
            self.assertIn("No observation for " + ASSISTANT, output)
            run("--check", "--xlsx", str(book))
            revised = source.read_bytes()
            self.assertIn(sync.quote(version).encode(), revised)
            self.assertIn(b'"99.8.7"', revised)
            self.assertEqual(before.split(b"private val hyperOsBuild")[1],
                             revised.split(b"private val hyperOsBuild")[1])
            self.assertEqual(before.count(b"\r\n"), revised.count(b"\r\n"))
            self.assertTrue(book.read_bytes().startswith(b"PK"))
            version_table = table.read_text(encoding="utf-8")
            self.assertIn(GALLERY, version_table)
            self.assertFalse(any(pkg in version_table for pkg in BLOCKED))
            self.assertNotIn("blocked", version_table)
            run("--apply")
            self.assertEqual(revised, source.read_bytes())
            snapshot.write_text(json.dumps({"packages": {GALLERY: "=1+1"}}))
            run("--check", "--xlsx", str(book), status=1)
            snapshot.write_text('{"packages":{"a":"1","a":"2"}}')
            run("--apply", status=2)
            self.assertEqual(revised, source.read_bytes())


if __name__ == "__main__":
    unittest.main()
