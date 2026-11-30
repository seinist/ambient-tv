import json
import random
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch
from core_source_package import package, digest, checkout_inventory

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


    def test_inventory_prunes_git_objects_and_excluded_caches(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for relative in ("src/.git", "src/sub/.git", "src/.git/objects/fake/.git",
                             "src/.ccache/fake/.git", "build/dependency"):
                (root / relative).mkdir(parents=True)
            (root / "build/dependency/.git").write_text("gitdir: fixture\n")
            with patch("core_source_package.subprocess.check_output", return_value="a"*40+"\n") as git:
                self.assertEqual(checkout_inventory(root), {
                    "src": "a"*40, "src/sub": "a"*40, "build/dependency": "a"*40})
                self.assertEqual(git.call_count, 3)

    def test_asset_limit_and_overlapping_output_paths(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for directory in ("src", "cores", ".github/workflows", "scripts/native_core_candidates"):
                (root/directory).mkdir(parents=True)
            for name in ("cores/cores.json", ".github/workflows/cores.yml",
                         ".github/workflows/cores-build-shard.yml", "scripts/check_elf_pages.py"):
                (root/name).write_text("recipe")
            source = root/"src/core.c"
            source.write_bytes(random.Random(27).randbytes(8192))
            (root/"src/LICENSE").write_text("license")
            report, output = root/"report.json", root/"source.tar.gz"
            report.write_text("{}")
            for bad in (source, root/"src/archive.tar.gz", root/"scripts/check_elf_pages.py", report):
                with self.subTest(path=bad), self.assertRaisesRegex(ValueError, "distinct and outside"):
                    package(root, bad, report)
            self.assertEqual(source.read_bytes(), random.Random(27).randbytes(8192))
            self.assertEqual(report.read_text(), "{}")
            with patch("core_source_package.SOURCE_ASSET_LIMIT", 1024):
                with self.assertRaisesRegex(ValueError, "asset limit"):
                    package(root, output, report)
            self.assertFalse(output.exists())
            self.assertEqual(report.read_text(), "{}")
            package(root, output, report)
            self.assertGreater(output.stat().st_size, 1024)
