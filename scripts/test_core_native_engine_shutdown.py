"""Reproduce the native startup failures against built pinned host libraries.

Set AMBIENT_ENGINE_SMOKE_HARNESS to a compiled native_engine_shutdown_smoke.c
and AMBIENT_ENGINE_SMOKE_{TYRQUAKE,VITAQUAKE3,BOOM3,OPENLARA,NXENGINE,REMINISCENCE} to their matching .so
artifacts. No commercial content is downloaded or required.
"""
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from zipfile import ZipFile


def fixture(root, name):
    if name == "OPENLARA":
        path = root / "level/1/missing.phd"
        path.parent.mkdir(parents=True)
        # OpenLara initializes the GL context asynchronously, then opens the level.
        # Leave the path absent to exercise Core::quit() during context reset.
    elif name == "TYRQUAKE":
        # Valid PACK table, valid but empty WAD2 table, correctly-sized dummy
        # palette and colormap. Draw_Init must fail on the absent conchars lump.
        path = root / "id1/pak0.pak"
        path.parent.mkdir()
        entries = (
            ("gfx.wad", b"WAD2" + struct.pack("<ii", 0, 12)),
            ("gfx/palette.lmp", bytes(768)),
            ("gfx/colormap.lmp", bytes(16385)),
        )
        payload, index = bytearray(), bytearray()
        for filename, data in entries:
            index += struct.pack("<56sii", filename.encode(), 12 + len(payload), len(data))
            payload += data
        path.write_bytes(struct.pack("<4sii", b"PACK", 12 + len(payload), len(index)) + payload + index)
    else:
        path = root / ("baseq3/pak0.pk3" if name == "VITAQUAKE3" else "base/pak000.pk4")
        path.parent.mkdir()
        with ZipFile(path, "w") as archive:
            archive.writestr("synthetic.txt", "Intentionally missing default.cfg.")
    return path


class NativeEngineShutdownTest(unittest.TestCase):
    def smoke(self, name):
        harness = os.getenv("AMBIENT_ENGINE_SMOKE_HARNESS")
        library = os.getenv(f"AMBIENT_ENGINE_SMOKE_{name}")
        if not (harness and library):
            self.skipTest("Opt in with a compiled EGL host harness and pinned core library")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = fixture(root, name)
            result = subprocess.run([harness, library, str(path), str(path.parent)],
                env={**os.environ, "EGL_PLATFORM": "surfaceless"}, capture_output=True,
                text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            # exit(0) is also a regression: a real pass must return to the harness.
            self.assertIn("PASS engine fatal startup requested shutdown exactly once", result.stdout)

    def test_nxengine_rejects_missing_and_truncated_selected_executable(self):
        harness = os.getenv("AMBIENT_ENGINE_SMOKE_HARNESS")
        library = os.getenv("AMBIENT_ENGINE_SMOKE_NXENGINE")
        if not (harness and library):
            self.skipTest("Opt in with a compiled host harness and pinned NXEngine library")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            # If the core ignored the selected uppercase filename, both cases
            # would report that Doukutsu.exe cannot be opened.
            path = root / "DOUKUTSU.EXE"
            for expected in ("executable cannot be opened", "executable is truncated or incompatible",
                             "executable has an incompatible stage table"):
                if "truncated" in expected:
                    path.write_bytes(b"MZ" + bytes(64))
                elif "stage table" in expected:
                    with path.open("wb") as file:
                        file.write(b"MZ")
                        file.truncate(0x16778c)
                        file.seek(0x937b0)
                        file.write(b"A" * 32)  # fixed-width, unterminated tileset name
                result = subprocess.run([harness, library, str(path), str(root), "reject"],
                                        capture_output=True, text=True, timeout=30)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn("PASS engine rejected invalid content", result.stdout)
                self.assertIn(expected, result.stderr)

    def test_reminiscence_rejects_missing_resources_and_truncated_aba(self):
        harness = os.getenv("AMBIENT_ENGINE_SMOKE_HARNESS")
        library = os.getenv("AMBIENT_ENGINE_SMOKE_REMINISCENCE")
        if not (harness and library):
            self.skipTest("Opt in with a compiled host harness and pinned REminiscence library")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "LEVEL1.MAP"
            path.write_bytes(b"synthetic incomplete level")
            for expected in ("FB_TXT.FNT", "ABA directory is truncated"):
                if expected.startswith("ABA"):
                    path = root / "DEMO_UK.ABA"
                    path.write_bytes(struct.pack(">H", 2))  # directory entries absent
                result = subprocess.run([harness, library, str(path), str(root), "reject"],
                                        capture_output=True, text=True, timeout=30)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn("PASS engine rejected invalid content", result.stdout)
                self.assertIn(expected, result.stderr)

    def test_tyrquake_missing_wad_lump(self):
        self.smoke("TYRQUAKE")

    def test_vitaquake3_missing_default(self):
        self.smoke("VITAQUAKE3")

    def test_boom3_missing_default(self):
        self.smoke("BOOM3")

    def test_openlara_missing_level_requests_shutdown(self):
        self.smoke("OPENLARA")
