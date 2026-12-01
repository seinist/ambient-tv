"""Shader-only edits must invalidate the canonical native SVP artifact."""
from pathlib import Path
import shutil
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import svp_dependency as svp


class SvpShaderFingerprintTest(unittest.TestCase):
    def test_embedded_shaders_are_build_inputs(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary) / "source"
            crate = root / "native/ambientsvp"
            for path in [*(crate / name for name in svp.UPDATE_FILES),
                         crate / "build.rs", crate / "shaders/ahb_convert.comp",
                         crate / "src/lib.rs", *(root / "scripts" / name for name in (
                             "build_svp_android.sh", "vendor_svp_licenses.sh", "svp_dependency.py",
                             "svp_pgo_metadata.sh", "profile_svp_android.sh", "check_elf_page_alignment.py",
                         ))]:
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b"fixture\n")
            shaders = [crate / "src" / name for name in (
                "resident_hdr_stats.wgsl", "resident_masks.wgsl", "resident_quality.wgsl",
                "resident_synthesis_family.wgsl", "nested/future.wgsl",
            )]
            for shader in shaders:
                shader.parent.mkdir(parents=True, exist_ok=True)
                shader.write_bytes(b"// original\n")
            # Pin/provenance checks are covered separately by test_svp_updates.
            with mock.patch.object(svp, "pinned_revision", return_value="a" * 40), \
                    mock.patch.object(svp, "verify"):
                baseline = svp.fingerprint(root)
                for shader in shaders:
                    with self.subTest(shader=shader.name):
                        original = shader.read_bytes()
                        shader.write_bytes(original + b"// changed\n")
                        self.assertNotEqual(baseline, svp.fingerprint(root))
                        shader.write_bytes(original)
                        self.assertEqual(baseline, svp.fingerprint(root))
                        shader.unlink()
                        self.assertNotEqual(baseline, svp.fingerprint(root))
                        shader.write_bytes(original)
                        self.assertEqual(baseline, svp.fingerprint(root))
                clone = root.parent / "clone"
                shutil.copytree(root, clone)
                self.assertEqual(baseline, svp.fingerprint(clone))


if __name__ == "__main__":
    unittest.main()
