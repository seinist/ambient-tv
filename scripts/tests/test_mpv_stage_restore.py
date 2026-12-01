#!/usr/bin/env python3
"""Check real Git recovery of complete, stale and partially staged MPV sources."""
import pathlib
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
HELPER = ROOT / "scripts/restore_svp_mpv_sources.sh"


class StageRestoreTest(unittest.TestCase):
    def test_partial_checkout_recovery(self):
        # Use the production marker list, so every managed file can be reset
        # independently. Only the pinned patch contents are replaced by small
        # fixtures; backup, restore, apply, stamp and admission run for real.
        text = HELPER.read_text()
        checks = [line.strip().strip("'").split("|", 1)
                  for line in text.split("checks=(\n", 1)[1].split("\n)", 1)[0].splitlines()]
        markers = {}
        for path, marker in checks:
            markers.setdefault(path, []).append(marker)
        bases = {"video/decode/vd_lavc.c": "MediaCodec vendors use the source cadence",
                 "video/out/vo_gpu_next.c": "resize_internal(vo, false);"}
        with tempfile.TemporaryDirectory() as directory:
            tmp = pathlib.Path(directory)
            project = tmp / "project"
            source = tmp / "mpv"
            source.mkdir()
            (project / "scripts").mkdir(parents=True)
            helper = project / "scripts" / HELPER.name
            shutil.copyfile(HELPER, helper)
            patch_dir = project / "native/ambientmpv/patches"
            patch_dir.mkdir(parents=True)

            def git(*args):
                return subprocess.run(["git", "-C", str(source), *args], check=True,
                                      stdout=subprocess.PIPE, stderr=subprocess.PIPE).stdout

            git("init", "-q")
            git("config", "user.name", "Fixture")
            git("config", "user.email", "fixture@example.invalid")
            for path in [*markers, "unmanaged.c"]:
                file = source / path
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text("original\ncontext\nend\n")
            git("add", ".")
            git("commit", "-qm", "pin")
            patch_names = ("mpv-mediacodec-frame-rate.patch", "mpv-android-surface-resize.patch")
            for (path, marker), name in zip(bases.items(), patch_names):
                (source / path).write_text(f"original\n{marker}\ncontext\nend\n")
                (patch_dir / name).write_bytes(git("diff", "--", path))
                git("restore", "--", path)
            stamp = source / ".ambient-svp-stage"

            def apply_base():
                for name in patch_names:
                    git("apply", str(patch_dir / name))

            def reset():
                git("restore", "--source=HEAD", "--staged", "--worktree", "--", ".")
                stamp.unlink(missing_ok=True)
                for file in source.glob(".ambient-svp-previous.*.patch"):
                    file.unlink()
                apply_base()
                (source / "unmanaged.c").write_text("local edit\n")

            def generate():
                for path, values in markers.items():
                    with (source / path).open("a") as out:
                        out.write("\n".join(values) + "\n")
                stamp.write_text("current\n")

            def run(ok=True):
                result = subprocess.run(["bash", str(helper), str(source), "current"],
                                        capture_output=True, text=True, timeout=10)
                self.assertEqual(result.returncode == 0, ok, result.stderr)
                return result

            def verify_restored():
                for path in markers:
                    expected = "original\ncontext\nend\n"
                    if path in bases:
                        expected = f"original\n{bases[path]}\ncontext\nend\n"
                    self.assertEqual((source / path).read_text(), expected, path)
                self.assertEqual((source / "unmanaged.c").read_text(), "local edit\n")
                self.assertEqual(stamp.read_text(), "incomplete\n")
                self.assertTrue(list(source.glob(".ambient-svp-previous.*.patch")))

            reset()
            before = git("diff", "HEAD")
            run()  # Fresh source: no backup or restoration.
            self.assertEqual(git("diff", "HEAD"), before)
            self.assertFalse(stamp.exists())
            generate()
            before = git("diff", "HEAD")
            run()  # Complete, current generation: unchanged.
            self.assertEqual(git("diff", "HEAD"), before)
            self.assertFalse(list(source.glob(".ambient-svp-previous.*.patch")))

            for path in markers:
                for has_stamp in (False, True):
                    with self.subTest(path=path, stamp=has_stamp):
                        reset(); generate()
                        if not has_stamp:
                            stamp.unlink()
                        git("restore", "--", path)
                        before = git("diff", "HEAD", "--", *markers)
                        run(); verify_restored()
                        backup, = source.glob(".ambient-svp-previous.*.patch")
                        self.assertEqual(backup.read_bytes(), before)
                        generate(); before = git("diff", "HEAD")
                        run(); self.assertEqual(git("diff", "HEAD"), before)

            for path, marker in bases.items():
                reset(); generate()
                file = source / path
                file.write_text(file.read_text().replace(marker + "\n", ""))
                run(); verify_restored()

            reset(); generate(); stamp.write_text("old\n")
            run(); verify_restored()
            reset(); generate(); stamp.unlink()
            # Failure after git restore destroys every generated marker.
            # A subsequent retry must still repair both base patches.
            patch = patch_dir / patch_names[1]
            saved = patch.read_bytes()
            patch.write_text("invalid patch\n")
            run(ok=False)
            self.assertEqual(stamp.read_text(), "incomplete\n")
            patch.write_bytes(saved)
            run(); verify_restored()
            generate(); before = git("diff", "HEAD")
            run(); self.assertEqual(git("diff", "HEAD"), before)


if __name__ == "__main__":
    unittest.main()
