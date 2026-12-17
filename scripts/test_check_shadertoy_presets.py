import json
from pathlib import Path
import tempfile
import unittest

import check_shadertoy_presets as check


class ShadertoyPresetsTest(unittest.TestCase):
    def make(self, root, presets, files, license_text="| A |"):
        root = Path(root)
        for name, data in files.items():
            (root / name).parent.mkdir(parents=True, exist_ok=True)
            (root / name).write_bytes(data)
        (root / "presets.json").write_text(json.dumps({"schema": 1, "presets": presets}))
        (root / "LICENSE.md").write_text(license_text)
        return root

    def preset(self, **extra):
        return {"id": "a", "name": "A", "author": "x", "shader": "shaders/a.glsl",
                "channels": ["audio", "", "", ""], "license": "MIT", "load": 2, **extra}

    def test_shipped_presets_are_valid(self):
        self.assertGreaterEqual(len(check.validate_list()), 29)

    def test_valid_list(self):
        with tempfile.TemporaryDirectory() as root:
            presets = check.validate_list(self.make(root, [self.preset()], {"shaders/a.glsl": b"x"}))
            self.assertEqual(["a"], [p["id"] for p in presets])

    def test_rejects_missing_texture_unknown_license_and_stray_files(self):
        cases = [
            ([self.preset(shader="A.glsl")], {"A.glsl": b"x"}),
            ([self.preset(channels=["audio", "textures/t.png", "", ""])], {"shaders/a.glsl": b"x"}),
            ([self.preset(license="GPL")], {"shaders/a.glsl": b"x"}),
            ([self.preset(load=7)], {"shaders/a.glsl": b"x"}),
            ([self.preset()], {"shaders/a.glsl": b"x", "shaders/b.glsl": b"y"}),
            ([self.preset(channels=["../x", "", "", ""])], {"shaders/a.glsl": b"x"}),
            ([self.preset(), self.preset()], {"shaders/a.glsl": b"x"}),
        ]
        for presets, files in cases:
            with tempfile.TemporaryDirectory() as root:
                with self.assertRaises(ValueError):
                    check.validate_list(self.make(root, presets, files))

    def test_every_preset_is_credited(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaises(ValueError):
                check.validate_list(self.make(root, [self.preset()], {"shaders/a.glsl": b"x"}, license_text="none"))


if __name__ == "__main__":
    unittest.main()
