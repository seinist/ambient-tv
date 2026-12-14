"""Unit tests for the ELF 16-KiB release gate."""
import pathlib
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
from check_elf_page_alignment import alignments, validate


class ElfAlignmentTest(unittest.TestCase):
    def test_valid_16k_segments(self):
        dump = """
Program Headers:
  Type           Offset             VirtAddr           PhysAddr
                 FileSiz            MemSiz              Flags  Align
  LOAD           0x0000000000000000 0x0000000000000000 0x0000000000000000 0x000800 0x000800 R   0x4000
  LOAD           0x0000000000004000 0x0000000000004000 0x0000000000004000 0x001000 0x002000 R E 0x4000
"""
        self.assertEqual([0x4000, 0x4000], alignments(dump))
        self.assertTrue(validate(dump))

    def test_bad_4k_page_alignment(self):
        self.assertFalse(validate("LOAD 0x0000 0x0000 0x0000 0x0200 0x0300 R E 0x1000"))
        self.assertFalse(validate("LOAD 0x0000 0x0000 0x0000 0x0200 0x0300 R E 0x4000\nLOAD 0 0 0 0 0 RW 0x1000"))

    def test_reject_missing_or_malformed_segments(self):
        self.assertFalse(validate(""))
        self.assertFalse(validate("No program headers."))
        self.assertFalse(validate("LOAD 0x0 0x0 X 0xnothex"))
        self.assertFalse(validate("  NOTE 0x0000 0x0000 R 0x1000"))

    def test_reject_mixed_invalid_load_rows(self):
        good = "LOAD 0x294 0x4294 0x4294 0x8 0x8 R E 0x4000"
        for bad in ("LOAD", "LOAD 0 0 0 0 0 R missing", "LOAD 0 0 0 0 0 R X 0x4000",
                    "LOAD 0x0 0x0 0x4000", "LOAD 0 0 0 0 0 RW 0x5000",
                    "LOAD 0x294 0x4295 0x4295 0x8 0x8 R E 0x4000",
                    "LOAD 0x294 0x4294 0x4294 0x8 0x8 R E 0x8000"):
            with self.subTest(bad=bad):
                self.assertFalse(validate(good + "\n" + bad))
                self.assertFalse(validate(bad + "\n" + good))

    def test_valid_larger_and_unaligned_but_congruent_offsets(self):
        for good in ("LOAD 0x294 0x4294 0x4294 0x8 0x8 R E 0x4000",
                     "LOAD 0x234 0x20234 0x20234 0x8 0x8 RW 0x10000",
                     "LOAD 0 0 0 8 8 16384", "LOAD 0X234 0X8234 0X8234 8 8 R 32768"):
            with self.subTest(good=good):
                self.assertTrue(validate(good))


if __name__ == "__main__":
    unittest.main()
