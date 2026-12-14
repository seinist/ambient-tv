import gzip
import json
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import package_moonlight_sources as package


class MoonlightSourcesTest(unittest.TestCase):
    def test_archive_contains_only_tracked_source_and_validates_pin(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "repo"
            root.mkdir()
            out = Path(directory) / "out"
            out.mkdir()
            def git(*args):
                subprocess.run(["git", "-C", str(root), *args], check=True, capture_output=True)
            git("init", "-q")
            (root / "source.c").write_text("int source;")
            git("add", "source.c")
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid", "commit", "-qm", "source")
            (root / "private.txt").write_text("not tracked")
            pin = package.git(root, "rev-parse", "HEAD")
            result = package.archive_checkout(root, pin, "fixture", out)
            with tarfile.open(out / result["archive"]) as archive:
                self.assertIn("fixture/source.c", archive.getnames())
                self.assertNotIn("fixture/private.txt", archive.getnames())
            self.assertEqual(result["sha256"], package.digest(out / result["archive"]))
            with self.assertRaises(ValueError):
                package.archive_checkout(root, "0"*40, "fixture", out)

    def test_complete_abi_and_notice_set_is_required(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            def apk(abi, notices=True):
                with zipfile.ZipFile(root / (abi + ".apk"), "w") as archive:
                    archive.writestr(f"lib/{abi}/libmoonlight-core.so", b"fixture")
                    if notices:
                        for notice in package.NOTICES:
                            archive.writestr("assets/moonlight-licenses/" + notice, b"fixture")
            for abi in package.ABIS:
                apk(abi)
            self.assertEqual(set(package.collect_apks(root)), package.ABIS)
            expected = {name: __import__("hashlib").sha256(b"fixture").hexdigest() for name in package.NOTICES}
            self.assertEqual(set(package.collect_apks(root, expected)), package.ABIS)
            wrong = dict(expected, **{"Opus-LICENSE.txt": "0"*64})
            with self.assertRaises(ValueError):
                package.collect_apks(root, wrong)
            apk("x86", False)
            with self.assertRaises(ValueError):
                package.collect_apks(root)
            apk("x86")
            (root / "x86.apk").unlink()
            with self.assertRaises(ValueError):
                package.collect_apks(root)

    def test_update_manifest_is_bound_to_final_apks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            apks = {abi: {"apk": abi + ".apk", "size": 7, "sha256": "a" * 64}
                    for abi in package.ABIS}
            entries = [{"abi": abi, "name": info["apk"], "size": info["size"],
                        "sha256": info["sha256"]} for abi, info in sorted(apks.items())]
            path = root / "update.json"
            def write():
                path.write_text(json.dumps({"schemaVersion": 1, "packageName": "com.ambient.tv",
                                            "apks": entries}))
            write()
            self.assertEqual(package.verify_update_manifest(root, apks), package.digest(path))
            entries[0]["sha256"] = "b" * 64
            write()
            with self.assertRaisesRegex(ValueError, "does not match final APK"):
                package.verify_update_manifest(root, apks)
            entries[0]["sha256"] = "a" * 64
            entries[0] = dict(entries[1])
            write()
            with self.assertRaisesRegex(ValueError, "duplicate ABI"):
                package.verify_update_manifest(root, apks)

    def test_duplicate_native_zip_entry_is_rejected(self):
        import warnings
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with zipfile.ZipFile(root / "duplicate.apk", "w") as archive:
                for notice in package.NOTICES:
                    archive.writestr("assets/moonlight-licenses/" + notice, b"fixture")
                with warnings.catch_warnings():
                    warnings.simplefilter("ignore", UserWarning)
                    for _ in range(2):
                        archive.writestr("lib/x86/libmoonlight-core.so", b"fixture")
            with self.assertRaisesRegex(ValueError, "exactly one Moonlight ABI"):
                package.collect_apks(root)


if __name__ == "__main__":
    unittest.main()
