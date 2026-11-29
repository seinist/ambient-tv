import importlib.util
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("asset_check", Path(__file__).resolve().parents[1] / "check_optional_shader_assets.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class AssetCheck(unittest.TestCase):
    def test_exact_bytes_and_no_optional_assets(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source, filtered = root / "source", root / "filtered"
            source.mkdir()
            filtered.mkdir()
            for suffix in ("", "-pq", "-hlg", "-scrgb"):
                name = "sharp-bilinear" + suffix + ".slangp"
                (source / name).write_bytes(name.encode())
                (filtered / name).write_bytes(name.encode())
            (source / "upstream").mkdir()
            (source / "upstream/optional.slang").write_bytes(b"optional")
            module.verify(source, filtered=filtered)
            apk = root / "app.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                for p in filtered.iterdir():
                    archive.write(p, "assets/games/slang/" + p.name)
            module.verify(source, apk=apk)
            with zipfile.ZipFile(apk, "a") as archive:
                archive.writestr("assets/games/slang/upstream/optional.slang", b"optional")
            with self.assertRaises(ValueError):
                module.verify(source, apk=apk)
            (filtered / "sharp-bilinear-pq.slangp").write_bytes(b"wrong")
            with self.assertRaises(ValueError):
                module.verify(source, filtered=filtered)
