import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from core_source_package import package, digest

class SourcePackageTests(unittest.TestCase):
    def test_patched_source_recipe_and_license_are_bound(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root/directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml", ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root/name).write_text("recipe")
            (root/"src/LICENSE").write_text("license")
            (root/"src/core.c").write_text("patched")
            (root/"src/core.o").write_bytes(b"compiled")
            report, output = root/"build.json", root/"source.tar.gz"
            report.write_text(json.dumps({"linked_source_files":["src/core.c"]}))
            package(root, output, report)
            with tarfile.open(output) as archive:
                self.assertIn("src/LICENSE", archive.getnames())
                self.assertIn("src/core.c", archive.getnames())
                self.assertNotIn("src/core.o", archive.getnames())
                self.assertIn("recipe/.github/workflows/cores.yml", archive.getnames())
                self.assertIn("recipe/.github/workflows/cores-build-shard.yml", archive.getnames())
                self.assertIn("recipe/source-inventory.json", archive.getnames())
            data = json.loads(report.read_text())
            self.assertEqual(data["source_sha256"], digest(output))
            self.assertEqual(data["source_size"], output.stat().st_size)
            first = digest(output)
            package(root,output,report)
            self.assertEqual(first,digest(output))
            report.write_text(json.dumps({"linked_source_files":["src/missing.h"]}))
            with self.assertRaisesRegex(ValueError,"Linked source files"):
                package(root,output,report)
            report.write_text("{}")
            (root/"src/LICENSE").unlink()
            with self.assertRaisesRegex(ValueError, "license"):
                package(root, output, report)
            self.assertFalse(output.exists())
