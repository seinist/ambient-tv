"""The fragment-only FBO stager is atomic, idempotent and refuses partial or foreign input."""
import pathlib
import sys
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import prepare_mpv_placebo_afbc as stager  # noqa: E402


def pinned(replacements):
    """A fixture holding every anchor once, separated by unrelated lines."""
    return "".join(f"// line {i}\n{old}" for i, (old, _) in enumerate(replacements)) + "// end\n"


class PlaceboAfbcStagerTest(unittest.TestCase):
    def tree(self, root: pathlib.Path):
        for name, replacements in stager.FILES:
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(pinned(replacements))

    def snapshot(self, root):
        return {name: (root / name).read_text() for name, _ in stager.FILES}

    def test_applies_every_edit_once_and_is_idempotent(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            self.tree(root)
            stager.prepare(root)
            first = self.snapshot(root)
            for name, replacements in stager.FILES:
                for old, new in replacements:
                    self.assertEqual(first[name].count(new), 1, (name, new))
            stager.prepare(root)
            self.assertEqual(first, self.snapshot(root))

    def test_default_off_keeps_storage_unless_option(self):
        renderer = dict(stager.FILES)["src/renderer.c"]
        storable = next(new for old, new in renderer if ".storable" in old)
        # Without the option every FBO keeps the original storage rule.
        self.assertIn("(fmt->caps & PL_FMT_CAP_STORABLE) &&", storable)
        self.assertIn("!pass->params->ambient_fragment_fbos || pass->ambient_storage_fbo", storable)
        # Every compute writer asks for storage and resets the request afterwards.
        texts = "".join(new for _, new in renderer)
        self.assertEqual(texts.count("pass->ambient_storage_fbo = true"), 2)
        self.assertEqual(texts.count("pass->ambient_storage_fbo = false"), 3)
        self.assertIn("pl_shader_is_compute(img->sh)", texts)

    def test_mismatch_in_any_file_writes_nothing(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            self.tree(root)
            (root / "src/options.c").write_text("// a different libplacebo\n")
            before = self.snapshot(root)
            with self.assertRaises(ValueError):
                stager.prepare(root)
            self.assertEqual(before, self.snapshot(root))

    def test_partial_stage_is_refused(self):
        _, replacements = stager.FILES[2]
        data = pinned(replacements)
        old, new = replacements[0]
        partial = data.replace(old, new)
        with self.assertRaises(ValueError):
            stager.transform(partial, replacements)


if __name__ == "__main__":
    unittest.main()
