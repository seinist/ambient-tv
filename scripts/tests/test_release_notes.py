import importlib.util
import pathlib
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("release_notes", pathlib.Path(__file__).resolve().parents[1] / "release_notes.py")
notes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(notes)


def release(tag, date="2026-12-01T00:00:00Z", draft=False):
    return {"tag_name": tag, "published_at": date, "draft": draft}


class ReleaseNotesTests(unittest.TestCase):
    def test_channel_partition(self):
        for tag, expected in [
            ("v1.0.0-beta", "app"),
            ("cores-20261205-123-1", "baseline"),
            ("core-experiments-optimized--20261205-123-1", "optimized"),
            ("core-experiments-optimized-a57--20261205-123-1", "optimized-a57"),
            ("shader-packs-20261205-123-1", "shaders"),
            ("shader-packs-" + "a" * 40, "shaders"),
            ("lang-packs-0123456789ab", "languages"),
            ("lang-packs-0123", None),
            ("core-experiments-o3--20261205-123-1", None),
        ]:
            with self.subTest(tag=tag):
                self.assertEqual(notes.channel(tag), expected)

    def test_exclude_draft_current_and_other_profiles(self):
        a = "cores-20261201-1-1"
        b = "cores-20261202-2-1"
        current = "cores-20261203-3-1"
        items = [release(a), release(b, "2026-12-02T00:00:00Z"),
                 release(current), release("cores-20261204-4-1", draft=True),
                 release("core-experiments-optimized--20261205-5-1")]
        self.assertEqual([r["tag_name"] for r in notes.published(items, "baseline", current)], [b, a])

    def test_changes_and_full_comparison(self):
        old = "shader-packs-20261201-1-1"
        head = "b" * 40
        with patch.object(notes, "previous_ancestor", return_value=(old, "a" * 40)), \
             patch.object(notes, "git", return_value="c" * 40 + "\tImprove HDR shaders") as git:
            result = notes.make_notes("owner/repo", "shaders", "shader-packs-20261202-2-1", head, "Signed package", [])
        self.assertIn("Improve HDR shaders", result)
        self.assertIn(old + "..." + head, result)
        self.assertIn("shader_packs/", git.call_args.args)

    def test_initial_release(self):
        with patch.object(notes, "previous_ancestor", return_value=(None, None)):
            result = notes.make_notes("owner/repo", "app", "v1.0", "b"*40, "App", [])
        self.assertIn("Initial release", result)

    def test_wrong_channel_is_rejected(self):
        with self.assertRaises(ValueError):
            notes.make_notes("owner/repo", "app", "cores-20261201-1-1", "b"*40, "", [])


if __name__ == "__main__":
    unittest.main()
