import shlex
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from core_link_evidence import depfile_prerequisites, source_dependencies, target_commands


class CoreLinkEvidenceTests(unittest.TestCase):
    def test_ninja_target_order_and_response_file_expansion(self):
        from verify_libretro_native_profile import ninja_target_commands
        ninja = shutil.which("ninja")
        clang = shutil.which("clang")
        ar = shutil.which("llvm-ar")
        if not all((ninja, clang, ar)):
            self.skipTest("Ninja and Clang/llvm-ar required")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "main.c").write_text("extern int dep(void); int mainfunc(void) { return dep(); }")
            (root / "dep.c").write_text("int dep(void) { return 7; }")
            # Deliberately declare the consumer before the archive. Ninja
            # compdb returns this declaration order, not execution order.
            (root / "build.ninja").write_text(
                "rule cc\n  command = " + shlex.quote(clang) + " -fPIC -c $in -o $out\n"
                "rule ar\n  command = " + shlex.quote(ar) + " qc $out $in\n"
                "rule link\n  command = " + shlex.quote(clang) + " -shared @$out.rsp -o $out\n"
                "  rspfile = $out.rsp\n  rspfile_content = $in\n"
                "rule generate\n  command = touch $out\n"
                "build liblibretrodroid.so: link main.o dep.a || generated\n"
                "build generated: generate\n"
                "build dep.a: ar dep.o\n"
                "build dep.o: cc dep.c\n"
                "build main.o: cc main.c\n")
            subprocess.run([ninja, "liblibretrodroid.so"], cwd=root, check=True, capture_output=True)
            self.assertFalse((root / "liblibretrodroid.so.rsp").exists())
            commands = ninja_target_commands(Path(ninja), root, root)
            self.assertNotIn("@liblibretrodroid.so.rsp", commands)
            self.assertIn("touch generated", commands)
            _, evidence = target_commands(commands, root, root, root / "liblibretrodroid.so")
            self.assertEqual(evidence["unresolved_local_inputs"], [])
            self.assertEqual(evidence["linked_source_files"], ["dep.c", "main.c"])
            self.assertEqual(evidence["linked_archives"], 1)

    def test_clang_pch_dependency_prefix_and_generation(self):
        compiler = shutil.which("clang++")
        if compiler is None:
            self.skipTest("clang++ unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/inner.h").write_text("#define VALUE 7\n")
            # Local and standard-library dependencies can be serialized in
            # a different order than they were originally discovered.
            (root / "pch.h").write_text('#include <vector>\n#include <string>\n#include "src/inner.h"\n')
            (root / "pch.cxx").write_text("// CMake-style generated PCH source\n")
            (root / "src/live.cpp").write_text("int live() { return VALUE; }\n")
            (root / "src/foreign.cpp").write_text('#include "live.cpp"\n')
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            producer = ("-fPIC", "-Xclang", "-emit-pch", "-Xclang", "-include",
                        "-Xclang", "pch.h", "-x", "c++-header", "-MD", "-MF",
                        "pch.pch.d", "-o", "pch.pch", "-c", "pch.cxx")
            use = ("-fPIC", "-Xclang", "-include-pch", "-Xclang", "pch.pch",
                   "-Xclang", "-include", "-Xclang", "pch.h", "-MD", "-MF", "live.d")
            run(*producer)
            run(*use, "-c", "src/live.cpp", "-o", "live.o")
            run("-shared", "live.o", "-o", "core.so")
            original = log[:]
            _, evidence = target_commands("\n".join(log), root, root, root / "core.so", ("inner.h", "live.cpp"))
            self.assertIn("src/inner.h", evidence["linked_source_files"])
            self.assertEqual(evidence["linked_compile_commands"], 1)
            # Merely naming the expected TU inside a foreign depfile is not
            # enough, even when the prefix is a valid PCH dependency rule.
            run(*use, "-c", "src/foreign.cpp", "-o", "foreign.o")
            with self.assertRaisesRegex(ValueError, "primary source"):
                target_commands("\n".join(original), root, root, root / "core.so")
            log[:] = original[:1]
            run(*use, "-c", "src/live.cpp", "-o", "live.o")
            run(*producer)
            run("-shared", "live.o", "-o", "core.so")
            with self.assertRaisesRegex(ValueError, "precompiled header producer"):
                target_commands("\n".join(log), root, root, root / "core.so")

    def test_pch_prefix_requires_verified_submultiset_and_primary(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            args = ["-c", "src/live.cpp", "-MD", "-MF", "live.d", "-o", "live.o"]
            prefix = tuple(root / name for name in ("pch.cxx", "std.h", "inner.h"))
            depfile = root / "live.d"
            depfile.write_text("live.o: pch.cxx inner.h std.h src/live.cpp other.h\n")
            self.assertEqual(source_dependencies(args, root, pch_prefix=prefix),
                             set(prefix) | {root / "src/live.cpp", root / "other.h"})
            # NDK Clang omits PCH inputs that did not affect the PCH.
            depfile.write_text("live.o: pch.cxx inner.h src/live.cpp std.h\n")
            self.assertEqual(source_dependencies(args, root, pch_prefix=prefix),
                             {root / "pch.cxx", root / "inner.h", root / "src/live.cpp", root / "std.h"})
            for invalid in ("pch.cxx inner.h inner.h src/live.cpp std.h",
                            "pch.cxx inner.h unrelated.h src/live.cpp std.h",
                            "pch.cxx inner.h std.h src/foreign.cpp src/live.cpp",
                            "inner.h pch.cxx src/live.cpp std.h",
                            "src/live.cpp pch.cxx inner.h std.h",
                            "pch.cxx inner.h std.h other.h"):
                with self.subTest(invalid=invalid):
                    depfile.write_text("live.o: " + invalid + "\n")
                    with self.assertRaisesRegex(ValueError, "primary source"):
                        source_dependencies(args, root, pch_prefix=prefix)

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
            self.assertEqual(source_dependencies(["-MMD", "-c", "src/a.c", "-MFa.d", "-MQ", "target with space.o"], root),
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
            log = ("clang -MMD -c src/a.c -MF a.d -o a.o\n"
                   "clang -MMD -c src/b.c -MF b.d -o b.o\n"
                   "clang -MMD -c src/unrelated.c -MF unrelated.d -o unrelated.o\n"
                   "clang -shared a.o b.o -o libretro.so\n")
            with patch("core_link_evidence.source_dependencies", wraps=source_dependencies) as reads:
                _, result = target_commands(log, root, root, root / "libretro.so",
                                            ("a.c", "b.c", "shared.h"))
                self.assertEqual(reads.call_count, 2)
            self.assertEqual(result["linked_source_files"], ["src/a.c", "src/b.c", "src/shared.h"])
            self.assertEqual(result["patched_source_evidence"], {"a.c": True, "b.c": True, "shared.h": True})
            with self.assertRaisesRegex(ValueError, "Missing linked patched-source evidence"):
                target_commands(log, root, root, root / "libretro.so", ("unused.h",))


    def test_stale_depfile_is_not_current_compiler_evidence(self):
        compiler = shutil.which("clang")
        if compiler is None:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/old.h").write_text("#define VALUE 7\n")
            source = root / "src/core.c"
            source.write_text('#include "old.h"\nint pixel = VALUE;\n')
            def compile_with(*flags):
                args = ["-fPIC", *flags, "-c", "src/core.c", "-o", "core.o"]
                subprocess.run([compiler, *args], cwd=root, check=True, capture_output=True)
                return args
            first = compile_with("-MMD")
            self.assertIn(root / "src/old.h", source_dependencies(first, root))
            # A stale alternative spelling must not shadow the actual depfile.
            (root / "core.o.d").write_text("core.o: src/phantom.h\n")
            self.assertNotIn(root / "src/phantom.h", source_dependencies(first, root))
            source.write_text("int pixel = 3;\n")
            for flags in ((), ("-MF", "core.d"), ("-MFcore.d",)):
                with self.subTest(flags=flags):
                    args = compile_with(*flags)
                    self.assertEqual(source_dependencies(args, root), {source})
                    log = shlex.join([compiler, *args]) + "\n"
                    link = [compiler, "-shared", "core.o", "-o", "core.so"]
                    subprocess.run(link, cwd=root, check=True, capture_output=True)
                    log += shlex.join(link)
                    with self.assertRaisesRegex(ValueError, "old.h"):
                        target_commands(log, root, root, root / "core.so", ("old.h",))
            for flags in (("-MMD", "-MF", "current.d"), ("-MD", "-MFcurrent.d"),
                          ("-Wp,-MMD,current.d",), ("-Wp,-MD,current.d",), ("-MMD",)):
                with self.subTest(flags=flags):
                    source.write_text('#include "old.h"\nint pixel = VALUE;\n')
                    args = compile_with(*flags)
                    self.assertIn(root / "src/old.h", source_dependencies(args, root))
                    source.write_text("int pixel = 3;\n")
                    args = compile_with(*flags)
                    self.assertNotIn(root / "src/old.h", source_dependencies(args, root))

    def test_shared_depfile_cannot_credit_another_compilation(self):
        compiler = shutil.which("clang")
        if compiler is None:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/conditional.h").write_text("#define VALUE 5\n")
            (root / "src/core.c").write_text(
                '#ifdef USE_HEADER\n#include "conditional.h"\n#else\n#define VALUE 1\n#endif\nint pixel = VALUE;\n')
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            run("-fPIC", "-MMD", "-MF", "shared.d", "-c", "src/core.c", "-o", "core.o")
            original = log[:]
            for after_link in (False, True):
                with self.subTest(after_link=after_link):
                    log[:] = original
                    if after_link:
                        run("-shared", "core.o", "-o", "core.so")
                    run("-fPIC", "-DUSE_HEADER", "-MMD", "-MF", "./shared.d",
                        "-c", "src/core.c", "-o", "other.o")
                    if not after_link:
                        run("-shared", "core.o", "-o", "core.so")
                    self.assertIn("conditional.h", (root / "shared.d").read_text())
                    with self.assertRaisesRegex(ValueError, "dependency file was overwritten"):
                        target_commands("\n".join(log), root, root, root / "core.so", ("conditional.h",))
            # Distinct output/depfile pairs retain the actual selected source.
            log.clear()
            run("-fPIC", "-MMD", "-MF", "shared.d", "-c", "src/core.c", "-o", "core.o")
            run("-fPIC", "-DUSE_HEADER", "-MMD", "-MF", "other.d",
                "-c", "src/core.c", "-o", "other.o")
            run("-shared", "core.o", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("core.c",))
            self.assertNotIn("src/conditional.h", graph["linked_source_files"])

    def test_unsupported_recompile_cannot_reuse_old_object_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            log = ("clang -c src/old.c -o replaced.o\n"
                   "clang -c src/live.c -o live.o\n"
                   "clang -c -x c src/replacement.unknown -o replaced.o\n"
                   "clang -shared replaced.o live.o -o core.so\n")
            _, graph = target_commands(log, root, root, root / "core.so", ("live.c",))
            self.assertEqual(graph["linked_source_files"], ["src/live.c"])
            self.assertEqual(graph["unresolved_local_inputs"], ["replaced.o"])
            with self.assertRaisesRegex(ValueError, "old.c"):
                target_commands(log, root, root, root / "core.so", ("old.c",))

    def test_output_lifecycle_rejects_replaced_compiler_objects_and_elfs(self):
        compiler = shutil.which("clang")
        if compiler is None:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            for name in ("old", "new", "live"):
                (root / "src" / (name + ".c")).write_text(
                    f"int {name}(void) {{ return 1; }}\n")
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))

            run("-fPIC", "-c", "src/old.c", "-o", "old.o")
            run("-fPIC", "-c", "src/new.c", "-o", "new.o")
            run("-fPIC", "-c", "src/live.c", "-o", "live.o")
            initial = log[:]
            run("-shared", "old.o", "live.o", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("old.c", "live.c"))
            self.assertIn("src/old.c", graph["linked_source_files"])

            # A relocatable link overwrites old.o, without compiling old.c.
            log[:] = initial
            run("-r", "new.o", "-o", "old.o")
            run("-shared", "old.o", "live.o", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("live.c",))
            self.assertEqual(graph["unresolved_local_inputs"], ["old.o"])
            self.assertNotIn("src/old.c", graph["linked_source_files"])
            with self.assertRaisesRegex(ValueError, "old.c"):
                target_commands("\n".join(log), root, root, root / "core.so", ("old.c",))

            # A same-name fallback exists, but an explicitly written final
            # ELF path must not inherit stale provenance after replacement.
            (root / "obj").mkdir()
            run("-shared", "live.o", "-o", "obj/core.so")
            run("-r", "new.o", "-o", "core.so")
            with self.assertRaisesRegex(ValueError, "Expected one link invocation"):
                target_commands("\n".join(log), root, root, root / "core.so")
            run("-shared", "live.o", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("live.c",))
            self.assertEqual(graph["linked_source_files"], ["src/live.c"])
            run("-###", "-shared", "old.o", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so")
            self.assertEqual(graph["linked_source_files"], ["src/live.c"])

    def test_explicit_deletions_invalidate_object_link_and_dependency_evidence(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            log = ("clang -c src/old.c -o old.o\n"
                   "clang -MMD -MF custom.dep -c src/live.c -o live.o\n")
            link = "clang -shared old.o live.o -o core.so\n"
            (root / "custom.dep").write_text("live.o: src/live.c src/header.h\n")
            for removal in ("rm -f old.o\n",
                            "cmake -E rm -f old.o\n",
                            ": && cmake -E rm -f old.o && "):
                with self.subTest(removal=removal):
                    _, graph = target_commands(log + removal + link, root, root, root / "core.so",
                                                ("live.c", "header.h"))
                    self.assertEqual(graph["unresolved_local_inputs"], ["old.o"])
                    self.assertNotIn("src/old.c", graph["linked_source_files"])
            # The path now contains a different producer's bytes (e.g. a
            # copy not covered by the command-log grammar).
            for replacement in ("rm -f custom.dep\n",
                                "clang -E src/other.c -o custom.dep\n",
                                "clang -MMD -MF custom.dep -c src/other.c -o other.o\n"):
                with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, "dependency file was overwritten"):
                    target_commands(log + link + replacement, root, root, root / "core.so", ("header.h",))
            with self.assertRaisesRegex(ValueError, "Expected one link invocation"):
                target_commands(log + link + "rm -f core.so\n", root, root, root / "core.so")

            # Real driver flags, not forwarded arguments, determine the
            # command kind. An unsupported assembler output is also a write.
            for replacement in ("clang -Xlinker -shared old.o -o core.so\n",
                                "clang -E -shared src/old.c -o core.so\n"):
                with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, "Expected one link invocation"):
                    target_commands(log + link + replacement, root, root, root / "core.so")
            assembler = "nasm -f elf64 -o old.o src/replacement.S\n"
            _, graph = target_commands(log + assembler + link, root, root, root / "core.so")
            self.assertEqual(graph["unresolved_local_inputs"], ["old.o"])

    def test_real_joined_implicit_and_dependency_only_outputs(self):
        compiler = shutil.which("clang")
        if compiler is None:
            self.skipTest("clang unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/other").mkdir()
            (root / "src/core.c").write_text("int original(void) { return 1; }\n")
            (root / "src/other/core.c").write_text("int replacement(void) { return 2; }\n")
            (root / "src/live.c").write_text("int live(void) { return 3; }\n")
            (root / "src/header.h").write_text("#define VALUE 5\n")
            (root / "src/probe.c").write_text('#include "header.h"\nint probe = VALUE;\n')
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))

            for output in (("-o", "core.o"), ("-ocore.o",), ()):
                with self.subTest(output=output):
                    log.clear()
                    run("-fPIC", "-c", "src/core.c", "-o", "core.o")
                    run("-fPIC", "-c", "src/other/core.c", *output)
                    run("-fPIC", "-c", "src/live.c")
                    run("-shared", "core.o", "live.o", "-ocore.so")
                    _, graph = target_commands("\n".join(log), root, root, root / "core.so",
                                                ("other/core.c", "live.c"))
                    self.assertEqual(graph["linked_source_files"], ["src/live.c", "src/other/core.c"])
                    with self.assertRaisesRegex(ValueError, "core.c"):
                        target_commands("\n".join(log), root, root, root / "core.so", ("core.c",))

            for flags in (("-M", "-MF", "custom.dep"), ("-MM", "-MFcustom.dep")):
                with self.subTest(flags=flags):
                    log.clear()
                    run("-fPIC", "-MMD", "-MF", "custom.dep", "-c", "src/live.c", "-o", "live.o")
                    run("-shared", "live.o", "-o", "core.so")
                    run(*flags, "src/probe.c")
                    self.assertIn("header.h", (root / "custom.dep").read_text())
                    with self.assertRaisesRegex(ValueError, "dependency file was overwritten"):
                        target_commands("\n".join(log), root, root, root / "core.so", ("header.h",))

            # The equals sign is part of the output name for Clang's
            # joined short option, not a long-option separator.
            log.clear()
            run("-fPIC", "-MMD", "-c", "src/live.c", "-o=live.o")
            run("-shared", "=live.o", "-o", "core.so")
            self.assertTrue((root / "=live.d").is_file())
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("live.c",))
            self.assertEqual(graph["linked_source_files"], ["src/live.c"])

            # Driver options whose names begin with -o are not joined -o.
            from core_link_evidence import output_file
            self.assertEqual(output_file(["-c", "src/live.c", "-o", "live.o",
                                         "-object-file-name=debug.o", "-objcmt-migrate-all"], root),
                             root / "live.o")

    def test_dependency_only_and_syntax_actions_preserve_unwritten_outputs(self):
        compiler = shutil.which("clang")
        if compiler is None:
            self.skipTest("clang unavailable")
        from core_link_evidence import dependency_file, output_file
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/live.c").write_text("int live(void) { return 1; }\n")
            (root / "src/header.h").write_text("#define VALUE 5\n")
            (root / "src/probe.c").write_text('#include "header.h"\nint probe = VALUE;\n')
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))

            run("-fPIC", "-c", "src/live.c", "-o", "live.o")
            original = (root / "live.o").read_bytes()
            for flags in (("-M", "-MF", "probe.dep", "-o", "live.o"),
                          ("-MM", "-MF", "-", "-o", "live.o"),
                          ("-fsyntax-only", "-o", "live.o")):
                with self.subTest(flags=flags):
                    run(*flags, "src/probe.c")
                    self.assertEqual((root / "live.o").read_bytes(), original)
                    self.assertIsNone(output_file([*flags, "src/probe.c"], root))
            run("-shared", "live.o", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("live.c",))
            self.assertEqual(graph["linked_source_files"], ["src/live.c"])

            for flags in (("-MMD", "-E"), ("-MMD", "-fsyntax-only"),
                          ("-MMD", "-S"), ("-MMD", "-S", "-emit-llvm")):
                with self.subTest(flags=flags):
                    log.clear()
                    run("-fPIC", "-MMD", "-MF", "probe.d", "-c", "src/live.c", "-o", "live.o")
                    run("-shared", "live.o", "-o", "core.so")
                    run(*flags, "src/probe.c")
                    self.assertEqual(dependency_file([*flags, "src/probe.c"], root), root / "probe.d")
                    self.assertIn("header.h", (root / "probe.d").read_text())
                    with self.assertRaisesRegex(ValueError, "dependency file was overwritten"):
                        target_commands("\n".join(log), root, root, root / "core.so", ("header.h",))

            (root / "-").write_bytes(b"literal")
            run("-MMD", "-E", "-o", "-", "src/probe.c")
            self.assertEqual((root / "-").read_bytes(), b"literal")
            self.assertIsNone(output_file(["-MMD", "-E", "-o", "-", "src/probe.c"], root))
            self.assertEqual(dependency_file(["-MMD", "-E", "-o", "-", "src/probe.c"], root), root / "-.d")
            self.assertTrue((root / "-.d").is_file())
            self.assertIsNone(dependency_file(["-MMD", "-MF", "-", "-c", "src/probe.c"], root))

    def test_symbol_only_linker_input_is_not_compiled_code(self):
        compiler, nm = shutil.which("clang"), shutil.which("nm")
        if compiler is None or nm is None:
            self.skipTest("clang or nm unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "src/live.c").write_text("int live(void) { return 1; }\n")
            (root / "src/phantom.c").write_text("int phantom(void) { return 2; }\n")
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            run("-fPIC", "-c", "src/live.c", "-o", "live.o")
            run("-fPIC", "-c", "src/phantom.c", "-o", "phantom.o")
            for flags in (("-Wl,--just-symbols,phantom.o",),
                          ("-Wl,-R,phantom.o",),
                          ("-Xlinker", "--just-symbols", "-Xlinker", "phantom.o")):
                with self.subTest(flags=flags):
                    run("-shared", "live.o", *flags, "-o", "core.so")
                    symbols = subprocess.check_output([nm, "-D", str(root / "core.so")], text=True)
                    self.assertIn(" T live", symbols)
                    self.assertNotIn(" T phantom", symbols)
                    _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("live.c",))
                    self.assertNotIn("src/phantom.c", graph["linked_source_files"])
                    with self.assertRaisesRegex(ValueError, "phantom.c"):
                        target_commands("\n".join(log), root, root, root / "core.so", ("phantom.c",))
                    log.pop()

    def test_real_compiler_include_is_required_in_selected_link(self):
        compiler = shutil.which("clang++")
        if compiler is None:
            self.skipTest("clang++ unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            base = "mednafen/pce_fast/"
            inner = base + "vpc_mix_inner.inc"
            vdc = base + "vdc.cpp"
            other = base + "unrelated.cpp"
            (root / "src" / base).mkdir(parents=True)
            (root / "src" / inner).write_text("return 7;\n")
            (root / "src" / vdc).write_text(
                '#define MIX() 0\nint pixel() {\n#include "vpc_mix_inner.inc"\n}\n')
            (root / "src" / other).write_text("int other_pixel() { return 3; }\n")
            log = []
            def run(*args):
                command = [compiler, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            run("-fPIC", "-MMD", "-MF", "vdc.d", "-c", "src/" + vdc, "-o", "vdc.o")
            run("-fPIC", "-MMD", "-MF", "other.d", "-c", "src/" + other, "-o", "other.o")
            run("-shared", "vdc.o", "-o", "core.so")
            _, evidence = target_commands("\n".join(log), root, root, root / "core.so", (vdc, inner))
            self.assertEqual(evidence["patched_source_evidence"], {vdc: True, inner: True})
            self.assertIn("src/" + inner, evidence["linked_source_files"])
            self.assertNotIn("src/" + other, evidence["linked_source_files"])
            # The patched include still exists on disk and was compiled,
            # but a different link must not inherit that source evidence.
            log.pop()
            run("-shared", "other.o", "-o", "core.so")
            with self.assertRaisesRegex(ValueError, "vpc_mix_inner.inc"):
                target_commands("\n".join(log), root, root, root / "core.so", (inner,))


    def test_real_linker_library_selection_and_state(self):
        compiler, ar, readelf = (shutil.which(tool) for tool in ("clang++", "llvm-ar", "readelf"))
        if not compiler or not ar or not readelf:
            self.skipTest("clang++, llvm-ar or readelf unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            (root / "lib").mkdir()
            (root / "second").mkdir()
            for name, body in {
                "main": 'extern "C" int choice(); int main_pixel() { return choice(); }',
                "archive": 'extern "C" int choice() { return 7; }',
                "shared": 'extern "C" int choice() { return 9; }',
                "other": 'extern "C" int other() { return 3; }',
            }.items():
                (root / "src" / (name + ".cpp")).write_text(body)
            log = []
            def run(tool, *args):
                command = [tool, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            for name in ("main", "archive", "shared", "other"):
                run(compiler, "-fPIC", "-c", "src/" + name + ".cpp", "-o", name + ".o")
            run(ar, "rcs", "lib/libchoice.a", "archive.o")
            run(ar, "rcs", "lib/libother.a", "other.o")
            run(ar, "rcs", "second/libchoice.a", "archive.o")
            run(compiler, "-shared", "shared.o", "-o", "lib/libchoice.so")
            cases = [
                (["-Llib", "-lchoice"], False),
                (["-Wl,-L,lib,-l,choice"], False),
                (["-Wl,--library-path=lib,--library=choice"], False),
                (["-Llib", "-l:libchoice.so"], False),
                (["-Xlinker", "-L", "-Xlinker", "lib", "-Xlinker", "-lchoice"], False),
                (["-Llib", "-Wl,-Bstatic,-lchoice,-Bdynamic"], True),
                (["-Llib", "-Wl,--push-state,-Bstatic,-lchoice,--pop-state"], True),
                (["-Llib", "-Wl,--push-state,-Bstatic,--pop-state,-lchoice"], False),
                (["-Llib", "-l:libchoice.a"], True),
                (["-Llib", "-Wl,-l,:libchoice.a"], True),
                (["-Lsecond", "-Llib", "-lchoice"], True),
                (["-Llib", "-Lsecond", "-lchoice"], False),
                (["-Llib", "-lchoice", "-Wl,--exclude-libs,lib/libother.a"], False),
            ]
            linkers = [[]]
            if shutil.which("ld.lld"):
                linkers.append(["-fuse-ld=lld"])
            for linker in linkers:
                for flags, selected in cases:
                    with self.subTest(linker=linker, flags=flags):
                        run(compiler, *linker, "-shared", "main.o", *flags, "-o", "core.so")
                        dynamic = subprocess.check_output([readelf, "-d", str(root / "core.so")], text=True)
                        self.assertEqual("[libchoice.so]" not in dynamic, selected)
                        _, graph = target_commands("\n".join(log), root, root, root / "core.so")
                        self.assertEqual("src/archive.cpp" in graph["linked_source_files"], selected)
                        self.assertNotIn("src/other.cpp", graph["linked_source_files"])
                        self.assertNotIn("src/shared.cpp", graph["linked_source_files"])
                        self.assertEqual(graph["unresolved_local_inputs"], [])
                        if not selected:
                            with self.assertRaisesRegex(ValueError, "archive.cpp"):
                                target_commands("\n".join(log), root, root, root / "core.so", ("archive.cpp",))
                        log.pop()


    def test_real_archive_replacement_reset_and_link_snapshot(self):
        compiler, ar, nm = (shutil.which(tool) for tool in ("clang++", "llvm-ar", "nm"))
        if not compiler or not ar or not nm:
            self.skipTest("clang++, llvm-ar or nm unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for name in ("src", "old", "new"):
                (root / name).mkdir()
            log = []
            def run(tool, *args):
                command = [tool, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            for name, output in (("obsolete", "old/member.o"), ("live", "new/member.o"),
                                 ("extra", "extra.o"), ("main_pixel", "main.o")):
                (root / "src" / (name + ".cpp")).write_text(
                    'extern "C" int ' + name + '() { return 1; }')
                run(compiler, "-fPIC", "-c", "src/" + name + ".cpp", "-o", output)
            compiled = log[:]
            for mode in ("reset", "reset-standalone", "reset-cmake", "replace", "delete"):
                with self.subTest(mode=mode):
                    archive = root / "libcore.a"
                    archive.unlink(missing_ok=True)
                    log[:] = compiled
                    run(ar, "qc", "libcore.a", "old/member.o", "extra.o")
                    if mode.startswith("reset"):
                        if mode == "reset":
                            archive.unlink()
                        elif mode == "reset-standalone":
                            run(shutil.which("rm") or "rm", "-f", "libcore.a")
                        else:
                            cmake = shutil.which("cmake")
                            if not cmake:
                                continue
                            run(cmake, "-E", "rm", "-f", "libcore.a")
                        run(ar, "qc", "libcore.a", "new/member.o")
                        if mode == "reset":
                            log[-1] = ": && rm -f libcore.a && " + log[-1] + " && :"
                    elif mode == "replace":
                        run(ar, "r", "libcore.a", "new/member.o")
                        run(ar, "d", "libcore.a", "extra.o")
                    else:
                        run(ar, "d", "libcore.a", "member.o", "extra.o")
                        run(ar, "q", "libcore.a", "new/member.o")
                    run(compiler, "-shared", "main.o", "-Wl,--whole-archive,libcore.a,--no-whole-archive",
                        "-o", "core.so")
                    symbols = subprocess.check_output([nm, "-D", str(root / "core.so")], text=True)
                    self.assertIn(" T live", symbols)
                    self.assertNotIn(" T obsolete", symbols)
                    self.assertNotIn(" T extra", symbols)
                    # Later archive changes must not rewrite the prior link's graph.
                    run(ar, "q", "libcore.a", "extra.o")
                    run(ar, "t", "libcore.a")
                    _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("live.cpp",))
                    self.assertEqual(graph["linked_source_files"], ["src/live.cpp", "src/main_pixel.cpp"])
                    for missing in ("obsolete.cpp", "extra.cpp"):
                        with self.assertRaisesRegex(ValueError, "Missing linked patched-source"):
                            target_commands("\n".join(log), root, root, root / "core.so", (missing,))
            # An ar listing alone is not proof of compiled archive members.
            (root / "libcore.a").unlink()
            subprocess.run([ar, "qc", "libcore.a", "new/member.o"], cwd=root, check=True)
            log[:] = compiled
            run(ar, "t", "libcore.a")
            run(compiler, "-shared", "main.o", "libcore.a", "-o", "core.so")
            _, graph = target_commands("\n".join(log), root, root, root / "core.so")
            self.assertEqual(graph["unresolved_local_inputs"], ["libcore.a"])
            run(compiler, "-fPIC", "-c", "src/main_pixel.cpp", "-o", "main.o")
            with self.assertRaisesRegex(ValueError, "recompiled after selected link"):
                target_commands("\n".join(log), root, root, root / "core.so")


    def test_archive_cannot_credit_recompiled_member(self):
        compiler, ar, nm = (shutil.which(tool) for tool in ("clang++", "llvm-ar", "nm"))
        if not compiler or not ar or not nm:
            self.skipTest("clang++, llvm-ar or nm unavailable")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "src").mkdir()
            log = []
            def run(tool, *args):
                command = [tool, *args]
                subprocess.run(command, cwd=root, check=True, capture_output=True)
                log.append(shlex.join(command))
            for name in ("old_member", "new_member", "entry"):
                (root / "src" / (name + ".cpp")).write_text(
                    'extern "C" int ' + name + '() { return 1; }')
            run(compiler, "-fPIC", "-c", "src/entry.cpp", "-o", "entry.o")
            run(compiler, "-fPIC", "-c", "src/old_member.cpp", "-o", "member.o")
            run(ar, "rcs", "libcore.a", "member.o")
            run(compiler, "-fPIC", "-c", "src/new_member.cpp", "-o", "member.o")
            def link():
                run(compiler, "-shared", "entry.o", "-Wl,--whole-archive,libcore.a,--no-whole-archive",
                    "-o", "core.so")
                return subprocess.check_output([nm, "-D", str(root / "core.so")], text=True)
            symbols = link()
            self.assertIn(" T old_member", symbols)
            self.assertNotIn(" T new_member", symbols)
            with self.assertRaisesRegex(ValueError, "Archive member changed after archiving"):
                target_commands("\n".join(log), root, root, root / "core.so", ("new_member.cpp",))
            run(ar, "q", "libcore.a", "member.o")
            link()
            with self.assertRaisesRegex(ValueError, "Archive member changed after archiving"):
                target_commands("\n".join(log), root, root, root / "core.so")
            # Recreating the archive with the new object restores exact proof.
            (root / "libcore.a").unlink()
            run(ar, "qc", "libcore.a", "member.o")
            log[-1] = ": && rm -f libcore.a && " + log[-1] + " && :"
            symbols = link()
            self.assertIn(" T new_member", symbols)
            self.assertNotIn(" T old_member", symbols)
            _, graph = target_commands("\n".join(log), root, root, root / "core.so", ("new_member.cpp",))
            self.assertEqual(graph["linked_source_files"], ["src/entry.cpp", "src/new_member.cpp"])


if __name__ == "__main__":
    unittest.main()
