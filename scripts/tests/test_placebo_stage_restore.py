"""Exercise the canonical libplacebo recovery tail using real Git and shell."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
STAGE = ROOT / "scripts/prepare_mpv_ffmpeg.sh"
FILES = {
    "src/include/libplacebo/colorspace.h": "ambient_nlq_clamp",
    "src/include/libplacebo/utils/libav_internal.h": "out->ambient_tpb",
    "src/shaders/colorspace.c": "ambient_tpb_reshape",
    "src/opengl/gpu_pass.c": "struct vertex_upload_cache",
}


class PlaceboStageRestoreTest(unittest.TestCase):
    def test_partial_and_old_stages(self):
        # Execute the production tail, not a separately implemented restore.
        source = STAGE.read_text()
        tail = source[source.index("# Keep libplacebo's public metadata struct"):]
        for mask in range(1 << len(FILES)):
            with self.subTest(mask=mask), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                checkout = root / "deps/libplacebo"
                checkout.mkdir(parents=True)
                scripts = root / "scripts"
                scripts.mkdir()
                for name in FILES:
                    path = checkout / name
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text("pinned\n")
                unrelated = checkout / "unrelated.c"
                unrelated.write_text("pinned unrelated\n")
                def git(*args):
                    return subprocess.run(["git", "-C", str(checkout), *args],
                                          check=True, capture_output=True, text=True)
                git("init", "-q")
                git("add", ".")
                git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                    "commit", "-qm", "pinned")
                for i, (name, marker) in enumerate(FILES.items()):
                    path = checkout / name
                    path.write_text("obsolete " + marker + "\n" if mask & (1 << i)
                                    else "untouched local edit\n")
                unrelated.write_text("preserved\n")
                # Stub only the downstream stager. Check its actual input,
                # including failure before publication and a second retry.
                (scripts / "prepare_mpv_fel_libplacebo.py").write_text(
                    "import os, pathlib, sys\n"
                    "root = pathlib.Path(sys.argv[1])\n"
                    f"files = {FILES!r}\n"
                    "for i, (name, marker) in enumerate(files.items()):\n"
                    "    path = root / name\n"
                    "    expected = 'pinned\\n' if int(os.environ['MASK']) & (1 << i) else 'untouched local edit\\n'\n"
                    "    assert path.read_text() == expected, (name, path.read_text())\n"
                    "assert (root / 'unrelated.c').read_text() == 'preserved\\n'\n"
                    "if os.environ['FAIL_STAGE'] == '1':\n"
                    "    name, marker = list(files.items())[-1]\n"
                    "    (root / name).write_text('interrupted ' + marker + '\\n')\n"
                    "    sys.exit(5)\n"
                    "for name, marker in files.items():\n"
                    "    (root / name).write_text('current ' + marker + '\\n')\n"
                )
                env = dict(os.environ, ROOT=str(root), BUILD=str(root), MASK=str(mask), FAIL_STAGE="1")
                failed = subprocess.run(["bash", "-euo", "pipefail", "-c", tail], env=env,
                                        capture_output=True, text=True)
                self.assertEqual(failed.returncode, 5, failed.stderr)
                # Retrying must restore the newly interrupted fourth file
                # as well as retain any unrelated edits in unmarked files.
                env.update(MASK=str(mask | 8), FAIL_STAGE="0")
                retry = subprocess.run(["bash", "-euo", "pipefail", "-c", tail], env=env,
                                       capture_output=True, text=True)
                self.assertEqual(retry.returncode, 0, retry.stderr)
                for name, marker in FILES.items():
                    self.assertEqual((checkout / name).read_text(), "current " + marker + "\n")
                env["MASK"] = "15"
                subprocess.run(["bash", "-euo", "pipefail", "-c", tail], env=env, check=True)
                self.assertEqual(unrelated.read_text(), "preserved\n")


if __name__ == "__main__":
    unittest.main()
