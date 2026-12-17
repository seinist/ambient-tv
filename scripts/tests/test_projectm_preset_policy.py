"""Android preset policy: what the audit leaves out of the APK and what the rotation treats as heavy."""
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import projectm_preset_policy as policy  # noqa: E402


def row(status="ok", frame=10.0, luma=40.0, spread=20.0, brightest=255.0):
    return {"status": status, "load": 50.0, "frame": frame, "p90": frame, "luma": luma, "spread": spread,
            "max": brightest}


class ClassifyTests(unittest.TestCase):
    def test_only_failures_that_happen_on_every_device_are_left_out(self):
        audit = {"a.milk": row(), "b.milk": row(), "c.milk": row(),
                 "failed.milk": row("failed"), "mesa-shader.milk": row("shadererror"), "gl.milk": row("glerror"),
                 "crash.milk": row("crash11"), "hang.milk": row("hang"), "dark.milk": row(luma=0.0, spread=0.0, brightest=0.0),
                 "heavy.milk": row(frame=40.0), "slow.milk": row(frame=19.9)}
        result, median = policy.classify(audit)
        self.assertEqual(10.0, median)
        self.assertEqual({"failed.milk": ("exclude", "failed"), "crash.milk": ("exclude", "crash11"),
                          "hang.milk": ("exclude", "hang"), "heavy.milk": ("heavy", "4.0x")}, result)


class ApplyTests(unittest.TestCase):
    def test_bundle_leaves_out_excluded_and_lists_heavy(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "pack"
            for name in ("A/one.milk", "A/two.milk", "B/three.milk"):
                (source / name).parent.mkdir(parents=True, exist_ok=True)
                (source / name).write_text(name)
            (source / ".git").mkdir()
            (source / ".git" / "x.milk").write_text("not a preset")
            policy_file = root / "cream.tsv"
            policy.write_policy(policy_file, {"A/two.milk": ("exclude", "failed"), "B/three.milk": ("heavy", "3.0x")},
                                ["pack=cream", "commit=abc"])
            assets = root / "assets"
            self.assertEqual((2, 1, 1, 0), policy.apply(policy_file, source, assets, "cream", "abc"))
            self.assertEqual("cream/A/one.milk\ncream/B/three.milk\n", (assets / "index.txt").read_text())
            self.assertEqual("cream/B/three.milk\n", (assets / "heavy.txt").read_text())
            self.assertFalse((assets / "presets/cream/A/two.milk").exists())
            self.assertEqual("A/one.milk", (assets / "presets/cream/A/one.milk").read_text())

    def test_only_verified_presets_are_bundled_optimized(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "pack"
            source.mkdir()
            preset = "[preset00]\nzoom=1\nper_frame_1=zoom=1.01;\nper_pixel_1=rot=0.1*sin(time);\n"
            (source / "a.milk").write_text(preset)
            (source / "b.milk").write_text(preset)
            policy.write_policy(root / "cream.tsv", {}, ["pack=cream", "commit=abc"])
            verified = root / "cream-optimized.txt"
            verified.write_text(f"# pack=cream\n# commit=abc\n# optimizer={policy.optimizer_digest()}\na.milk\n")
            assets = root / "assets"
            self.assertEqual((2, 0, 0, 1), policy.apply(root / "cream.tsv", source, assets, "cream", "abc", verified))
            self.assertNotIn("per_pixel", (assets / "presets/cream/a.milk").read_text())
            self.assertEqual(preset, (assets / "presets/cream/b.milk").read_text())
            verified.write_text("# pack=cream\n# commit=abc\n# optimizer=older\na.milk\n")
            with self.assertRaises(SystemExit):
                policy.apply(root / "cream.tsv", source, root / "again", "cream", "abc", verified)

    def test_verified_means_identical_checkpoints_of_a_loaded_preset(self):
        original = {"a.milk": ("ok", "1,2"), "b.milk": ("ok", "1,2"), "c.milk": ("failed", "1,2")}
        optimized = {"a.milk": ("ok", "1,2"), "b.milk": ("ok", "1,3"), "c.milk": ("failed", "1,2")}
        self.assertEqual(["a.milk"], policy.verified_identical(original, optimized))

    def test_a_policy_for_another_pack_revision_is_refused(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "pack").mkdir()
            policy.write_policy(root / "cream.tsv", {}, ["pack=cream", "commit=old"])
            with self.assertRaises(SystemExit):
                policy.apply(root / "cream.tsv", root / "pack", root / "assets", "cream", "new")
            policy.write_policy(root / "cream.tsv", {"gone.milk": ("heavy", "3x")}, ["pack=cream", "commit=new"])
            with self.assertRaises(SystemExit):
                policy.apply(root / "cream.tsv", root / "pack", root / "assets", "cream", "new")


if __name__ == "__main__":
    unittest.main()
