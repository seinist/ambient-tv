"""build.sh keeps the R8 mapping of every packaged release APK (AGP 9 layout included)."""

import os
from pathlib import Path
import subprocess
import tempfile
import unittest


BUILD_SCRIPT = Path(__file__).resolve().parents[2] / "build.sh"
OUTPUTS = "app/build/outputs/mapping/release/mapping.txt"
INTERMEDIATES = "app/build/intermediates/mapping/release/minifyReleaseWithR8/mapping.txt"


class R8MappingRetentionTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        (self.root / "dist").mkdir()

    def write_mapping(self, relative: str, map_id: str, mtime: float | None = None) -> None:
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f"# compiler: R8\n# pg_map_id: {map_id}\nfoo.Bar -> a:\n")
        if mtime is not None:
            os.utime(path, (mtime, mtime))

    def keep(self) -> subprocess.CompletedProcess:
        return subprocess.run(
            ["bash", "-c", 'source "$1"\nROOT_DIR="$2"\nDIST_DIR="$ROOT_DIR/dist"\nkeep_r8_mapping arm64 release',
             "test-r8-mapping", str(BUILD_SCRIPT), str(self.root)],
            text=True, capture_output=True, timeout=15,
        )

    def kept(self) -> list[str]:
        directory = self.root / "dist/mappings"
        return sorted(path.name for path in directory.iterdir()) if directory.is_dir() else []

    def test_agp9_keeps_the_intermediate_text_mapping(self) -> None:
        # AGP 9 publishes only mapping.prt under outputs/.
        (self.root / "app/build/outputs/mapping/release").mkdir(parents=True)
        (self.root / "app/build/outputs/mapping/release/mapping.prt").write_bytes(b"partitioned")
        self.write_mapping(INTERMEDIATES, "60857f5d3b06007c4ad1")
        result = self.keep()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.kept(), ["ambient-tv-arm64-release-60857f5d3b06.txt"])

    def test_stale_outputs_copy_does_not_shadow_this_build(self) -> None:
        self.write_mapping(OUTPUTS, "aaaaaaaaaaaaaaaa", mtime=1_600_000_000)
        self.write_mapping(INTERMEDIATES, "60857f5d3b06007c4ad1")
        self.assertEqual(self.keep().returncode, 0)
        self.assertEqual(self.kept(), ["ambient-tv-arm64-release-60857f5d3b06.txt"])

    def test_agp8_outputs_mapping_still_works(self) -> None:
        self.write_mapping(OUTPUTS, "bbbbbbbbbbbbbbbb")
        self.assertEqual(self.keep().returncode, 0)
        self.assertEqual(self.kept(), ["ambient-tv-arm64-release-bbbbbbbbbbbb.txt"])

    def test_missing_mapping_only_warns(self) -> None:
        result = self.keep()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("No R8 mapping found", result.stdout + result.stderr)
        self.assertEqual(self.kept(), [])


if __name__ == "__main__":
    unittest.main()
