"""Candidate artifact verification tests without an Android toolchain."""
import copy
import hashlib
import json
from pathlib import Path
import tempfile
import struct
import subprocess
import shutil
import unittest
from unittest.mock import patch

from build_melonds_gles_candidate import candidate_recipe, checkout, digest, read_candidate_manifest, require_empty_output, verify_candidate


from build_melonds_gles_candidate import retain_candidate, verify_linkage, candidate_nm, verify_compile_evidence
from core_build_policy import REQUIRED_EXPORTS


class CandidateTests(unittest.TestCase):
    def test_digest_streams_candidate_and_recipe_files(self):
        with tempfile.TemporaryDirectory() as work:
            artifact = Path(work) / "artifact"
            for size in (0, 1, 63, 64, 65, 262143, 262144, 262145, 4194305):
                with self.subTest(size=size):
                    payload = (bytes(range(256)) * ((size + 255) // 256))[:size]
                    artifact.write_bytes(payload)
                    expected = hashlib.sha256(payload).hexdigest()
                    with patch.object(Path, "read_bytes", side_effect=AssertionError("whole-file read")):
                        self.assertEqual(digest(artifact), expected)

    def test_linkage_rechecked_with_real_elf(self):
        cc, nm, readelf = (shutil.which(tool) for tool in ("cc", "nm", "readelf"))
        self.assertTrue(cc and nm and readelf, "Host ELF tools are required")
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source, library = root / "core.c", root / "core.so"

            def compile_core(symbols, *flags):
                source.write_text("".join(f"void {name}(void) {{}}\n" for name in sorted(symbols)))
                subprocess.run([cc, "-shared", "-fPIC", "-nostdlib", str(source),
                                "-o", str(library), *flags], check=True)

            compile_core(REQUIRED_EXPORTS)
            verify_linkage(library, nm, readelf)
            verify_linkage(library, nm)
            for name in sorted(REQUIRED_EXPORTS):
                with self.subTest(missing=name):
                    compile_core(REQUIRED_EXPORTS - {name})
                    with self.assertRaisesRegex(ValueError, name):
                        verify_linkage(library, nm, readelf)
            # A matching data symbol cannot satisfy a callable libretro entry point.
            for name in sorted(REQUIRED_EXPORTS):
                with self.subTest(data_export=name):
                    source.write_text("".join(f"void {symbol}(void) {{}}\n"
                                              for symbol in sorted(REQUIRED_EXPORTS - {name}))
                                      + f"int {name} = 1;\n")
                    subprocess.run([cc, "-shared", "-fPIC", "-nostdlib", str(source),
                                    "-o", str(library)], check=True)
                    with self.assertRaisesRegex(ValueError, name):
                        verify_linkage(library, nm, readelf)
            # A versioned symbol with no default version is not found by
            # ordinary dlsym. Default version and weak function are valid.
            name = sorted(REQUIRED_EXPORTS)[0]
            # A global label in .text is reported as T by nm, but lacks
            # STT_FUNC. It must not be admitted by either verification path.
            source.write_text("".join(f"void {symbol}(void) {{}}\n"
                                      for symbol in sorted(REQUIRED_EXPORTS - {name}))
                              + f'__asm__(".pushsection .text\\n.globl {name}\\n{name}:\\n.byte 0\\n.popsection");\n')
            subprocess.run([cc, "-shared", "-fPIC", "-nostdlib", str(source),
                            "-o", str(library)], check=True)
            for reader in (readelf, None):
                with self.assertRaisesRegex(ValueError, name):
                    verify_linkage(library, nm, reader)
            version_script = root / "versions.map"
            version_script.write_text("VERSION_1 {};\n")
            for marker, valid in (("@", False), ("@@", True)):
                source.write_text("".join(f"void {symbol}(void) {{}}\n"
                                          for symbol in sorted(REQUIRED_EXPORTS - {name}))
                                  + 'void candidate_entry(void) {}\n'
                                  + f'__asm__(".symver candidate_entry,{name}{marker}VERSION_1");\n')
                subprocess.run([cc, "-shared", "-fPIC", "-nostdlib", str(source),
                                "-Wl,--version-script=" + str(version_script),
                                "-o", str(library)], check=True)
                if valid:
                    verify_linkage(library, nm, readelf)
                else:
                    with self.assertRaisesRegex(ValueError, name):
                        verify_linkage(library, nm, readelf)
            source.write_text("".join(f"__attribute__((weak)) void {symbol}(void) {{}}\n"
                                      for symbol in sorted(REQUIRED_EXPORTS)))
            subprocess.run([cc, "-shared", "-fPIC", "-nostdlib", str(source),
                            "-o", str(library)], check=True)
            verify_linkage(library, nm, readelf)
            for flags in (("-Wl,-rpath,/tmp",), ("-Wl,--disable-new-dtags,-rpath,/tmp",)):
                with self.subTest(flags=flags):
                    compile_core(REQUIRED_EXPORTS, *flags)
                    with self.assertRaisesRegex(ValueError, "runtime search path"):
                        verify_linkage(library, nm, readelf)

    def test_ndk_tools_must_be_unique_and_complete(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            with self.assertRaises(ValueError):
                candidate_nm(root)
            first = root / "toolchains/llvm/prebuilt/first/bin"
            first.mkdir(parents=True)
            (first / "llvm-nm").touch()
            with self.assertRaises(ValueError):
                candidate_nm(root)
            (first / "llvm-readelf").touch()
            self.assertEqual(candidate_nm(root), first / "llvm-nm")
            second = root / "toolchains/llvm/prebuilt/second/bin"
            second.mkdir(parents=True)
            (second / "llvm-nm").touch()
            (second / "llvm-readelf").touch()
            with self.assertRaises(ValueError):
                candidate_nm(root)

    def test_artifact_provenance(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            scripts = root / "scripts"
            native = scripts / "native_melonds"
            native.mkdir(parents=True)
            for name in ("build_melonds_gles_candidate.py", "core_build_policy.py",
                         "core_melonds_gles.py", "core_melonds_vulkan.py",
                         "core_melonds_vulkan_wrapper.py", "check_elf_pages.py"):
                (scripts / name).write_text(name)
            (native / "translate_gles_shader.cpp").write_text("translator")
            (native / "ambient_test.h").write_text("header")
            core = {"repo": "wrapper", "commit": "a" * 40, "args": "-DTEST=1",
                    "abi_args": {"armeabi-v7a": "-DENABLE_JIT=OFF"},
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            output = root / "candidate"
            output.mkdir()
            library = output / "melondsds_libretro_android.so"
            descriptor = output / "candidate.json"
            for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
                machine, elfclass = {"arm64-v8a": (183, 2), "armeabi-v7a": (40, 1),
                                     "x86_64": (62, 2)}[abi]
                ehsize, phsize = (64, 56) if elfclass == 2 else (52, 32)
                header = bytearray(ehsize + phsize)
                header[:7] = b"\x7fELF" + bytes((elfclass, 1, 1))
                struct.pack_into("<HHI", header, 16, 3, machine, 1)
                if elfclass == 2:
                    struct.pack_into("<Q", header, 0x20, ehsize)
                    struct.pack_into("<HH", header, 0x36, phsize, 1)
                    struct.pack_into("<IIQQQQQQ", header, ehsize, 1, 5, 0, 0, 0,
                                     len(header), len(header), 16384)
                else:
                    struct.pack_into("<I", header, 0x1C, ehsize)
                    struct.pack_into("<HH", header, 0x2A, phsize, 1)
                    struct.pack_into("<IIIIIIII", header, ehsize, 1, 0, 0, 0,
                                     len(header), len(header), 5, 16384)
                library.write_bytes(header)
                for vulkan in (False, True):
                    manifest = {"candidate": "melonds-vulkan-raster" if vulkan else "melonds-gles32-raster",
                                "publishable": False, "abi": abi, "native_vulkan_candidate": vulkan,
                                "wrapper": {"repo": core["repo"], "commit": core["commit"]},
                                "engine": core["melonds_engine"], "library": library.name,
                                "sha256": digest(library), "elf": {"elf_class": elfclass * 32,
                                    "elf_machine": machine, "load_alignments": [16384]}, **candidate_recipe(root, core, abi)}
                    descriptor.write_text(json.dumps(manifest))
                    self.assertEqual(verify_candidate(output, abi, vulkan, core, root), manifest)
                    for key, value in (("publishable", True), ("publishable", 0), ("abi", "wrong"),
                                       ("candidate", "wrong"), ("native_vulkan_candidate", not vulkan),
                                       ("wrapper", {}), ("engine", {}), ("library", "../wrong.so"),
                                       ("sha256", "wrong"), ("elf", {}), ("recipe_sha256", {}),
                                       ("core_sha256", "wrong"), ("args", []), ("abi_args", ["wrong"])):
                        with self.subTest(abi=abi, vulkan=vulkan, key=key, value=value):
                            invalid = dict(manifest, **{key: value})
                            descriptor.write_text(json.dumps(invalid))
                            with self.assertRaises(ValueError):
                                verify_candidate(output, abi, vulkan, core, root)
                    # The verified object must contain exactly the generated
                    # schema, including the non-publication and ELF claims.
                    for key in manifest:
                        with self.subTest(abi=abi, vulkan=vulkan, missing=key):
                            incomplete = dict(manifest)
                            del incomplete[key]
                            descriptor.write_text(json.dumps(incomplete))
                            with self.assertRaises(ValueError):
                                verify_candidate(output, abi, vulkan, core, root)
                    for key in ("published", "release_profile", "extra_metadata"):
                        with self.subTest(abi=abi, vulkan=vulkan, extra=key):
                            descriptor.write_text(json.dumps(dict(manifest, **{key: True})))
                            with self.assertRaises(ValueError):
                                verify_candidate(output, abi, vulkan, core, root)
                    descriptor.write_text(json.dumps(manifest))
                    changed_core = copy.deepcopy(core)
                    changed_core["args"] = "-DTEST=2"
                    with self.assertRaises(ValueError):
                        verify_candidate(output, abi, vulkan, changed_core, root)
                    for file in (native / "translate_gles_shader.cpp", native / "ambient_test.h", library):
                        original = file.read_bytes()
                        file.write_bytes(original + b"changed")
                        with self.assertRaises(ValueError):
                            verify_candidate(output, abi, vulkan, core, root)
                        file.write_bytes(original)
                    # Even a recomputed library digest cannot disguise the wrong ELF ABI.
                    invalid_header = bytearray(header)
                    struct.pack_into("<H", invalid_header, 18, 3)
                    library.write_bytes(invalid_header)
                    descriptor.write_text(json.dumps(dict(manifest, sha256=digest(library))))
                    with self.assertRaises(ValueError):
                        verify_candidate(output, abi, vulkan, core, root)
                    library.write_bytes(header)
                    descriptor.write_text(json.dumps(manifest))
                    for alignment in (4096, 12288, 0):
                        bad = bytearray(header)
                        struct.pack_into("<Q" if elfclass == 2 else "<I", bad,
                                         ehsize + phsize - (8 if elfclass == 2 else 4), alignment)
                        library.write_bytes(bad)
                        descriptor.write_text(json.dumps(dict(manifest, sha256=digest(library))))
                        with self.assertRaises(ValueError):
                            verify_candidate(output, abi, vulkan, core, root)
                    library.write_bytes(header)
                    descriptor.write_text(json.dumps(manifest))
                    for name in ("build.json", "source.tar.gz"):
                        extra = output / name
                        extra.write_text("stale release evidence")
                        with self.assertRaises(ValueError):
                            verify_candidate(output, abi, vulkan, core, root)
                        with self.assertRaises(ValueError):
                            require_empty_output(output)
                        extra.unlink()
                    self.assertEqual(verify_candidate(output, abi, vulkan, core, root), manifest)

    def test_output_must_be_empty(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            require_empty_output(root / "new")
            require_empty_output(root)
            path = root / "file"
            path.write_text("existing")
            for output in (path, root):
                with self.assertRaises(ValueError):
                    require_empty_output(output)


class CompileEvidenceTests(unittest.TestCase):
    def test_exact_sources_and_definitions(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source, wrapper = root / "engine", root / "wrapper"
            paths = [source / "src" / name for name in
                     ("GPU3D_OpenGL.cpp", "GPU2D_OpenGL.cpp", "GPU_OpenGL.cpp", "OpenGLSupport.cpp")]
            paths.append(wrapper / "src/libretro/render/opengl.cpp")
            flags = "-DAMBIENT_GLES_RASTER_ONLY=1 -DHAVE_OPENGLES32"
            commands = [{"directory": str(root), "file": str(path.relative_to(root)),
                         "command": f'clang++ {flags} -c "{path}"'} for path in paths]
            verify_compile_evidence(commands, source, wrapper, False)
            native = source / "src/ambient_vulkan_candidate/renderer.cpp"
            native_command = {"directory": str(source), "file": str(native.relative_to(source)),
                              "arguments": ["clang++", "-c", str(native)]}
            integration = [source / "src/GPU.cpp", wrapper / "src/libretro/render/render.cpp",
                           wrapper / "src/libretro/core/core.cpp"]
            native_rows = [native_command] + [
                {"directory": str(root), "file": str(path.relative_to(root)),
                 "arguments": ["clang++", "-c", str(path)]} for path in integration]
            verify_compile_evidence(commands + native_rows, source, wrapper, True)
            for i, row in enumerate(native_rows):
                with self.subTest(missing_integration=row["file"]):
                    with self.assertRaisesRegex(RuntimeError, "Native Vulkan"):
                        verify_compile_evidence(commands + native_rows[:i] + native_rows[i+1:],
                                                source, wrapper, True)
                    impostor = dict(row, file=str(root / "unrelated" / Path(row["file"]).name))
                    with self.assertRaisesRegex(RuntimeError, "Native Vulkan"):
                        verify_compile_evidence(commands + native_rows[:i] + [impostor] + native_rows[i+1:],
                                                source, wrapper, True)
            for file in (native_command["file"], str(native)):
                with self.subTest(unexpected_native=file), self.assertRaisesRegex(RuntimeError, "GLES-only"):
                    verify_compile_evidence(commands + [dict(native_command, file=file)],
                                            source, wrapper, False)
            with self.assertRaisesRegex(RuntimeError, "Native Vulkan"):
                verify_compile_evidence(commands + [dict(native_command, file="other/ambient_vulkan_candidate/renderer.cpp")],
                                        source, wrapper, True)
            with self.assertRaisesRegex(RuntimeError, "Native Vulkan"):
                verify_compile_evidence(commands, source, wrapper, True)
            with self.assertRaisesRegex(RuntimeError, "desktop compute"):
                verify_compile_evidence(commands + [dict(native_command, file="src/GPU3D_Compute.cpp")],
                                        source, wrapper, False)
            for path_index in range(len(commands)):
                for bad_flags in ("-DNOT_AMBIENT_GLES_RASTER_ONLY=1 -DHAVE_OPENGLES32",
                                  "-DAMBIENT_GLES_RASTER_ONLY -DHAVE_OPENGLES32_EXTRA",
                                  "-DAMBIENT_GLES_RASTER_ONLY=0 -DHAVE_OPENGLES32",
                                  flags + " -UHAVE_OPENGLES32",
                                  flags + " -D HAVE_OPENGLES32=0",
                                  '-DOTHER="AMBIENT_GLES_RASTER_ONLY HAVE_OPENGLES32"',
                                  "-I/tmp/AMBIENT_GLES_RASTER_ONLY/HAVE_OPENGLES32"):
                    with self.subTest(path=path_index, flags=bad_flags):
                        invalid = dict(commands[path_index], command=f"clang++ {bad_flags}")
                        modified = commands.copy()
                        modified[path_index] = invalid
                        with self.assertRaisesRegex(RuntimeError, "GLES compile evidence"):
                            verify_compile_evidence(modified, source, wrapper, False)
                        with self.assertRaisesRegex(RuntimeError, "GLES compile evidence"):
                            verify_compile_evidence(commands + [invalid], source, wrapper, False)
                with self.assertRaisesRegex(RuntimeError, "GLES compile evidence"):
                    verify_compile_evidence(commands[:path_index] + commands[path_index+1:],
                                            source, wrapper, False)
            alternate = dict(commands[0], arguments=["clang++", "-U", "HAVE_OPENGLES32",
                             "-D", "HAVE_OPENGLES32=1", "-DAMBIENT_GLES_RASTER_ONLY"])
            verify_compile_evidence([alternate] + commands[1:], source, wrapper, False)


    def test_compile_mode_and_definition_matrix(self):
        from itertools import product
        import shlex
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            source, wrapper = root / "engine", root / "wrapper"
            sources = [source / "src" / name for name in
                       ("GPU3D_OpenGL.cpp", "GPU2D_OpenGL.cpp", "GPU_OpenGL.cpp", "OpenGLSupport.cpp")]
            sources.append(wrapper / "src/libretro/render/opengl.cpp")
            native = source / "src/ambient_vulkan_candidate/renderer.cpp"
            a, b = "AMBIENT_GLES_RASTER_ONLY", "HAVE_OPENGLES32"

            def options(name):
                return [([], False), (["-D" + name], True), (["-D", name + "=1"], True),
                        (["-D" + name + "=0"], False), (["-D" + name, "-U" + name], False),
                        (["-U", name, "-D" + name + "=1"], True),
                        (["-DNOT_" + name], False), (["-I/tmp/" + name], False)]

            for i, (af, ap), (bf, bp), mode, has_native, use_argv in product(
                    range(len(sources)), options(a), options(b),
                    (False, True), (False, True), (False, True)):
                rows = []
                for j, path in enumerate(sources):
                    args = ["clang++"] + (af + bf if j == i else ["-D" + a, "-D" + b]) + ["-c", str(path)]
                    rows.append({"directory": str(root), "file": str(path.relative_to(root)),
                                 **({"arguments": args} if use_argv else {"command": shlex.join(args)})})
                if has_native:
                    for path in (native, source / "src/GPU.cpp",
                                 wrapper / "src/libretro/render/render.cpp",
                                 wrapper / "src/libretro/core/core.cpp"):
                        rows.append({"directory": str(root), "file": str(path),
                                     "arguments": ["clang++", "-c", str(path)]})
                if ap and bp and mode == has_native:
                    verify_compile_evidence(rows, source, wrapper, mode)
                else:
                    with self.assertRaises(RuntimeError):
                        verify_compile_evidence(rows, source, wrapper, mode)


class RetainCandidateTests(unittest.TestCase):
    def test_noninteger_manifest_not_retained(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            library = root / "built.so"
            library.write_bytes(b"candidate")
            output = root / "output"
            core = {"repo": "wrapper", "commit": "a" * 40,
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            module = "build_melonds_gles_candidate."
            for value in (1.0, float("inf"), float("nan")):
                with self.subTest(value=value), \
                     patch(module + "candidate_recipe", return_value={"args": [value]}), \
                     patch(module + "candidate_elf_evidence", return_value={}):
                    with self.assertRaises(ValueError):
                        retain_candidate(output, library, "arm64-v8a", False, core, root)
                self.assertEqual(list(root.iterdir()), [library])

    def test_oversized_manifest_not_retained(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            library = root / "built.so"
            library.write_bytes(b"candidate")
            output = root / "output"
            core = {"repo": "wrapper", "commit": "a" * 40,
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            module = "build_melonds_gles_candidate."
            for existing in (False, True):
                if existing:
                    output.mkdir()
                with patch(module + "candidate_recipe", return_value={"args": ["x" * (256 * 1024)]}), \
                     patch(module + "candidate_elf_evidence", return_value={}):
                    with self.assertRaisesRegex(ValueError, "exceeds 256 KiB"):
                        retain_candidate(output, library, "arm64-v8a", False, core, root)
                self.assertEqual(set(root.iterdir()), {library, output} if existing else {library})
                if existing:
                    self.assertEqual(list(output.iterdir()), [])

    def test_atomic_retention_and_failure_cleanup(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            library = root / "built.so"
            library.write_bytes(b"candidate")
            output = root / "artifacts" / "output"
            core = {"repo": "wrapper", "commit": "a" * 40,
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            recipe = {"core_sha256": "test", "recipe_sha256": {}, "args": [], "abi_args": []}
            evidence = {"elf_class": 64, "elf_machine": 183, "load_alignments": [16384]}
            module = "build_melonds_gles_candidate."
            with patch(module + "candidate_recipe", return_value=recipe), \
                 patch(module + "candidate_elf_evidence", return_value=evidence):
                for existing in (False, True):
                    for mode in (False, True):
                        with self.subTest(existing=existing, mode=mode):
                            if existing:
                                output.mkdir(parents=True)
                            retain_candidate(output, library, "arm64-v8a", mode, core, root)
                            self.assertEqual((output / "melondsds_libretro_android.so").read_bytes(),
                                             library.read_bytes())
                            self.assertFalse(verify_candidate(output, "arm64-v8a", mode, core, root)["publishable"])
                            self.assertEqual(list(output.parent.iterdir()), [output])
                            shutil.rmtree(output)
                for existing in (False, True):
                    if existing:
                        output.mkdir()
                    for function in ("shutil.copy2", "candidate_recipe", "candidate_elf_evidence",
                                     "os.replace"):
                        with self.subTest(existing=existing, function=function):
                            with patch(module + function, side_effect=OSError("injected")):
                                with self.assertRaisesRegex(OSError, "injected"):
                                    retain_candidate(output, library, "arm64-v8a", True, core, root)
                            self.assertEqual(output.exists(), existing)
                            self.assertEqual(list(output.parent.iterdir()), [output] if existing else [])
                            if existing:
                                self.assertEqual(list(output.iterdir()), [])
                    if existing:
                        output.rmdir()

                def concurrent_writer(*args):
                    output.mkdir()
                    (output / "other").write_text("preserve")
                    return evidence

                with patch(module + "candidate_elf_evidence", side_effect=concurrent_writer):
                    with self.assertRaises(ValueError):
                        retain_candidate(output, library, "arm64-v8a", True, core, root)
                self.assertEqual((output / "other").read_text(), "preserve")
                self.assertEqual(list(output.parent.iterdir()), [output])

    def test_partial_copy_and_rename_race(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            library = root / "built.so"
            library.write_bytes(b"candidate")
            output = root / "output"
            core = {"repo": "wrapper", "commit": "a" * 40,
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            module = "build_melonds_gles_candidate."

            def partial_copy(source, destination):
                destination.write_bytes(b"partial")
                raise OSError("copy interrupted")

            with patch(module + "shutil.copy2", side_effect=partial_copy):
                with self.assertRaisesRegex(OSError, "copy interrupted"):
                    retain_candidate(output, library, "arm64-v8a", False, core, root)
            self.assertEqual(list(root.iterdir()), [library])

            import os
            real_replace = os.replace

            def concurrent_replace(source, destination):
                destination.mkdir()
                (destination / "other").write_text("preserve")
                real_replace(source, destination)

            with patch(module + "candidate_recipe", return_value={}), \
                 patch(module + "candidate_elf_evidence", return_value={}), \
                 patch(module + "os.replace", side_effect=concurrent_replace):
                with self.assertRaises(OSError):
                    retain_candidate(output, library, "arm64-v8a", True, core, root)
            self.assertEqual((output / "other").read_text(), "preserve")
            self.assertEqual(set(root.iterdir()), {library, output})


    def test_symlink_output_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            for exists in (False, True):
                target = root / ("existing" if exists else "missing")
                if exists:
                    target.mkdir()
                output = root / "link"
                output.symlink_to(target, target_is_directory=True)
                with self.assertRaises(ValueError):
                    require_empty_output(output)
                with self.assertRaisesRegex(ValueError, "Invalid candidate directory"):
                    verify_candidate(output, "arm64-v8a", False, {})
                self.assertEqual(target.exists(), exists)
                output.unlink()


class BuildModeTests(unittest.TestCase):
    def test_valid_build_modes_dispatch(self):
        import build_melonds_gles_candidate as candidate

        for flags, prepare, output, vulkan, smoke in (
                ([], False, None, False, False),
                (["--prepare-only"], True, None, False, False),
                (["--prepare-only", "--validate-vulkan"], True, None, True, False),
                (["--host-smoke"], False, None, True, True),
                (["--output", "unused"], False, Path("unused").absolute(), False, False),
                (["--validate-vulkan", "--output", "unused"], False, Path("unused").absolute(), True, False)):
            with self.subTest(flags=flags), patch("sys.argv", ["candidate", *flags]), \
                    patch.object(candidate, "build") as build:
                candidate.main()
                build.assert_called_once()
                self.assertEqual(build.call_args.args[3:], (prepare, output, vulkan, smoke))
                self.assertFalse(build.call_args.kwargs)

    def test_host_smoke_requires_native_vulkan_before_checkout(self):
        import build_melonds_gles_candidate as candidate

        with patch.object(candidate, "checkout") as checkout, \
                patch.object(candidate, "validate_catalog") as catalog:
            with self.assertRaisesRegex(ValueError, "requires the native Vulkan candidate"):
                candidate.build(None, "arm64-v8a", None, host_smoke=True)
            checkout.assert_not_called()
            catalog.assert_not_called()

    def test_build_environment_requires_only_mode_specific_tools(self):
        import build_melonds_gles_candidate as candidate

        with tempfile.TemporaryDirectory() as work:
            ndk = Path(work)
            for missing in ("nm", "readelf"):
                with self.subTest(missing=missing), patch.object(
                        candidate.shutil, "which", side_effect=lambda name: None if name == missing else "/host/" + name):
                    with self.assertRaisesRegex(RuntimeError, "Host nm and readelf"):
                        candidate.candidate_build_environment("arm64-v8a", None, True)
            with patch.object(candidate.shutil, "which", side_effect=lambda name: "/host/" + name):
                self.assertEqual(candidate.candidate_build_environment("arm64-v8a", None, True),
                                 (["-DENABLE_JIT=OFF"], "/host/nm"))
            for missing_ndk in (None, ndk):
                with self.assertRaisesRegex(ValueError, "NDK toolchain"):
                    candidate.candidate_build_environment("arm64-v8a", missing_ndk, False)
            toolchain = ndk / "build/cmake/android.toolchain.cmake"
            toolchain.parent.mkdir(parents=True)
            toolchain.touch()
            with self.assertRaisesRegex(ValueError, "llvm-nm"):
                candidate.candidate_build_environment("arm64-v8a", ndk, False)
            bin_dir = ndk / "toolchains/llvm/prebuilt/host/bin"
            bin_dir.mkdir(parents=True)
            (bin_dir / "llvm-nm").touch()
            (bin_dir / "llvm-readelf").touch()
            for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
                args, nm = candidate.candidate_build_environment(abi, ndk, False)
                self.assertEqual(nm, bin_dir / "llvm-nm")
                self.assertEqual(args, ["-DCMAKE_TOOLCHAIN_FILE=" + str(toolchain),
                                       "-DANDROID_ABI=" + abi, "-DANDROID_PLATFORM=android-29",
                                       "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                                       "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384",
                                       "-DCMAKE_MODULE_LINKER_FLAGS=-Wl,-z,max-page-size=16384"])

    def test_build_environment_checked_before_checkout(self):
        import build_melonds_gles_candidate as candidate

        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / "cores").mkdir()
            (root / "cores/cores.json").write_text("{}")
            core = {"core": "melondsds", "abis": ["arm64-v8a"],
                    "repo": "wrapper", "commit": "a" * 40,
                    "melonds_engine": {"repo": "engine", "commit": "b" * 40}}
            with patch.object(candidate, "ROOT", root), \
                    patch.object(candidate, "validate_catalog", return_value=(None, [core], None)), \
                    patch.object(candidate, "checkout") as checkout:
                with self.assertRaisesRegex(ValueError, "NDK toolchain"):
                    candidate.build(root, "arm64-v8a", None)
                checkout.assert_not_called()
                with patch.object(candidate.shutil, "which", return_value=None):
                    with self.assertRaisesRegex(RuntimeError, "Host nm and readelf"):
                        candidate.build(root, "arm64-v8a", None, validate_vulkan=True, host_smoke=True)
                checkout.assert_not_called()
                self.assertFalse((root / "deps").exists())
                # Preparation intentionally does not require the Android NDK
                # or host ELF tools. Stop when its first checkout is reached.
                with patch.object(candidate, "candidate_build_environment") as environment:
                    checkout.side_effect = RuntimeError("checkout reached")
                    with self.assertRaisesRegex(RuntimeError, "checkout reached"):
                        candidate.build(root, "arm64-v8a", None, prepare_only=True)
                    environment.assert_not_called()
                    checkout.assert_called_once()

    def test_conflicting_modes_fail_before_build_or_checkout(self):
        import contextlib
        import io
        import build_melonds_gles_candidate as candidate

        for flags in (["--prepare-only", "--output", "unused"],
                      ["--host-smoke", "--output", "unused"],
                      ["--host-smoke", "--prepare-only"],
                      ["--verify-output", "unused", "--prepare-only"],
                      ["--verify-output", "unused", "--host-smoke"],
                      ["--verify-output", "unused", "--output", "other"]):
            with self.subTest(flags=flags), patch("sys.argv", ["candidate", *flags]), \
                    patch.object(candidate, "build") as build, \
                    patch.object(candidate, "verify_candidate") as verify, \
                    contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaises(SystemExit) as exc:
                    candidate.main()
                self.assertEqual(exc.exception.code, 2)
                build.assert_not_called()
                verify.assert_not_called()
        for prepare, output, smoke in ((True, Path("unused"), False),
                                       (True, None, True),
                                       (False, Path("unused"), True),
                                       (True, Path("unused"), True)):
            with self.subTest(prepare=prepare, output=output, smoke=smoke), \
                    patch.object(candidate, "checkout") as checkout:
                with self.assertRaises(ValueError):
                    candidate.build(None, "arm64-v8a", None, prepare, output, False, smoke)
                checkout.assert_not_called()


class CheckoutTests(unittest.TestCase):
    def test_exact_upstream_pin(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            upstream = root / "upstream"
            subprocess.run(["git", "init", "-q", "--object-format=sha1", str(upstream)], check=True)
            subprocess.run(["git", "-C", str(upstream), "-c", "user.name=Test",
                            "-c", "user.email=test@example.invalid", "commit", "-q",
                            "--allow-empty", "-m", "pinned"], check=True)
            pin = subprocess.check_output(["git", "-C", str(upstream), "rev-parse", "HEAD"], text=True).strip()
            checkout(root / "valid", str(upstream), pin)
            # A host configured for SHA-256 must still fetch the SHA-1 catalog pin.
            with patch.dict("os.environ", {"GIT_DEFAULT_HASH": "sha256"}):
                checkout(root / "sha256-default", str(upstream), pin)
            self.assertEqual(subprocess.check_output(
                ["git", "-C", str(root / "sha256-default"), "rev-parse", "HEAD"],
                text=True).strip(), pin)
            self.assertEqual(subprocess.check_output(
                ["git", "-C", str(root / "sha256-default"), "rev-parse", "--show-object-format"],
                text=True).strip(), "sha1")
            self.assertEqual(subprocess.check_output(["git", "-C", str(root / "valid"),
                             "rev-parse", "HEAD"], text=True).strip(), pin)
            for invalid in ("HEAD", "main", pin[:12], "g" * 40, ""):
                with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                    checkout(root / "invalid", str(upstream), invalid)
                self.assertFalse((root / "invalid").exists())
            # A real annotated tag has a full SHA but peels to another commit.
            subprocess.run(["git", "-C", str(upstream), "-c", "user.name=Test",
                            "-c", "user.email=test@example.invalid", "-c", "tag.gpgSign=false",
                            "tag", "-a", "-m", "not a commit", "annotated"], check=True)
            tag = subprocess.check_output(["git", "-C", str(upstream), "rev-parse",
                           "refs/tags/annotated"], text=True).strip()
            self.assertNotEqual(tag, pin)
            with self.assertRaisesRegex(ValueError, "does not match"):
                checkout(root / "tag-object", str(upstream), tag)
            self.assertNotEqual(subprocess.run(["git", "-C", str(root / "tag-object"),
                                "rev-parse", "--verify", "HEAD"], capture_output=True).returncode, 0)
            with patch("subprocess.check_output", return_value="0" * 40 + "\n"):
                with self.assertRaisesRegex(ValueError, "does not match"):
                    checkout(root / "mismatch", str(upstream), pin)
            self.assertNotEqual(subprocess.run(["git", "-C", str(root / "mismatch"),
                                "rev-parse", "--verify", "HEAD"], capture_output=True).returncode, 0)


class ManifestSyntaxTests(unittest.TestCase):
    def test_manifest_size_and_numeric_types(self):
        with tempfile.TemporaryDirectory() as work:
            descriptor = Path(work) / "candidate.json"
            limit = 256 * 1024
            for size in (2, limit - 1, limit):
                descriptor.write_bytes(b"{}" + b" " * (size - 2))
                self.assertEqual(read_candidate_manifest(descriptor), {})
            for size in (limit + 1, 4 * limit):
                descriptor.write_bytes(b"{}" + b" " * (size - 2))
                with self.assertRaisesRegex(ValueError, "exceeds 256 KiB"):
                    read_candidate_manifest(descriptor)
            for value in ("1.0", "1e0", "-0.0", "1e9999", "-1e9999", "1e-9999"):
                with self.subTest(value=value):
                    descriptor.write_text('{"elf": {"load_alignments": [' + value + ']}}')
                    with self.assertRaises(ValueError):
                        read_candidate_manifest(descriptor)
            for levels in (1, 63):
                value = 'quoted " and ' + '[' * 100 + '}' * 100 + '\\'
                descriptor.write_bytes(b'{"x":' + b"[" * levels + json.dumps(value).encode()
                                       + b"]" * levels + b"}")
                nested = read_candidate_manifest(descriptor)["x"]
                for _ in range(levels):
                    nested = nested[0]
                self.assertEqual(nested, value)
            descriptor.write_bytes(b'{"x":' + b"[" * 64 + b"0" + b"]" * 64 + b"}")
            with self.assertRaisesRegex(ValueError, "nesting"):
                read_candidate_manifest(descriptor)
            descriptor.write_bytes(b'{"x":' + b"[" * 10000 + b"0" + b"]" * 10000 + b"}")
            with self.assertRaisesRegex(ValueError, "nesting"):
                read_candidate_manifest(descriptor)
            descriptor.write_bytes(b'{"x":"\xff"}')
            with self.assertRaises(ValueError):
                read_candidate_manifest(descriptor)
            descriptor.write_text('{"elf":{"elf_class":64,"elf_machine":183,"load_alignments":[16384]}}')
            self.assertEqual(read_candidate_manifest(descriptor)["elf"]["load_alignments"], [16384])

    def test_strict_manifest_syntax(self):
        with tempfile.TemporaryDirectory() as work:
            descriptor = Path(work) / "candidate.json"
            for valid in ({}, {"publishable": False, "wrapper": {"repo": "upstream"}},
                          {"args": ["-DTEST=1"], "elf": {"load_alignments": [16384]}}):
                descriptor.write_text(json.dumps(valid), encoding="utf-8")
                self.assertEqual(read_candidate_manifest(descriptor), valid)
            for invalid in ('[]', 'null', 'true', '1', '"manifest"', '{',
                            '{"publishable":true,"publishable":false}',
                            '{"wrapper":{"commit":"wrong","commit":"right"}}',
                            r'{"abi":"wrong","\u0061bi":"right"}',
                            '{"x":NaN}', '{"x":Infinity}', '{"x":-Infinity}'):
                with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                    descriptor.write_text(invalid, encoding="utf-8")
                    read_candidate_manifest(descriptor)


if __name__ == "__main__":
    unittest.main()
