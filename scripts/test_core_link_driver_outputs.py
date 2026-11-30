"""Driver-level output and depfile provenance, independent of the catalog."""
from pathlib import Path
import tempfile
import unittest

from core_link_evidence import dependency_file, output_file


class CoreLinkDriverOutputsTest(unittest.TestCase):
    def test_forwarded_options_are_not_driver_options(self):
        with tempfile.TemporaryDirectory() as temp:
            cwd = Path(temp)
            for option in ("-MT", "-MQ", "-include", "-I", "-D", "-U", "-Xclang",
                           "-Xassembler", "-Xlinker", "-Xpreprocessor", "-mllvm"):
                for fake in ("-o", "-MD", "-MMD", "-MF", "-MFfake.d", "-Wp,-MD,fake.d", "--"):
                    with self.subTest(option=option, fake=fake):
                        args = ["-c", "source.c", option, fake, "-o", "real.o"]
                        self.assertEqual(output_file(args, cwd), cwd / "real.o")
                        self.assertIsNone(dependency_file(args, cwd))
                        args += ["-MMD", "-MF", "real.d"]
                        self.assertEqual(dependency_file(args, cwd), cwd / "real.d")

    def test_explicit_and_implicit_outputs(self):
        cwd = Path.cwd()
        cases = [
            (["-MT", "-o", "-o", "real.o", "-MD"], "real.o", "real.d"),
            (["-MT", "-MD", "-MF", "stale.d", "-o", "real.o"], "real.o", None),
            (["-o", "first.o", "-o", "last.o", "-MMD"], "last.o", "last.d"),
            (["-o", "real.o", "-MD", "-MFjoined.d"], "real.o", "joined.d"),
            (["-Wp,-MMD,forward.d", "-o", "real.o"], "real.o", "forward.d"),
            (["-o", "real.o", "--", "-MD", "-o", "fake.o"], "real.o", None),
            (["--", "-o", "fake.o", "-MD"], None, None),
            (["-f", "elf64", "-o", "asm.o", "input.asm"], "asm.o", None),
        ]
        for args, output, dep in cases:
            with self.subTest(args=args):
                self.assertEqual(output_file(args, cwd), cwd / output if output else None)
                self.assertEqual(dependency_file(args, cwd), cwd / dep if dep else None)

    def test_missing_operand_is_not_evidence(self):
        cwd = Path.cwd()
        for option in ("-o", "-MF", "-Xclang", "-Xlinker", "-MT"):
            for parse in (output_file, dependency_file):
                with self.subTest(option=option, parse=parse.__name__):
                    with self.assertRaisesRegex(ValueError, "Missing compiler argument"):
                        parse(["-o", "real.o", "-MD", option], cwd)
