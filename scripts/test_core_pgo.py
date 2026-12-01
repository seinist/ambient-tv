import json
import tempfile
import unittest
from pathlib import Path
from core_pgo import digest, verify

class PgoTests(unittest.TestCase):
    def test_requires_matching_identity_and_digest(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            data = path / "ambient.profdata"
            data.write_bytes(b"fixture")
            identity = dict(core="mgba", abi="arm64-v8a", commit="a"*40, ndk="30", source_recipe="b"*64)
            metadata = dict(identity, sha256=digest(data))
            (path / "metadata.json").write_text(json.dumps(metadata))
            self.assertEqual(verify(path, **identity, sha256=metadata["sha256"]), metadata)
            with self.assertRaises(ValueError):
                verify(path, **dict(identity, abi="x86_64"), sha256=metadata["sha256"])
            with self.assertRaises(ValueError):
                verify(path, **dict(identity, source_recipe="c"*64), sha256=metadata["sha256"])
            data.write_bytes(b"modified")
            with self.assertRaises(ValueError):
                verify(path, **identity, sha256=metadata["sha256"])

    def test_recipe_tracks_selected_core_and_ignores_unrelated_jit_headers(self):
        import shutil
        from core_pgo import recipe_digest
        source = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root/"cores").mkdir()
            (root/"scripts/native_core_candidates").mkdir(parents=True)
            (root/".github/workflows").mkdir(parents=True)
            shutil.copyfile(source/"cores/cores.json", root/"cores/cores.json")
            for path in (source/"scripts").glob("core_*.py"):
                shutil.copyfile(path, root/"scripts"/path.name)
            shutil.copyfile(source/"scripts/check_elf_pages.py", root/"scripts/check_elf_pages.py")
            workflow = root/".github/workflows/cores-build-shard.yml"
            shutil.copyfile(source/".github/workflows/cores-build-shard.yml", workflow)
            def recipe(ndk="30"):
                return recipe_digest(root, "mgba", "arm64-v8a", ndk)
            original = recipe()
            (root/"scripts/native_core_candidates/citra_fastmem.h").write_text("unrelated JIT")
            self.assertEqual(original, recipe())
            catalog = root/"cores/cores.json"
            data = json.loads(catalog.read_text())
            other = next(c for c in data["cores"] if c["core"] == "snes9x")
            other["commit"] = "b"*40
            catalog.write_text(json.dumps(data))
            self.assertEqual(original, recipe())
            selected = next(c for c in data["cores"] if c["core"] == "mgba")
            selected["commit"] = "c"*40
            catalog.write_text(json.dumps(data))
            self.assertNotEqual(original, recipe())
            self.assertNotEqual(recipe(), recipe("31"))
