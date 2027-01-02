"""Offline release workflow checks. No Gradle, phone, credentials or GitHub."""
import sys
import tempfile
import unittest
from argparse import Namespace
from pathlib import Path
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import release as lt


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.policy = {"version": "3.0.3", "versionCode": "231", "lastPublishedCode": "230",
                       "lastPublishedVersion": "3.0.2", "channel": "beta"}

    def test_default_offline(self):
        with patch.object(lt, "run") as run:
            lt.main([])
            self.assertEqual([c.args[2:] for c in run.call_args_list],
                             [("tools/test-offline-coverage.py",), ("tools/sync-target-versions.py", "--check")])

    def test_shared_counter(self):
        for channel in ["beta", "stable"]:
            self.assertEqual(lt.next_code(self.policy, "3.0.3", channel, self.root), 232)
        (self.root / "235").mkdir()
        self.assertEqual(lt.next_code(self.policy, "3.0.3", "stable", self.root), 236)
        for version in ("3.0.2", "3.0.1", "3.0.3beta", "../"):
            with self.assertRaises(ValueError):
                lt.next_code(self.policy, version, "stable", self.root)

    def test_preparation_requires_notes_before_accessing_device(self):
        with patch.object(lt, "run") as run, self.assertRaises(ValueError):
            lt.main(["prepare", "--channel", "stable"])
        run.assert_not_called()

    def test_candidate_lifecycle_with_mocked_build_and_device(self):
        # Only synthetic files in a disposable workspace. No external commands.
        path = self.root / lt.DISTRIBUTION
        path.parent.mkdir()
        policy = dict(self.policy, certificateSha256="ab" * 32)
        path.write_text("".join(f"{k}={v}\n" for k, v in policy.items()), encoding="ascii")
        notes = self.root / "text.md"
        notes.write_text("说明\nNotes", encoding="utf-8")

        def fixture(root, output, **kw):
            with ZipFile(output, "w") as source:
                data = dict(policy, version=kw["version"], channel=kw["channel"], versionCode=kw["version_code"])
                source.writestr(lt.PREFIX + lt.DISTRIBUTION, "".join(f"{k}={v}\n" for k, v in data.items()))

        def command(*args, **kwargs):
            if "--apply" in args:
                args[args.index("--xlsx") + 1].write_bytes(b"table")
                self.assertIn("--device", args)
                args[args.index("--save-snapshot") + 1].write_text("{}")

        dist = self.root / "candidates"
        with patch.multiple(lt, ROOT=self.root, DIST=dist, SCRATCH=self.root / "tmp",
                            write_source=fixture, run=command, build=lambda root: None,
                            sign=lambda _, path: path.write_bytes(b"fixture")), \
                patch.dict(lt.os.environ, {k: str(notes) for k in lt.SIGNING}), \
                patch("builtins.print"), patch.object(lt, "check_scratch"), \
                patch.object(lt, "audit") as audit, patch.object(lt, "install") as install, \
                patch.object(lt, "publish") as upload:
            lt.prepare(Namespace(channel="stable", version=None, serial=None, cover=None, zh=notes, en=notes), policy)
            install.assert_not_called()
            upload.assert_not_called()
            folder = dist / "232"
            self.assertTrue((folder / "device.json").is_file())
            self.assertFalse((folder / "public/device.json").exists())
            updated = lt.properties(path.read_text())
            self.assertEqual(updated["channel"], "beta")
            self.assertEqual(updated["versionCode"], "232")
            args = Namespace(command="install", code=232, serial=None)
            lt.promote(args, updated)
            install.assert_called_once()
            upload.assert_not_called()
            apk, = (folder / "public").glob("*.apk")
            args.command = "publish"
            args.accepted_sha256 = lt.digest(apk)
            lt.promote(args, updated)
            upload.assert_called_once()
            self.assertEqual(audit.call_count, 3)
            after = lt.properties(path.read_text())
            self.assertEqual((after["version"], after["lastPublishedCode"]), ("3.0.4", "232"))

    def test_signing_certificate(self):
        sha = "cd" * 32
        for label in ["V3.0 Signer:", "Signer #1", "V3.1 Signer:"]:
            report = f"{label} certificate SHA-256 digest: {sha.upper()}\n"
            lt.verify_certificate(report, sha)
            with self.assertRaises(ValueError):
                lt.verify_certificate(report, "0" * 64)
            with self.assertRaises(ValueError):
                lt.verify_certificate(report + "Signer #2 certificate SHA-256 digest: " + "0" * 64, sha)

    def test_archive_integrity(self):
        apk = self.root / "test.apk"
        apk.write_bytes(b"original")
        initial = lt.save_manifest(self.root)
        self.assertEqual(initial, lt.verify_manifest(self.root))
        apk.write_bytes(b"other")
        with self.assertRaises(ValueError):
            lt.verify_manifest(self.root)
        apk.write_bytes(b"original")
        (self.root / "unexpected.pem").touch()
        with self.assertRaises(ValueError):
            lt.verify_manifest(self.root)

    def test_unsafe_path(self):
        source = self.root / "bad.zip"
        with ZipFile(source, "w") as z:
            z.writestr(lt.PREFIX + "../file", "bad")
        with self.assertRaises(ValueError):
            lt.unpack(source, self.root)

    def test_promotion_bound_to_installed_candidate(self):
        stable = dict(self.policy, channel="stable")
        h, m = "f" * 64, "a" * 64
        lt.acceptance(stable, self.policy, h, h, f"{h} {m}", m)
        for info, approved, receipt in [
            (self.policy, h, f"{h} {m}"), (stable, m, f"{h} {m}"), (stable, h, ""),
            (stable, h, f"{h} {h}"), (dict(stable, versionCode="230"), h, f"{h} {m}")
        ]:
            with self.assertRaises(ValueError):
                lt.acceptance(info, self.policy, approved, h, receipt, m)

    def test_changed_workspace_rejected(self):
        path = self.root / lt.DISTRIBUTION
        path.parent.mkdir()
        path.write_text("version=3.0.4\n", encoding="utf-8")
        with patch.object(lt, "ROOT", self.root), self.assertRaises(ValueError):
            lt.update_policy(self.policy, versionCode=232)
        self.assertEqual(path.read_text(), "version=3.0.4\n")


if __name__ == "__main__":
    unittest.main()
