import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("inventory", Path(__file__).resolve().parents[1] / "moonlight_distribution_inventory.py")
mod = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mod)


class InventoryTest(unittest.TestCase):
    def make_apks(self, root, count=4):
        for i in range(count):
            with zipfile.ZipFile(root / f"abi-{i}.apk", "w") as archive:
                archive.writestr("lib/abi/libmoonlight-core.so", b"native")
                archive.writestr("assets/moonlight-licenses/LICENSE.txt", b"notice")
                archive.writestr("assets/unrelated", b"not a notice")

    def test_hashes_actual_payload(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.make_apks(root)
            result = mod.inventory(root)
            self.assertEqual(len(result["apks"]), 4)
            apk = result["apks"]["abi-0.apk"]
            self.assertEqual(apk["native_libraries"]["lib/abi/libmoonlight-core.so"]["sha256"], hashlib.sha256(b"native").hexdigest())
            self.assertEqual(list(apk["notice_candidates"]), ["assets/moonlight-licenses/LICENSE.txt"])

    def test_missing_apk_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.make_apks(root, 3)
            with self.assertRaises(ValueError):
                mod.inventory(root)
