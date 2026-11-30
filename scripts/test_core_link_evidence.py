import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from core_link_evidence import depfile_prerequisites, source_dependencies, target_commands


class CoreLinkEvidenceTests(unittest.TestCase):
    def test_make_filename_escaping(self):
        rule = ("target\\ with\\ space.o: src/a.c src/a\\ b.h src/a\\#b.h "
                "src/a$$b.h src/a'b.h src/a\\b.h src/a:b.h \\\n"
                " src/a\\\\\\ b.h\nsrc/a\\ b.h:\n")
        expected = ["src/a.c", "src/a b.h", "src/a#b.h", "src/a$b.h",
                    "src/a'b.h", "src/a\\b.h", "src/a:b.h", "src/a\\ b.h"]
        self.assertEqual(depfile_prerequisites(rule, "fixture.d"), expected)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "a.d").write_text(rule)
            self.assertEqual(source_dependencies(["-c", "src/a.c", "-MFa.d"], root),
                             {root / name for name in expected})

    def test_unicode_whitespace_and_literal_backslash_before_colon(self):
        # GCC emits these bytes literally in prerequisites. Unicode spaces
        # are filename characters, not Make token separators.
        rule = "a.o: src/a.c src/a\u00a0b.h src/a\\:b.h src/a\\\\#b.h\n"
        self.assertEqual(depfile_prerequisites(rule, "fixture.d"),
                         ["src/a.c", "src/a\u00a0b.h", "src/a\\:b.h", "src/a\\#b.h"])

    def test_empty_and_malformed_rules(self):
        for rule in ("", "missing separator\n", "a\\:b\n", "# comment\n"):
            with self.subTest(rule=rule), self.assertRaisesRegex(ValueError, "Invalid compiler dependency rule"):
                depfile_prerequisites(rule, "fixture.d")
        self.assertEqual(depfile_prerequisites("a.o: a.c # comment\nb.h:\n", "fixture.d"), ["a.c"])
        self.assertEqual(depfile_prerequisites("a.o b.o: a.c\n", "fixture.d"), ["a.c"])

    def test_reads_only_reachable_objects_once(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "a.d").write_text("a.o: src/a.c src/shared.h\n")
            (root / "b.d").write_text("b.o: src/b.c src/shared.h\n")
            (root / "unrelated.d").write_text("unrelated.o: src/unrelated.c src/unused.h\n")
            log = ("clang -c src/a.c -MF a.d -o a.o\n"
                   "clang -c src/b.c -MF b.d -o b.o\n"
                   "clang -c src/unrelated.c -MF unrelated.d -o unrelated.o\n"
                   "clang -shared a.o b.o -o libretro.so\n")
            with patch("core_link_evidence.source_dependencies", wraps=source_dependencies) as reads:
                _, result = target_commands(log, root, root, root / "libretro.so",
                                            ("a.c", "b.c", "shared.h"))
                self.assertEqual(reads.call_count, 2)
            self.assertEqual(result["linked_source_files"], ["src/a.c", "src/b.c", "src/shared.h"])
            self.assertEqual(result["patched_source_evidence"], {"a.c": True, "b.c": True, "shared.h": True})
            with self.assertRaisesRegex(ValueError, "Missing linked patched-source evidence"):
                target_commands(log, root, root, root / "libretro.so", ("unused.h",))


if __name__ == "__main__":
    unittest.main()
