import os
from pathlib import Path
import shutil
import shlex
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from core_link_evidence import depfile_rule, read_depfile, source_dependencies, target_commands


class CoreDepfileIdentityTests(unittest.TestCase):
    def test_primary_rule_and_budgets(self):
        self.assertEqual(depfile_rule("a\\ b.o other.o: src/a.c src/a\\ b.h\nphony.h:\n", "a.d"),
                         (["a b.o", "other.o"], ["src/a.c", "src/a b.h"]))
        for rule in (": src/a.c\n", "   : src/a.c\n", "no colon\n"):
            with self.subTest(rule=rule), self.assertRaisesRegex(ValueError, "Invalid compiler"):
                depfile_rule(rule, "a.d")
        with patch("core_link_evidence.DEPFILE_WORD_LIMIT", 3):
            self.assertEqual(depfile_rule("a.o: a.c h.h", "a.d"), (["a.o"], ["a.c", "h.h"]))
            with self.assertRaisesRegex(ValueError, "path budget"):
                depfile_rule("a.o: a.c h.h x.h", "a.d")
        with patch("core_link_evidence.DEPFILE_PATH_LIMIT", 3):
            self.assertEqual(depfile_rule("a.o: a.c", "a.d"), (["a.o"], ["a.c"]))
            with self.assertRaisesRegex(ValueError, "path budget"):
                depfile_rule("a.o: aa.c", "a.d")

    def test_regular_bounded_depfile(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            file = root / "a.d"
            with patch("core_link_evidence.DEPFILE_BYTE_LIMIT", 8):
                file.write_bytes(b"a.o: a.c")
                self.assertEqual(read_depfile(file), "a.o: a.c")
                file.write_bytes(b"a.o: a.c\n")
                with self.assertRaisesRegex(ValueError, "size/type"):
                    read_depfile(file)
            file.unlink()
            file.mkdir()
            with self.assertRaisesRegex(ValueError, "size/type"):
                read_depfile(file)
            file.rmdir()
            if hasattr(os, "mkfifo"):
                os.mkfifo(file)
                with self.assertRaisesRegex(ValueError, "size/type"):
                    read_depfile(file)
            file.unlink(missing_ok=True)
            file.write_bytes(b"\xff")
            with self.assertRaises(UnicodeDecodeError):
                read_depfile(file)
            for size in (0, 1, 65535, 65536, 65537, 131072):
                file.write_bytes(b"x" * size)
                self.assertEqual(read_depfile(file), "x" * size)
            original_read = os.read
            def changing_read(fd, count):
                chunk = original_read(fd, count)
                with file.open("ab") as stream:
                    stream.write(b"x")
                return chunk
            with patch("core_link_evidence.os.read", changing_read):
                with self.assertRaisesRegex(ValueError, "changed during read"):
                    read_depfile(file)

    def test_actual_compiler_depfile_identity(self):
        compiler = shutil.which("clang")
        if compiler is None:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/a b.c").write_text('#include "a b.h"\nint pixel = VALUE;\n')
            (root / "src/a b.h").write_text("#define VALUE 5\n")
            (root / "src/other.c").write_text("int other = 2;\n")
            def compile_with(source, output, *flags):
                args = ["-fPIC", *flags, "-c", source, "-o", output]
                subprocess.run([compiler, *args], cwd=root, check=True, capture_output=True)
                return args
            source = "src/a b.c"
            output = "a b.o"
            expected = {root / source, root / "src/a b.h"}
            for flags in (("-MMD", "-MF", "current.d"), ("-MD", "-MFcurrent.d"),
                          ("-Wp,-MD,current.d",), ("-Wp,-MMD,current.d",),
                          ("-MMD", "-MF", "current.d", "-MT", "alias"),
                          ("-MMD", "-MF", "current.d", "-MQ", "alias with space")):
                with self.subTest(flags=flags):
                    args = compile_with(source, output, *flags)
                    self.assertEqual(source_dependencies(args, root), expected)
            args = compile_with(source, output, "-MMD", "-MF", "current.d")
            valid = (root / "current.d").read_bytes()
            compile_with("src/other.c", output, "-MMD", "-MF", "current.d")
            with self.assertRaisesRegex(ValueError, "primary source"):
                source_dependencies(args, root)
            (root / "src/wrapper.c").write_text('#include "a b.c"\n')
            compile_with("src/wrapper.c", output, "-MMD", "-MF", "current.d")
            self.assertIn("src/a b.c", depfile_rule((root / "current.d").read_text(), "current.d")[1])
            with self.assertRaisesRegex(ValueError, "primary source"):
                source_dependencies(args, root)
            compile_with(source, "other.o", "-MMD", "-MF", "current.d")
            with self.assertRaisesRegex(ValueError, "object output"):
                source_dependencies(args, root)
            # Even an otherwise plausible rule with the same object name
            # cannot supply patched headers for a different primary source.
            (root / "current.d").write_text("a\\ b.o: src/other.c src/phantom.h\n")
            log = shlex.join([compiler, *args]) + "\n" + shlex.join(
                [compiler, "-shared", output, "-o", "core.so"])
            with self.assertRaisesRegex(ValueError, "primary source"):
                target_commands(log, root, root, root / "core.so", ("phantom.h",))
            compile_with(source, output, "-MMD", "-MF", "current.d")
            self.assertEqual((root / "current.d").read_bytes(), valid)
            subprocess.run([compiler, "-shared", output, "-o", "core.so"],
                           cwd=root, check=True, capture_output=True)
            _, proof = target_commands(log, root, root, root / "core.so", ("a b.h",))
            self.assertEqual(proof["patched_source_evidence"], {"a b.h": True})


if __name__ == "__main__":
    unittest.main()
