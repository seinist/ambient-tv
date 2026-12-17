"""Android preset policy: what the audit leaves out of the APK and what the rotation treats as heavy."""
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import projectm_preset_policy as policy  # noqa: E402


def row(status="ok", frame=10.0, luma=40.0, spread=20.0):
    return {"status": status, "load": 50.0, "frame": frame, "p90": frame, "luma": luma, "spread": spread}


class ClassifyTests(unittest.TestCase):
    def test_failures_crashes_hangs_and_blank_presets_are_left_out(self):
        audit = {"a.milk": row(), "b.milk": row(), "c.milk": row(),
                 "failed.milk": row("failed"), "gl.milk": row("glerror"), "crash.milk": row("crash11"),
                 "hang.milk": row("hang"), "dark.milk": row(luma=0.0, spread=0.0),
                 "slow-start.milk": row(luma=0.0, spread=0.0), "heavy.milk": row(frame=40.0)}
        long = {"dark.milk": row(luma=0.5, spread=0.4), "slow-start.milk": row(luma=30.0, spread=12.0)}
        result, median = policy.classify(audit, long)
        self.assertEqual(10.0, median)
        self.assertEqual({"failed.milk": ("exclude", "failed"), "gl.milk": ("exclude", "glerror"),
                          "crash.milk": ("exclude", "crash11"), "hang.milk": ("exclude", "hang"),
                          "dark.milk": ("exclude", "blank"), "heavy.milk": ("heavy", "4.0x")}, result)

    def test_a_short_dark_render_alone_never_excludes(self):
        result, _ = policy.classify({"a.milk": row(), "dark.milk": row(luma=0.0, spread=0.0)})
        self.assertEqual({}, result)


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
            self.assertEqual((2, 1, 1), policy.apply(policy_file, source, assets, "cream", "abc"))
            self.assertEqual("cream/A/one.milk\ncream/B/three.milk\n", (assets / "index.txt").read_text())
            self.assertEqual("cream/B/three.milk\n", (assets / "heavy.txt").read_text())
            self.assertFalse((assets / "presets/cream/A/two.milk").exists())
            self.assertEqual("A/one.milk", (assets / "presets/cream/A/one.milk").read_text())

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
