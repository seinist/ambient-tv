"""Archive mutations must not grant evidence to unproven object generations."""
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile
import unittest

from core_link_evidence import target_commands, update_archive


class ArchiveProvenanceTests(unittest.TestCase):
    def test_conditional_replacement_does_not_credit_skipped_object(self):
        compiler, ar, nm = (shutil.which(tool) for tool in ("clang", "llvm-ar", "nm"))
        if not compiler or not ar or not nm:
            self.skipTest("clang, llvm-ar or nm unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "old").mkdir()
            (root / "new").mkdir()
            log = []

            def run(tool, *args):
                command = [tool, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))

            for name, body, output in (
                ("old", "int old_member(void) { return 1; }", "old/member.o"),
                ("new", "int new_member(void) { return 2; }", "new/member.o"),
                ("entry", "int entry(void) { return 3; }", "entry.o"),
            ):
                (root / "src" / (name + ".c")).write_text(body)
                run(compiler, "-fPIC", "-c", "src/" + name + ".c", "-o", output)
            os.utime(root / "new/member.o", (1000000000, 1000000000))
            run(ar, "rcU", "libcore.a", "old/member.o")
            run(ar, "ruU", "libcore.a", "new/member.o")
            run(compiler, "-shared", "entry.o",
                "-Wl,--whole-archive,libcore.a,--no-whole-archive", "-o", "core.so")
            symbols = subprocess.check_output([nm, "-D", str(root / "core.so")], text=True)
            self.assertIn(" T old_member", symbols)
            self.assertNotIn(" T new_member", symbols)
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("entry.c",))
            self.assertEqual(graph["unresolved_local_inputs"], ["libcore.a"])
            with self.assertRaisesRegex(ValueError, "new.c"):
                target_commands("\n".join(log), root, root, root / "core.so", ("new.c",))
            run(ar, "r", "libcore.a", "new/member.o")
            run(compiler, "-shared", "entry.o",
                "-Wl,--whole-archive,libcore.a,--no-whole-archive", "-o", "core.so")
            symbols = subprocess.check_output([nm, "-D", str(root / "core.so")], text=True)
            self.assertIn(" T new_member", symbols)
            self.assertNotIn(" T old_member", symbols)
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("new.c",))
            self.assertEqual(graph["linked_source_files"], ["src/entry.c", "src/new.c"])

    def test_opaque_nested_archive_is_not_linked_code(self):
        compiler, ar, nm, lld = (shutil.which(tool) for tool in ("clang", "llvm-ar", "nm", "ld.lld"))
        if not compiler or not ar or not nm or not lld:
            self.skipTest("clang, llvm-ar, nm or LLD unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            log = []

            def run(tool, *args):
                command = [tool, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))

            for name in ("entry", "nested", "other"):
                (root / "src" / (name + ".c")).write_text("int " + name + "(void) { return 1; }")
                run(compiler, "-fPIC", "-c", "src/" + name + ".c", "-o", name + ".o")
            run(ar, "rcs", "inner.a", "nested.o")
            run(ar, "rcs", "outer.a", "other.o", "inner.a")
            run(compiler, "-fuse-ld=lld", "-shared", "entry.o", "outer.a", "-o", "core.so")
            symbols = subprocess.check_output([nm, "-D", str(root / "core.so")], text=True)
            self.assertIn(" T entry", symbols)
            self.assertNotIn(" T nested", symbols)
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("entry.c",))
            self.assertEqual(graph["unresolved_local_inputs"], ["outer.a"])
            with self.assertRaisesRegex(ValueError, "nested.c"):
                target_commands("\n".join(log), root, root, root / "core.so", ("nested.c",))

    def test_positional_operands_and_ambiguous_mutations(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            old, new = root / "old/member.o", root / "new/member.o"
            first, second = object(), object()
            objects = {old: first, new: second}
            inner, outer, unrelated = (root / name for name in ("inner.a", "outer.a", "unrelated.a"))
            archives = {inner: {old: first}, outer: {old: first}, unrelated: {old: first}}
            update_archive(archives, objects, ["ra", "inner.a", "outer.a", "new/member.o"], root)
            self.assertEqual(archives[inner], {old: first})
            self.assertEqual(archives[outer], {new: second})
            update_archive(archives, objects, ["qL", "outer.a", "inner.a"], root)
            self.assertNotIn(outer, archives)
            self.assertIn(inner, archives)
            update_archive(archives, objects, ["-M"], root)
            self.assertEqual(archives, {})
            update_archive(archives, objects, ["--format=gnu", "rcs", "outer.a", "old/member.o"], root)
            self.assertEqual(archives[outer], {old: first})
            update_archive(archives, objects, ["--thin", "rcs", "inner.a", "new/member.o"], root)
            self.assertEqual(archives[inner], {new: second})
            update_archive(archives, objects, ["--unknown", "rcs", "outer.a"], root)
            self.assertEqual(archives, {})


if __name__ == "__main__":
    unittest.main()
