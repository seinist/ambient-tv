import hashlib
import json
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
        for i, abi in enumerate(sorted(mod.ABIS)[:count]):
            with zipfile.ZipFile(root / f"abi-{i}.apk", "w") as archive:
                archive.writestr(f"lib/{abi}/libmoonlight-core.so", b"native")
                archive.writestr("assets/moonlight-licenses/LICENSE.txt", b"notice")
                archive.writestr("assets/unrelated", b"not a notice")

    def test_hashes_actual_payload(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.make_apks(root)
            result = mod.inventory(root)
            self.assertEqual(len(result["apks"]), 4)
            apk = result["apks"]["abi-0.apk"]
            self.assertEqual(apk["native_libraries"][f"lib/{apk['abi']}/libmoonlight-core.so"]["sha256"], hashlib.sha256(b"native").hexdigest())
            self.assertEqual(list(apk["notice_candidates"]), ["assets/moonlight-licenses/LICENSE.txt"])

    def test_missing_apk_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.make_apks(root, 3)
            with self.assertRaises(ValueError):
                mod.inventory(root)

    def test_mixed_abi_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.make_apks(root)
            with zipfile.ZipFile(root / "abi-0.apk", "a") as archive:
                archive.writestr("lib/x86_64/libforeign.so", b"native")
            with self.assertRaisesRegex(ValueError, "mixed native ABI"):
                mod.inventory(root)

    def test_binding_detects_changed_apk_and_pom(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.make_apks(root)
            evidence = root / "dependency-evidence"
            evidence.mkdir()
            (evidence / "poms").mkdir()
            pom = evidence / "poms/test.pom"
            pom.write_text("<project/>")
            inventory = mod.inventory(root)
            (evidence / "apk-inventory.json").write_text(json.dumps(inventory))
            (evidence / "resolved-dependencies.json").write_text(json.dumps(
                {"poms": [{"file": "poms/test.pom", "sha256": mod.digest(pom)}]}))
            (evidence / "gradle-release-runtime.txt").write_text("runtime")
            (evidence / "external-versions.properties").write_text("PIN=test")
            (root / "update.json").write_text("{}")
            (root / "moonlight-sources").mkdir()
            (root / "moonlight-sources/manifest.json").write_text(json.dumps({
                "apks": {v["abi"]: {"apk": name, "sha256": v["sha256"], "size": v["size"]}
                         for name, v in inventory["apks"].items()},
                "update_manifest_sha256": mod.digest(root / "update.json")}))
            self.assertIn("poms/test.pom", mod.bind_evidence(root)["evidence_sha256"])
            pom.write_text("changed")
            with self.assertRaisesRegex(ValueError, "POM evidence hash mismatch"):
                mod.bind_evidence(root)
            pom.write_text("<project/>")
            with zipfile.ZipFile(root / "abi-0.apk", "a") as archive:
                archive.writestr("assets/changed", b"new")
            with self.assertRaisesRegex(ValueError, "APK inventory changed"):
                mod.bind_evidence(root)
