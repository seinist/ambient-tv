import json
import shutil
import subprocess
from pathlib import Path
import tempfile
import struct
import unittest
from core_acceleration_audit import AUDITED, audit_acceleration, compiler_commands, compile_source, defines, requirements
from unittest.mock import patch
from core_link_evidence import target_commands

from core_build_policy import (REQUIRED_EXPORTS, audit_commands, ndk_flags, plan,
                               select_library, verify_elf_abi, dynamic_dependencies, prepare_cmake, prepare_ndk)


class CoreBuildPolicyTest(unittest.TestCase):
    def setUp(self):
        self.catalog = json.loads((Path(__file__).resolve().parents[1] / "cores/cores.json").read_text())

    def test_citra_arm64_dynarmic_honors_scoped_legacy_cmake_options(self):
        import shutil
        import subprocess
        from core_citra_arm64 import DYNARMIC_CMAKE_INTEGRATION

        cmake = shutil.which("cmake")
        ninja = shutil.which("ninja")
        compiler = shutil.which("clang++") or shutil.which("c++")
        if not (cmake and ninja and compiler):
            self.skipTest("CMake, Ninja and a C++ compiler required")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source"
            dependency = source / "ambient-dynarmic"
            dependency.mkdir(parents=True)
            # Match the pinned project's policy baseline and option defaults.
            (dependency / "CMakeLists.txt").write_text(
                'cmake_minimum_required(VERSION 3.12)\n'
                'project(dynarmic LANGUAGES CXX)\n'
                'option(DYNARMIC_TESTS "Build tests" ON)\n'
                'option(DYNARMIC_USE_BUNDLED_EXTERNALS "Bundled" OFF)\n'
                'option(DYNARMIC_USE_PRECOMPILED_HEADERS "PCH" ON)\n'
                'option(DYNARMIC_ENABLE_NO_EXECUTE_SUPPORT "W^X" OFF)\n'
                'file(WRITE "${CMAKE_BINARY_DIR}/options.txt" '
                '"${DYNARMIC_TESTS};${DYNARMIC_USE_BUNDLED_EXTERNALS};'
                '${DYNARMIC_USE_PRECOMPILED_HEADERS};${DYNARMIC_ENABLE_NO_EXECUTE_SUPPORT}")\n'
                'add_library(dynarmic STATIC core.cpp)\n'
                'if(DYNARMIC_USE_PRECOMPILED_HEADERS)\n'
                '  target_precompile_headers(dynarmic PRIVATE <vector>)\n'
                'endif()\n')
            (dependency / "core.cpp").write_text("int dynarmic_fixture() { return 7; }\n")
            (source / "CMakeLists.txt").write_text(
                'cmake_minimum_required(VERSION 3.12)\n'
                'project(fixture LANGUAGES CXX)\n'
                'set(ANDROID ON)\nset(ARCHITECTURE_ARM64 ON)\n'
                + DYNARMIC_CMAKE_INTEGRATION +
                '\nendif()\n'
                'if(DEFINED CMAKE_POLICY_DEFAULT_CMP0077)\n'
                '  message(FATAL_ERROR "Dynarmic policy leaked outside its function")\n'
                'endif()\n')
            for stale_cache in (False, True):
                with self.subTest(stale_cache=stale_cache):
                    build = root / ("cached" if stale_cache else "fresh")
                    flags = (["-DDYNARMIC_TESTS:BOOL=ON",
                              "-DDYNARMIC_USE_BUNDLED_EXTERNALS:BOOL=OFF",
                              "-DDYNARMIC_USE_PRECOMPILED_HEADERS:BOOL=ON",
                              "-DDYNARMIC_ENABLE_NO_EXECUTE_SUPPORT:BOOL=OFF"]
                             if stale_cache else [])
                    subprocess.run([cmake, "-S", str(source), "-B", str(build),
                                    "-G", "Ninja", "-DCMAKE_CXX_COMPILER=" + compiler,
                                    "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON", *flags],
                                   check=True, capture_output=True, text=True)
                    self.assertEqual((build / "options.txt").read_text(), "OFF;ON;OFF;ON")
                    commands = json.loads((build / "compile_commands.json").read_text())
                    self.assertEqual(len(commands), 1)
                    self.assertNotIn("cmake_pch", commands[0]["command"])
                    subprocess.run([cmake, "--build", str(build), "--target", "dynarmic"],
                                   check=True, capture_output=True, text=True)

    def test_melonds_vulkan_shader_contract(self):
        from core_melonds_vulkan import translate
        vs = ("#version 140\nin vec2 vPosition;\nuniform uint uDepth;\n"
              "void main() { gl_Position = vec4(vPosition, "
              "(float(uDepth) / 8388608.0) - 1.0, 1.0); }\n")
        fs = ("#version 140\nuniform uvec4 uColor;\nuniform uint uOpaquePolyID;\n"
              "uniform uint uFogFlag;\nout vec4 oColor;\nout vec4 oAttr;\n")
        vertex, va = translate("3DClearVS", vs)
        fragment, fa = translate("3DClearFS", fs)
        self.assertEqual(va["push_layout"], fa["push_layout"])
        for shader in (vertex, fragment):
            self.assertIn("layout(offset=0) uint uDepth;", shader)
            self.assertIn("layout(offset=16) uvec4 uColor;", shader)
            self.assertIn("layout(offset=32) uint uOpaquePolyID;", shader)
            self.assertIn("layout(offset=36) uint uFogFlag;", shader)
        self.assertIn("float(uDepth) / 16777216.0", vertex)
        self.assertIn("layout(location=0) in vec2 vPosition;", vertex)
        self.assertIn("layout(location=1) out vec4 oAttr;", fragment)
        with self.assertRaises(ValueError):
            translate("3DClearVS", vs.replace("uniform uint uDepth;", "uniform float uDepth;"))
        with self.assertRaises(ValueError):
            translate("3DClearFS", fs.replace("out vec4 oAttr;", "out vec4 unknown;"))

    def test_melonds_raster_preflight_rejects_interface_drift(self):
        from core_melonds_vulkan import preflight_raster_sources
        from copy import deepcopy
        varying = {"name": "fColor", "type": "vec4", "interpolation": ""}
        vertex = {"bindings": {}, "descriptor_counts": {},
                  "interfaces": {"in": {0: {}}, "out": {0: varying}}}
        fragment = {"bindings": {}, "descriptor_counts": {},
                    "interfaces": {"in": {0: varying}, "out": {0: {}}}}
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            shaders = root / "src/OpenGL_shaders"
            shaders.mkdir(parents=True)
            for name in ("3DClearVS", "3DClearFS"):
                (shaders / (name + ".glsl")).write_text("fixture")
            with patch("core_melonds_vulkan.PROGRAMS", (("clear", "3DClearVS", "3DClearFS", False),)):
                def run(v, f):
                    with patch("core_melonds_vulkan.translate", side_effect=[("", v), ("", f)]):
                        preflight_raster_sources(root)
                run(vertex, fragment)
                for side, direction, location in (("vertex", "in", 1), ("fragment", "out", 2)):
                    v, f = deepcopy(vertex), deepcopy(fragment)
                    (v if side == "vertex" else f)["interfaces"][direction][location] = {}
                    with self.assertRaisesRegex(ValueError, "packed vertex ABI|sparse output"):
                        run(v, f)
                for field, value in (("name", "fZ"), ("type", "vec3"), ("interpolation", "flat")):
                    f = deepcopy(fragment)
                    f["interfaces"]["in"][0][field] = value
                    with self.assertRaisesRegex(ValueError, "vertex/fragment interface mismatch"):
                        run(vertex, f)
                f = deepcopy(fragment)
                f["interfaces"]["in"].clear()
                with self.assertRaisesRegex(ValueError, "vertex/fragment interface mismatch"):
                    run(vertex, f)

    def test_melonds_native_savestate_preserves_legacy_callbacks(self):
        import subprocess
        from core_melonds_vulkan_wrapper import prepare_native_engine, NATIVE_ENGINE_SOURCES
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "src").mkdir()
            # Keep the full set of production anchors explicit and compile
            # their actual transformed legacy callbacks, including bank remap.
            fixture = Path(__file__).resolve().parent / "native_melonds/legacy_engine_fixture"
            for name in ("GPU.h", "GPU.cpp"):
                (root / "src" / name).write_text((fixture / name).read_text())
            self.assertEqual(set(NATIVE_ENGINE_SOURCES), {"src/GPU.h", "src/GPU.cpp"})
            prepare_native_engine(root)
            output = root / "savestate"
            subprocess.run(["c++", "-std=c++17", "-Wall", "-Wextra", "-Werror",
                            str(root / "src/GPU.cpp"), "-o", str(output)], check=True)
            subprocess.run([str(output)], check=True)
            with self.assertRaises(ValueError):
                prepare_native_engine(root)

    def test_melonds_candidate_uses_single_shared_header(self):
        import subprocess
        from build_melonds_gles_candidate import install_native_headers
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / "engine"
            shared = source / "src"
            native = shared / "ambient_vulkan_candidate"
            headers = Path(directory) / "headers"
            native.mkdir(parents=True)
            headers.mkdir()
            content = "#pragma once\nstruct DsSharedHeader {};\n"
            (headers / "ambient_ds_shared.h").write_text(content)
            (shared / "ambient_ds_shared.h").write_text(content)
            (headers / "ambient_vulkan_fixture.h").write_text(
                '#pragma once\n#include "ambient_ds_shared.h"\n')
            install_native_headers(source, native, headers)
            self.assertFalse((native / "ambient_ds_shared.h").exists())
            self.assertTrue((native / "ambient_vulkan_fixture.h").is_file())
            fixture = shared / "fixture.cpp"
            fixture.write_text('#include "ambient_ds_shared.h"\n'
                               '#include "ambient_vulkan_candidate/ambient_vulkan_fixture.h"\n')
            subprocess.run(["c++", "-std=c++17", "-Werror", "-fsyntax-only",
                            "-I", str(shared), str(fixture)], check=True)
            (shared / "ambient_ds_shared.h").write_text("stale")
            with self.assertRaisesRegex(ValueError, "Shared renderer header differs"):
                install_native_headers(source, native, headers)

    def test_melonds_gles_candidate_contracts(self):
        import shutil
        import subprocess
        from core_melonds_gles import prepare_pixel_calls, prepare_3d_ubo, prepare_3d
        core = next(c for c in self.catalog["cores"] if c["core"] == "melondsds")
        engine = core["melonds_engine"]
        job = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                   cores="melondsds", abis="arm64-v8a")["include"][0]
        self.assertIn("-DMELONDS_REPOSITORY_TAG=" + engine["commit"], job["args"])
        self.assertIn("-DMELONDS_REPOSITORY_URL=" + engine["repo"], job["args"])
        self.assertNotIn("melonds_engine", job)
        from copy import deepcopy
        updated = deepcopy(self.catalog)
        next(c for c in updated["cores"] if c["core"] == "melondsds")["melonds_engine"]["commit"] = "b"*40
        changed = plan(updated, "workflow_dispatch", "refs/heads/main", False,
                       cores="melondsds", abis="arm64-v8a")["include"][0]
        self.assertEqual(job["commit"], changed["commit"])
        self.assertNotEqual(job["args"], changed["args"])
        self.assertIn("-DMELONDS_REPOSITORY_TAG=" + "b"*40, changed["args"])
        compiler = shutil.which("c++")
        self.assertIsNotNone(compiler, "C++ compiler required for melonDS GLES contract tests")
        base = Path(__file__).resolve().parent / "native_melonds"
        with tempfile.TemporaryDirectory() as directory:
            for name in ("ambient_gles_contract_test", "ambient_gles_pixels_test"):
                binary = Path(directory) / name
                subprocess.run([compiler, "-std=c++17", "-Wall", "-Wextra", "-Werror",
                                "-I", str(base), str(base / (name + ".cpp")),
                                "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=10)
        fixture = ('#include "GPU_OpenGL.h"\n'
                   'glFramebufferTexture(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, Tex, 0);\n'
                   'glTexImage2D(GL_TEXTURE_2D, 0, GL_RGB5_A1, 256, 256, 0, GL_RGBA, GL_UNSIGNED_SHORT_1_5_5_5_REV, nullptr);\n'
                   'glTexSubImage2D(GL_TEXTURE_2D,0,0,0,256,256,GL_RGBA,\n'
                   ' GL_UNSIGNED_SHORT_1_5_5_5_REV, data);\n')
        expected = {"attachments": 1, "alloc2d": 1, "upload2d": 1}
        output = prepare_pixel_calls(fixture, "fixture", expected)
        self.assertIn("ambientAttach2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, Tex, 0);", output)
        self.assertIn("ambientAllocate5551_2D(GL_TEXTURE_2D", output)
        self.assertIn("ambientUpload5551_2D(GL_TEXTURE_2D", output)
        with self.assertRaises(ValueError):
            prepare_pixel_calls(fixture.replace("nullptr", "data"), "fixture", expected)
        with self.assertRaises(ValueError):
            prepare_pixel_calls(fixture + "glFramebufferTexture(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, Other, 0);", "fixture", expected)
        ubo = ("    void* unibuf = glMapBuffer(GL_UNIFORM_BUFFER, GL_WRITE_ONLY);\n"
               "    if (unibuf) memcpy(unibuf, &ShaderConfig, sizeof(ShaderConfig));\n"
               "    glUnmapBuffer(GL_UNIFORM_BUFFER);")
        self.assertIn("glBufferSubData(GL_UNIFORM_BUFFER, 0, sizeof(ShaderConfig), &ShaderConfig);",
                      prepare_3d_ubo(ubo))
        # The focused UBO test must not weaken full-source anchor validation.
        with self.assertRaisesRegex(ValueError, "shared DS geometry header"):
            prepare_3d(ubo)
        with self.assertRaisesRegex(ValueError, "3D UBO update"):
            prepare_3d_ubo(ubo.replace("glUnmapBuffer", "otherUnmap"))
        with self.assertRaisesRegex(ValueError, "3D UBO update"):
            prepare_3d_ubo(ubo + "\n" + ubo)

    def test_citra_ci_version_template_accepts_empty_repository(self):
        import tempfile
        from pathlib import Path
        from core_build_policy import prepare_cmake
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "src/common/CMakeLists.txt"
            path.parent.mkdir(parents=True)
            path.write_text('string(REGEX MATCH "citra-emu/citra-?(.*)" OUTVAR ${BUILD_REPOSITORY})')
            tests = Path(temp) / "src/tests/CMakeLists.txt"
            tests.parent.mkdir(parents=True)
            tests.write_text("target_link_libraries(tests PRIVATE common core video_core)\n")
            prepare_cmake(Path(temp), "citra2018", "baseline")
            self.assertIn('"${BUILD_REPOSITORY}"', path.read_text())
            self.assertIn("if(ANDROID)\n    target_link_libraries(tests PRIVATE log)\nendif()", tests.read_text())
            self.assertEqual(tests.read_text().count("target_link_libraries(tests PRIVATE log)"), 1)

    def test_ndk_dotdot_source_identity(self):
        from core_acceleration_audit import evidence
        self.assertTrue(evidence([["-c", "/src/yabause/src/libretro/jni/../../sh2int.c",
                                   "-DAMBIENT_SH2_ARM64_JIT=1"]],
                                 "yabause/src/sh2int.c", (("AMBIENT_SH2_ARM64_JIT", "1"),)))

    def test_patched_source_contract(self):
        from core_hotpath_patches import patched_sources
        from core_link_evidence import source_dependencies
        for core in self.catalog["cores"]:
            self.assertTrue(patched_sources(core["core"], "arm64-v8a", "optimized"))
        self.assertIn("Common/Thread/ThreadManager.cpp", patched_sources("ppsspp", "arm64-v8a", "optimized"))
        self.assertIn("src/memfile.h", patched_sources("noods", "arm64-v8a", "baseline"))
        self.assertEqual(patched_sources("picodrive", "x86", "optimized"), {"pico/sound/mix.c"})
        self.assertNotIn("libco/arm.c", patched_sources("bsnes", "arm64-v8a", "optimized"))
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root/"a.d").write_text("a.o: src/a.cpp \\\n src/b.h\nsrc/b.h:\n")
            self.assertEqual(source_dependencies(["-MMD", "-c", "src/a.cpp", "-MF", "a.d"], root),
                             {root/"src/a.cpp", root/"src/b.h"})

    def test_pgo_acceleration_matches_optimized(self):
        for profile in ("pgo-generate", "pgo-use"):
            for core in ("picodrive", "snes9x2010", "mednafen_saturn"):
                job = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                           cores=core, abis="arm64-v8a", profile=profile)["include"][0]
                optimized = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                                 cores=core, abis="arm64-v8a", profile="optimized")["include"][0]
                self.assertEqual(job["makevars"], optimized["makevars"])
                self.assertEqual(requirements(core, "arm64-v8a", profile),
                                 requirements(core, "arm64-v8a", "optimized"))

    def test_pgo_is_artifact_only_and_requires_one_explicit_target(self):
        for profile in ("pgo-generate", "pgo-use"):
            jobs = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False,
                        cores="mgba", abis="arm64-v8a", profile=profile)["include"]
            self.assertEqual(len(jobs), 1)
            self.assertTrue(jobs[0]["artifact"].startswith("candidate-pgo-"))
            with self.assertRaises(ValueError):
                plan(self.catalog, "workflow_dispatch", "refs/heads/main", True,
                     cores="mgba", abis="arm64-v8a", profile=profile)
            with self.assertRaises(ValueError):
                plan(self.catalog, "workflow_dispatch", "refs/heads/main", False, profile=profile)
            flag = jobs[0]["cflags"].split()[1]
            commands = [["clang", "-O3", flag, "-flto=thin", "-c", "a.c"], ["clang", flag, "-flto=thin", "-shared", "a.o"]]
            self.assertEqual(audit_commands("", profile, scoped_commands=commands)["pgo_compiles"], 1)
            with self.assertRaises(ValueError):
                audit_commands("", profile, scoped_commands=[commands[0], ["clang", "-shared", "a.o"]])

    def test_release_matrix(self):
        matrix = plan(self.catalog, "push", "refs/heads/main", False)["include"]
        self.assertEqual(len(matrix), sum(len(c.get("abis", self.catalog["abis"])) for c in self.catalog["cores"]))
        self.assertTrue(all(item["profile"] == "baseline" for item in matrix))
        self.assertEqual(len({item["artifact"] for item in matrix}), len(matrix))

    def test_catalog_rejects_malformed_field_types(self):
        from copy import deepcopy
        from core_build_policy import validate_catalog
        validate_catalog(self.catalog)
        fixture = {"abis": ["arm64-v8a"], "cores": [
            {"core": "fixture", "repo": "https://github.com/example/core",
             "commit": "a" * 40, "build": "ndk", "jni": "."}]}
        validate_catalog(fixture)
        malformed = (None, True, 17, [], {}, ["arm64-v8a"], {"arm64-v8a": True})
        for field in ("core", "repo", "commit", "build", "jni", "extended"):
            for value in malformed:
                if field == "extended" and isinstance(value, bool):
                    continue
                broken = deepcopy(fixture)
                broken["cores"][0][field] = value
                with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                    validate_catalog(broken)
        for value in (None, True, 17, "arm64-v8a", [], {}, {"arm64-v8a": True},
                      [None], [[]], [{}], ["arm64-v8a", "arm64-v8a"]):
            broken = deepcopy(fixture)
            broken["cores"][0]["abis"] = value
            with self.subTest(core_abis=value), self.assertRaises(ValueError):
                validate_catalog(broken)
            broken = deepcopy(fixture)
            broken["abis"] = value
            with self.subTest(catalog_abis=value), self.assertRaises(ValueError):
                validate_catalog(broken)
        for value in ("", " ", "../outside", "/absolute", "foo/../bar"):
            broken = deepcopy(fixture)
            broken["cores"][0]["jni"] = value
            with self.subTest(jni=value), self.assertRaises(ValueError):
                validate_catalog(broken)
        broken = deepcopy(fixture)
        del broken["cores"][0]["jni"]
        with self.assertRaises(ValueError):
            validate_catalog(broken)
        for flag in (True, False):
            valid = deepcopy(fixture)
            valid["cores"][0].update(extended=flag, abis=["arm64-v8a"])
            self.assertEqual(validate_catalog(valid)[2], ["fixture"])

    def test_dosbox_pure_release_level_follows_o3_profiles(self):
        import tempfile
        from core_build_policy import PROFILES
        upstream = ("else\n  BUILD    := RELEASE\n  BUILDDIR := release\n"
                    "  CFLAGS   := -DNDEBUG -O2 -fno-ident\n  LDFLAGS  += -O2\nendif\n")
        for profile in ("baseline", "optimized", "optimized-a57"):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "jni").mkdir()
                (root / "jni" / "Android.mk").write_text(upstream)
                prepare_ndk(root, "dosbox_pure", profile)
                text = (root / "jni" / "Android.mk").read_text()
                if "-O3" in PROFILES[profile][0]:
                    self.assertIn("CFLAGS   := -DNDEBUG -O3 -fno-ident", text)
                    self.assertIn("LDFLAGS  += -O3", text)
                    self.assertNotIn("-O2", text)
                else:
                    self.assertEqual(upstream, text)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "jni").mkdir()
            (root / "jni" / "Android.mk").write_text("CFLAGS := -O2\n")
            with self.assertRaises(ValueError):
                prepare_ndk(root, "dosbox_pure", "optimized")

    def test_np2kai_android_recipe_correction(self):
        from core_build_policy import prepare_ndk
        recipe = "include $(CORE_DIR)/sdl/Makefile.common\n\nINCFLAGS += (NP21_INCFLAGS) \\\n\t-I$(NP2_PATH)/sdl/libretro\n"
        common = ("SOURCES_C := $(NP2_PATH)/generic/hostdrv.c \\\n\t$(NP2_PATH)/sound/sound.c\n"
                  "NP21_SOURCES_C := $(NP2_PATH)/debugsub386.c \\\n    $(NP2_PATH)/generic/hostdrv.c\n")
        def tree(root, mk=recipe, shared=common):
            (root / "jni").mkdir()
            (root / "sdl").mkdir()
            (root / "sound").mkdir()
            (root / "jni" / "Android.mk").write_text(mk)
            (root / "sdl" / "Makefile.common").write_text(shared)
            for name in ("ymzadpcmc.c", "ymzadpcmg.c"):
                (root / "sound" / name).write_text("")
        for profile in ("baseline", "optimized", "optimized-a57"):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                tree(root)
                prepare_ndk(root, "np2kai", profile)
                text = (root / "jni" / "Android.mk").read_text()
                self.assertIn("INCFLAGS += $(NP21_INCFLAGS) \\\n", text)
                self.assertNotIn("+= (NP21", text)
                self.assertIn("SOURCES_C += $(NP2_PATH)/sound/ymzadpcmc.c $(NP2_PATH)/sound/ymzadpcmg.c\n", text)
                self.assertIn("$(filter-out $(NP2_PATH)/generic/hostdrv.c,$(NP21_SOURCES_C))", text)
                if shutil.which("make"):
                    probe = root / "probe.mk"
                    probe.write_text("CORE_DIR := .\nNP2_PATH := .\ninclude sdl/Makefile.common\n"
                                     + text.split("include $(CORE_DIR)/sdl/Makefile.common\n", 1)[1].split("INCFLAGS", 1)[0]
                                     + "all:\n\t@echo $(sort $(SOURCES_C) $(NP21_SOURCES_C)) $(words $(SOURCES_C) $(NP21_SOURCES_C))\n")
                    out = subprocess.run(["make", "-s", "-f", str(probe)], cwd=root, check=True,
                                         capture_output=True, text=True).stdout.split()
                    self.assertEqual(out[-1], str(len(out) - 1))  # no duplicate left
                    self.assertIn("./sound/ymzadpcmg.c", out)
        for broken in ({"mk": "INCFLAGS += $(NP21_INCFLAGS)\n"},
                       {"shared": common.replace("    $(NP2_PATH)/generic/hostdrv.c", "")},
                       {"shared": common + "SOURCES_C += $(NP2_PATH)/sound/ymzadpcmc.c\n"}):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                tree(root, **broken)
                with self.assertRaises(ValueError):
                    prepare_ndk(root, "np2kai", "baseline")

    def test_citra_and_tic80_cmake_corrections(self):
        from core_build_policy import prepare_cmake
        citra = ("    char err_str[255];\n#if defined(__GLIBC__) && (_GNU_SOURCE || (_POSIX_C_SOURCE < 200112L && "
                 "_XOPEN_SOURCE < 600))\n    const char* str = strerror_r(e, err_str, sizeof(err_str));\n")
        tic = ('if(CMAKE_CXX_COMPILER_ID STREQUAL "Clang")\n'
               'set(CMAKE_C_FLAGS_RELEASE "-O2 -flto ${CMAKE_C_FLAGS_RELEASE}")\n'
               'set(CMAKE_CXX_FLAGS_RELEASE "-O2 -flto ${CMAKE_CXX_FLAGS_RELEASE}")\nendif()\n')
        for profile in ("baseline", "optimized", "optimized-a57"):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "src/common").mkdir(parents=True)
                (root / "src/common/error.cpp").write_text(citra)
                (root / "externals").mkdir()
                (root / "externals/CMakeLists.txt").write_text("    add_subdirectory(soundtouch EXCLUDE_FROM_ALL)\n")
                prepare_cmake(root, "citra", profile)
                text = (root / "src/common/error.cpp").read_text()
                self.assertIn("defined(__BIONIC__) && defined(__USE_GNU) && __ANDROID_API__ >= 23", text)
                (root / "CMakeLists.txt").write_text(tic)
                prepare_cmake(root, "tic80", profile)
                text = (root / "CMakeLists.txt").read_text()
                if profile == "baseline":
                    self.assertEqual(tic, text)
                else:
                    self.assertEqual(2, text.count('"-O2 -flto=thin ${CMAKE_'))
                    self.assertNotIn('-flto ${', text)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "CMakeLists.txt").write_text("project(x)\n")
            with self.assertRaises(ValueError):
                prepare_cmake(root, "tic80", "optimized")

    def test_catalog_matches_app_and_abi_restrictions(self):
        import re
        app = (Path(__file__).resolve().parents[1] / "app/src/main/java/com/ambient/tv/games/GameSystems.kt").read_text()
        ids = set(re.findall(r'(?:GameCore|vitaQuake2)\(\s*"([^"]+)"', app))
        self.assertEqual({c["core"] for c in self.catalog["cores"]}, ids)
        for profile in ("baseline", "optimized", "optimized-a57"):
            jobs = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)["include"]
            self.assertEqual({j["core"] for j in jobs}, ids)
            self.assertFalse(any(j["core"] == "melondsds" and j["abi"] == "x86" for j in jobs))
            self.assertTrue(all(j["abi"] == "arm64-v8a" for j in jobs if j["core"] in {"armsx2", "panda3ds"}))
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False, cores="melondsds", abis="x86")
        job = plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                   cores="melondsds", abis="armeabi-v7a")["include"][0]
        self.assertIn("-DENABLE_JIT=OFF", job["args"])

    def test_experiment(self):
        matrix = plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                      "mgba,snes9x", "arm64-v8a", "o3-thinlto")["include"]
        self.assertEqual(len(matrix), 2)
        self.assertTrue(all(item["cflags"] == "-O3 -flto=thin" for item in matrix))
        self.assertTrue(all(item["ldflags"] == "-flto=thin" for item in matrix))
        self.assertTrue(all(item["artifact"].startswith("candidate-") for item in matrix))

    def test_pr_comparison(self):
        matrix = plan(self.catalog, "pull_request", "refs/pull/1/merge", False,
                      pr_diagnostics_only=True)["include"]
        self.assertLessEqual(len(matrix), 256)
        self.assertEqual({item["core"] for item in matrix if item["profile"] == "core-hotpaths"},
                         {core["core"] for core in self.catalog["cores"] if not core.get("extended")} - {"picodrive", "snes9x2010"})
        self.assertIn(("picodrive", "picodrive-sh2"), {(j["core"], j["profile"]) for j in matrix})
        self.assertIn(("snes9x2010", "snes9x2010-threaded"), {(j["core"], j["profile"]) for j in matrix})
        # The reusable PR workflow builds each public profile in ABI shards.
        public = []
        for profile in ("baseline", "optimized", "optimized-a57"):
            for abi in (["arm64-v8a"] if profile == "optimized-a57" else self.catalog["abis"]):
                public += plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                               abis=abi, profile=profile)["include"]
        for core in self.catalog["cores"]:
            actual = {(item["abi"], item["profile"]) for item in public if item["core"] == core["core"]}
            supported = core.get("abis", self.catalog["abis"])
            expected = {(abi, profile) for abi in supported for profile in ("baseline", "optimized")}
            if "arm64-v8a" in supported:
                expected.add(("arm64-v8a", "optimized-a57"))
            self.assertEqual(actual, expected)
        self.assertEqual({item["profile"] for item in matrix},
                         {"thinlto", "picodrive-sh2", "tune-a57", "o3", "o3-thinlto", "snes9x2010-threaded", "core-hotpaths"})
        self.assertEqual(len({item["artifact"] for item in matrix}), len(matrix))
        self.assertEqual([item["makevars"] for item in matrix if item["profile"] == "picodrive-sh2"], ["use_sh2drc=1"])

    def test_combined_public_profiles(self):
        for profile in ("optimized", "optimized-a57"):
            matrix = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False, profile=profile)["include"]
            abis = self.catalog["abis"] if profile == "optimized" else ["arm64-v8a"]
            self.assertEqual(len(matrix), sum(len(set(c.get("abis", self.catalog["abis"])) & set(abis)) for c in self.catalog["cores"]))
            self.assertEqual({j["abi"] for j in matrix}, set(abis))
            self.assertTrue(all(j["cflags"].startswith("-O3 -flto=thin") and j["ldflags"] == "-flto=thin" for j in matrix))
            self.assertTrue(all(("-mtune=cortex-a57" in j["cflags"]) == (profile == "optimized-a57") for j in matrix))
            self.assertEqual([(j["core"], j["abi"]) for j in matrix if j["makevars"]], [("picodrive", "arm64-v8a")])
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/main", False, abis="x86", profile="optimized-a57")
        log = "clang -O3 -flto=thin -mtune=cortex-a57 -c a.c -o a.o\nclang -shared -flto=thin a.o -o a.so\n"
        self.assertEqual(audit_commands(log, "optimized-a57")["thinlto_compiles"], 1)
        for flag in ("-O3", "-flto=thin", "-mtune=cortex-a57"):
            with self.assertRaises(ValueError):
                audit_commands(log.replace(flag, ""), "optimized-a57")

    def test_mupen_native_offset_helper(self):
        import shutil
        import subprocess
        marker = "ASM_DEFINES_OBJ := $(LOCAL_OBJS_DIR)/$(call get-object-name,$(CORE_DIR)/src/asm_defines/asm_defines.c)"
        generator = "\t\t-f $(CORE_DIR)/tools/gen_asm_defines.awk"
        original = marker + "\n$(ASM_DEFINES_NASM): $(ASM_DEFINES_OBJ)\n" + generator + "\n"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "libretro"
            (root / "jni").mkdir(parents=True)
            amd64 = root.parent / "libretro-common/libco/amd64.c"
            amd64.parent.mkdir(parents=True)
            coroutine = "#include <stdlib.h>\n#include <assert.h>\ntypedef void *cothread_t;\n#define ASM_PREFIX \"\"\nstatic long long co_active_buffer[64];\nstatic cothread_t co_active_handle = 0;\ncothread_t co_active(void) { if (!co_active_handle) co_active_handle = &co_active_buffer; return co_active_handle; }\nstatic void crash(void) { abort(); }\ncothread_t co_create(unsigned int size, void (*entrypoint)(void)) {\n    co_active(); size += 512; size &= ~15;\n    void *h = malloc(size);\n    long long *p = (long long*)((char*)h + size);\n    *--p = (long long)crash; *--p = (long long)entrypoint; *(long long*)h = (long long)p;\n    return h;\n}\nvoid co_delete(cothread_t h) { free(h); }\n__asm__(\n\".intel_syntax noprefix         \\n\"\n\".globl \" ASM_PREFIX \"co_switch              \\n\"\nASM_PREFIX \"co_switch:                     \\n\"\n\"mov rsi, [rip+\" ASM_PREFIX \"co_active_handle]\\n\"\n\"mov [rsi],rsp                  \\n\"\n\"mov [rsi+0x08],rbp             \\n\"\n\"mov [rsi+0x10],rbx             \\n\"\n\"mov [rsi+0x18],r12             \\n\"\n\"mov [rsi+0x20],r13             \\n\"\n\"mov [rsi+0x28],r14             \\n\"\n\"mov [rsi+0x30],r15             \\n\"\n\"mov [rip+\" ASM_PREFIX \"co_active_handle], rdi\\n\"\n\"mov rsp,[rdi]                  \\n\"\n\"mov rbp,[rdi+0x08]             \\n\"\n\"mov rbx,[rdi+0x10]             \\n\"\n\"mov r12,[rdi+0x18]             \\n\"\n\"mov r13,[rdi+0x20]             \\n\"\n\"mov r14,[rdi+0x28]             \\n\"\n\"mov r15,[rdi+0x30]             \\n\"\n\"ret                            \\n\"\n\".att_syntax                    \\n\"\n);\n"
            recipe = root / "jni/Android.mk"
            launcher = root / "jni/ambient-mupen-cc"
            rdp = root.parent / "mupen64plus-video-paraLLEl/rdp.cpp"
            rdp.parent.mkdir()
            rdp_source = ("extern retro_environment_t environ_cb;\n" +
                          "vulkan->set_image(vulkan->handle, &retro_images[index], 0, nullptr, VK_QUEUE_FAMILY_IGNORED);\n" * 2) + ("static uint64_t pending_timeline_value, timeline_value;\n"
                "\t//frontend->wait_for_timeline(pending_timeline_value);\n\t//pending_timeline_value = timeline_value;\n"
                "\ttimeline_value = 0;\n\tpending_timeline_value = 0;\n"
                "\ttimeline_value = frontend->signal_timeline();\n\n"
                "frontend->wait_for_timeline(frontend->signal_timeline());\n"
                "auto image = frontend->scanout(opts);\n"
                "frontend->begin_frame_context();\n")
            for profile in ("baseline", "optimized", "optimized-a57", "thinlto"):
                recipe.write_text(original)
                amd64.write_text(coroutine)
                launcher.unlink(missing_ok=True)
                rdp.write_text(rdp_source)
                prepare_ndk(root, "mupen64plus_next_gles3", profile)
                self.assertEqual(rdp.read_text().count("environ_cb(0x24154u, &proof)"), 2)
                self.assertEqual(rdp.read_text().count("environ_cb(0x24155u, &lease)"), 2)
                if profile == "baseline":
                    self.assertEqual(recipe.read_text(), original)
                    self.assertFalse(launcher.exists())
                    self.assertEqual(amd64.read_text(), coroutine)
                else:
                    self.assertTrue(launcher.is_file())
                    self.assertNotIn("mov rsi, [rip+", amd64.read_text())
                    self.assertNotIn("mov [rip+", amd64.read_text())
                    self.assertIn("ambient_mupen_co_swap(handle, previous)", amd64.read_text())
                    self.assertIn("test -s $(ASM_DEFINES_NASM) && test -s $(ASM_DEFINES_GAS)", recipe.read_text())
            # Real shared-library ThinLTO link and repeated stack switches on x86_64.
            import platform
            if platform.machine() == "x86_64" and shutil.which("clang") and shutil.which("ld.lld"):
                driver = shutil.which("clang")
                library = root / "libco-test.so"
                harness = root / "coroutine-test.c"
                harness.write_text("#include <assert.h>\ntypedef void *cothread_t;\nextern cothread_t co_active(void), co_create(unsigned, void (*)(void));\nextern void co_switch(cothread_t), co_delete(cothread_t);\nstatic cothread_t main_co, child_co;\nstatic int phase;\nstatic void child(void) {\n    for (int i = 0; i < 10000; ++i) {\n        assert(co_active() == child_co); ++phase; co_switch(main_co);\n    }\n    __builtin_trap();\n}\nint main(void) {\n    main_co = co_active(); child_co = co_create(65536, child);\n    for (int i = 0; i < 10000; ++i) {\n        co_switch(child_co); assert(co_active() == main_co); assert(phase == i + 1);\n    }\n    co_delete(child_co);\n}\n")
                subprocess.run([driver, "-O3", "-flto=thin", "-fPIC", "-shared", "-fuse-ld=lld",
                                "-Wl,--no-undefined", str(amd64), "-o", str(library)], check=True)
                executable = root / "coroutine-test"
                subprocess.run([driver, "-O3", "-flto=thin", "-fuse-ld=lld", str(harness),
                                str(library), "-Wl,-rpath," + str(root), "-o", str(executable)], check=True)
                subprocess.run([str(executable)], check=True, timeout=10)
            recipe.write_text("changed")
            rdp.write_text(rdp_source)
            with self.assertRaises(ValueError):
                prepare_ndk(root, "mupen64plus_next_gles3", "optimized")
            # Exercise the actual generated launcher with an argument recorder
            # even on a host without Clang, including response-file detection.
            driver = root / "clang"
            driver.write_text("#!/usr/bin/env python3\nimport json,sys\nprint(json.dumps(sys.argv[1:]))\n")
            driver.chmod(0o755)
            offset = root / "mupen64plus-core/src/asm_defines/asm_defines.c"
            offset.parent.mkdir(parents=True)
            offset.write_text('const char offset[] = "@ASM_DEFINE offsetof_struct_test 0x12345678";\n')
            other = root / "other/asm_defines.c"
            other.parent.mkdir()
            other.write_text("int f(void) { return 42; }\n")
            flags = ["--target=aarch64-linux-android21", "-O3", "-flto=thin", "-mtune=cortex-a57"]
            response = root / "flags.rsp"
            response.write_text(" ".join(flags + ["-c", str(offset), "-o", str(root / "response.o")]))
            with patch.dict("os.environ", {"CORE_CCACHE": ""}):
                for args, expected in ((flags + ["-c", str(offset), "-o", "offset.o"], True),
                                       (flags + ["-c", str(other), "-o", "other.o"], False),
                                       (["@" + str(response)], True),
                                       (["-shared", "-flto=thin", "offset.o", "other.o"], False)):
                    output = subprocess.check_output([str(launcher), str(driver), *args], text=True)
                    executed = json.loads(output.splitlines()[-1])
                    self.assertEqual(executed, args + (["-fno-lto"] if expected else []))
                clang = shutil.which("clang")
                if clang:
                    for src, name, magic in ((offset, "offset.o", b"\x7fELF"), (other, "other.o", b"BC\xc0\xde")):
                        obj = root / name
                        subprocess.run([str(launcher), clang, *flags, "-c", str(src), "-o", str(obj)], check=True)
                        self.assertTrue(obj.read_bytes().startswith(magic))
                    subprocess.run([str(launcher), clang, "@" + str(response)], check=True)
                    for name in ("offset.o", "response.o"):
                        self.assertIn(b"@ASM_DEFINE offsetof_struct_test 0x12345678", (root / name).read_bytes())
        for profile in ("optimized", "optimized-a57"):
            flags = "-O3 -flto=thin" + (" -mtune=cortex-a57" if profile == "optimized-a57" else "")
            helper = f"clang {flags} -fno-lto -c src/mupen64plus-core/src/asm_defines/asm_defines.c -o offsets.o\n"
            dyn = f"clang {flags} -DNEW_DYNAREC=4 -DDYNAREC -DHAVE_PARALLEL_RDP -c new_dynarec/new_dynarec.c -o dyn.o\n"
            rsp = f"clang++ {flags} -DHAVE_PARALLEL_RSP -c parallel.cpp -o rsp.o\n"
            link = "clang++ -shared -flto=thin offsets.o dyn.o rsp.o -o libretro.so\n"
            log = helper + dyn + rsp + link
            result = audit_commands(log, profile, core="mupen64plus_next_gles3", abi="arm64-v8a")
            self.assertEqual(result["native_offset_helpers"], 1)
            self.assertEqual(result["thinlto_compiles"], 2)
            for bad in (log.replace("-fno-lto ", ""), log.replace(" -DNEW_DYNAREC", " -fno-lto -DNEW_DYNAREC"),
                        log.replace("src/mupen64plus-core/src/asm_defines/asm_defines.c", "src/other/asm_defines.c")):
                with self.assertRaises(ValueError):
                    audit_commands(bad, profile, core="mupen64plus_next_gles3", abi="arm64-v8a")

    def test_auto_experimental_full_catalogs(self):
        for profile in ("optimized", "optimized-a57"):
            automatic = plan(self.catalog, "push", "refs/heads/main", False, profile=profile)
            manual = plan(self.catalog, "workflow_dispatch", "refs/heads/main", False, profile=profile)
            self.assertEqual(automatic, manual)
            for ref, cores in (("refs/heads/feature", ""), ("refs/heads/main", "mgba")):
                with self.assertRaises(ValueError):
                    plan(self.catalog, "push", ref, False, cores=cores, profile=profile)
        with self.assertRaises(ValueError):
            plan(self.catalog, "push", "refs/heads/main", False, profile="o3")

    def test_mupen_yasm_linked_objects(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for abi, variant, stub, fmt in (("x86", "1", "x86/linkage_x86", "elf32"),
                                             ("x86_64", "2", "x64/linkage_x64", "elf64")):
                with self.subTest(abi=abi):
                    source = "new_dynarec/" + stub + ".asm"
                    asm = f"/usr/bin/ccache /ndk/bin/yasm -I/root/include -f {fmt} {source} -o stub.o\n"
                    compile = f"clang -O3 -flto=thin -DNEW_DYNAREC={variant} -DDYNAREC -c new_dynarec/new_dynarec.c -o dyn.o\n"
                    (root / "linker.list").write_text("dyn.o stub.o")
                    link = "clang++ -flto=thin -shared @linker.list -o libretro.so\n"
                    log = asm + compile + link
                    commands, graph = target_commands(log, root, root, root / "libretro.so")
                    self.assertEqual(graph["unresolved_local_inputs"], [])
                    self.assertEqual(graph["linked_compile_commands"], 2)
                    result = audit_commands(log, "optimized", core="mupen64plus_next_gles3", abi=abi, scoped_commands=commands)
                    self.assertEqual(result["compile_commands"], 1)
                    self.assertTrue(result["acceleration"]["native_stub"])
                    for bad in (compile + link, "warning: " + asm + compile + link, log.replace(fmt, "bin")):
                        _, missing = target_commands(bad, root, root, root / "libretro.so")
                        self.assertEqual(missing["unresolved_local_inputs"], ["stub.o"])
                    (root / "linker.list").write_text("dyn.o")
                    commands, _ = target_commands(log, root, root, root / "libretro.so")
                    with self.assertRaises(ValueError):
                        audit_commands(log, "optimized", core="mupen64plus_next_gles3", abi=abi, scoped_commands=commands)

    def test_full_paired_comparisons(self):
        for comparison, profiles in (("baseline-thinlto", ("baseline", "thinlto")),
                                     ("o3-o3-thinlto", ("o3", "o3-thinlto"))):
            # The expanded catalog exceeds the Actions limit for a paired
            # all-ABI build. Pair per ABI without changing the coverage.
            matrix = [job for abi in self.catalog["abis"]
                      for job in plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                                      abis=abi, comparison=comparison)["include"]]
            expected = {(core["core"], abi, profile) for core in self.catalog["cores"]
                        for abi in core.get("abis", self.catalog["abis"]) for profile in profiles}
            actual = {(item["core"], item["abi"], item["profile"]) for item in matrix}
            self.assertEqual(actual, expected)
            self.assertEqual(len(matrix), len(expected))
            self.assertEqual(len({item["artifact"] for item in matrix}), len(matrix))
            with self.assertRaises(ValueError):
                plan(self.catalog, "workflow_dispatch", "refs/heads/main", True, comparison=comparison)
            with self.assertRaises(ValueError):
                plan(self.catalog, "pull_request", "refs/pull/1/merge", False, comparison=comparison)

    def test_narrow_candidates(self):
        candidate = plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                         profile="picodrive-sh2")["include"]
        self.assertEqual(len(candidate), 1)
        self.assertEqual((candidate[0]["core"], candidate[0]["abi"], candidate[0]["makevars"]),
                         ("picodrive", "arm64-v8a", "use_sh2drc=1"))
        for core, abi, profile in [("mgba", "arm64-v8a", "picodrive-sh2"),
                                    ("picodrive", "armeabi-v7a", "picodrive-sh2"),
                                    ("snes9x", "x86_64", "tune-a57")]:
            with self.assertRaises(ValueError):
                plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False, core, abi, profile)
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/main", True, profile="picodrive-sh2")
        log = "clang -O2 -mtune=cortex-a57 -c a.c -o a.o\nclang -shared a.o -o a.so\n"
        self.assertEqual(audit_commands(log, "tune-a57")["cortex_a57_compiles"], 1)
        with self.assertRaises(ValueError):
            audit_commands(log.replace("-mtune=cortex-a57", "-mtune=generic"), "tune-a57")

    def test_acceleration_evidence_and_effective_defines(self):
        commands = list(compiler_commands("clang -DHAVE_DYNAREC -DMMAP_JIT_CACHE -c src/cpu_threaded.c -o a.o\n"
                                         "clang -c src/arm/arm64_stub.S -o b.o\n"))
        self.assertEqual(audit_acceleration(commands, "gpsp", "arm64-v8a", "baseline"),
                         {"dynarec": True, "native_stub": True})
        with self.assertRaises(ValueError):
            audit_acceleration(commands[:1], "gpsp", "arm64-v8a", "baseline")
        with self.assertRaises(ValueError):
            audit_acceleration([["-DHAVE_DYNAREC", "-DMMAP_JIT_CACHE", "-UHAVE_DYNAREC", "-c", "cpu_threaded.c"],
                                commands[1]], "gpsp", "arm64-v8a", "baseline")
        self.assertEqual(defines(["-D", "A=4", "-UB", "-D", "B=0", "-UA"]), {"B": "0"})
        pico = [["-c", "src/"+source] for source, _ in
                requirements("picodrive", "arm64-v8a", "baseline").values()]
        self.assertFalse(audit_acceleration(pico, "picodrive", "arm64-v8a", "baseline")["sh2_dynarec"])
        with self.assertRaises(ValueError):
            audit_acceleration(pico, "picodrive", "arm64-v8a", "picodrive-sh2")
        self.assertTrue(audit_acceleration(pico+[["-DDRC_SH2", "-c", "src/cpu/sh2/compiler.c"]],
                                          "picodrive", "arm64-v8a", "picodrive-sh2")["sh2_dynarec"])

    def test_pcsx_arm64_requires_neon_assembly(self):
        log = (
            "clang -DUSE_ASYNC_GPU -c src/plugins/gpulib/gpu_async.c -o gpu.o\n"
            "clang -DUSE_ASYNC_CDROM -c src/libpcsxcore/cdrom-async.c -o cd.o\n"
            "clang -DNDRC_THREAD -c src/libpcsxcore/new_dynarec/new_dynarec.c -o drc.o\n"
            "clang -c src/libpcsxcore/new_dynarec/linkage_arm64.S -o linkage.o\n"
            "clang -c src/jni/../plugins/gpu_neon/psx_gpu/psx_gpu_arm64_neon.S -o neon.o\n"
        )
        commands = list(compiler_commands(log))
        old_commands = list(compiler_commands(log.replace("psx_gpu_arm64_neon.S", "psx_gpu_simd.c")))
        for profile in ("baseline", "optimized", "optimized-a57"):
            with self.subTest(profile=profile):
                self.assertTrue(audit_acceleration(commands, "pcsx_rearmed", "arm64-v8a", profile)["gpu_acceleration"])
                with self.assertRaisesRegex(ValueError, "gpu_acceleration"):
                    audit_acceleration(old_commands, "pcsx_rearmed", "arm64-v8a", profile)

    def test_compile_source_ignores_non_source_operands(self):
        cases = [
            (["-c", "-include", "forced.c", "src/core.cpp", "-o", "out.o"], "src/core.cpp"),
            (["-include", "forced.c", "src/core.cpp", "-c", "-MF", "deps.c", "-MT", "target.c"], "src/core.cpp"),
            (["-c", "-I", "include.c", "-imacros", "macros.c", "-Xclang", "forwarded.c", "actual.S"], "actual.S"),
            (["-c", "-include", "forced.c", "actual.txt"], None),
            (["-c", "a.c", "b.c"], None),
            (["-c", "foo.c", "-o"], None),
            (["-c", "--", "-name.c"], "-name.c"),
            (["-c", "asm.asm", "-f", "elf64", "-o", "asm.o", "asm.asm"], "asm.asm"),
            (["-c", "src\\cpu.c"], "src/cpu.c"),
            (["-shared", "a.c"], None),
            (["-c", "src/a.c", "-D", "NAME=other.c", "-o", "output.c"], "src/a.c"),
        ]
        for args, expected in cases:
            with self.subTest(args=args):
                self.assertEqual(compile_source(args), expected)

    def test_compile_source_requires_real_object_action(self):
        for action in ("-E", "-S", "-M", "-MM", "-fsyntax-only", "-###",
                       "--analyze", "-analyze", "-emit-ast", "-rewrite-objc",
                       "-extract-api", "--help", "--version"):
            for args in ([action, "-c", "core.c"], ["-c", "core.c", action]):
                with self.subTest(args=args):
                    self.assertIsNone(compile_source(args))
        for option in ("-o", "-include", "-Xclang", "-Xassembler", "-Xlinker",
                       "-Xpreprocessor", "-Xanalyzer", "-mllvm", "-D", "-U"):
            with self.subTest(option=option):
                self.assertIsNone(compile_source([option, "-c", "core.c"]))
        self.assertIsNone(compile_source(["--", "-c", "core.c"]))
        for args in (["-c", "core.c", "-MD", "-MF", "core.d"],
                     ["-c", "core.c", "-MMD", "-MP"],
                     ["-c", "core.c", "-o", "-S"],
                     ["-c", "core.c", "-D", "-E"],
                     ["-c", "--", "-S", "core.c"]):
            with self.subTest(args=args):
                self.assertEqual(compile_source(args), "core.c")
        log = ("clang -DHAVE_DYNAREC -DMMAP_JIT_CACHE -E -c cpu_threaded.c\n"
               "clang -c arm/arm64_stub.S -o b.o\n")
        with self.assertRaisesRegex(ValueError, "missing compiled acceleration evidence"):
            audit_acceleration(list(compiler_commands(log)), "gpsp", "arm64-v8a", "baseline")

    def test_acceleration_macros_ignore_driver_operands(self):
        for option in ("-o", "-include", "-imacros", "-MF", "-MT", "-Xlinker",
                       "-Xassembler", "-mllvm"):
            with self.subTest(option=option):
                self.assertEqual(defines([option, "-DFAKE=1"]), {})
                self.assertEqual(defines(["-DREAL=1", option, "-UREAL"]), {"REAL": "1"})
        self.assertEqual(defines(["-DREAL=1", "--", "-UREAL", "-DFAKE"]), {"REAL": "1"})
        self.assertEqual(defines(["-DREAL=1", "-Xclang", "-UREAL"]), {})
        self.assertEqual(defines(["-DREAL=1", "-Xpreprocessor", "-U", "-Xpreprocessor", "REAL"]), {})
        self.assertEqual(defines(["-DREAL=1", "-Wp,-UREAL"]), {})
        self.assertEqual(defines(["-D", "REAL=1", "-U", "REAL", "-DREAL=2"]), {"REAL": "2"})
        log = ("clang -c cpu_threaded.c -DHAVE_DYNAREC -o -DMMAP_JIT_CACHE\n"
               "clang -c arm/arm64_stub.S -o b.o\n")
        with self.assertRaisesRegex(ValueError, "missing compiled acceleration evidence"):
            audit_acceleration(list(compiler_commands(log)), "gpsp", "arm64-v8a", "baseline")

    def test_response_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "compile.rsp").write_text("-DHAVE_DYNAREC -DMMAP_JIT_CACHE -c src/cpu_threaded.c -o a.o")
            commands = list(compiler_commands("clang @compile.rsp\nclang -c src/arm/arm64_stub.S",
                                              root, root, strict=True))
            self.assertTrue(audit_acceleration(commands, "gpsp", "arm64-v8a", "baseline")["dynarec"])
            with self.assertRaises(ValueError):
                list(compiler_commands("clang @../outside.rsp", root, root, strict=True))

    def test_response_file_aggregate_limits_and_cycles(self):
        import core_acceleration_audit as audit
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "leaf.rsp").write_text("x 'two words' #literal")
            (root / "nested.rsp").write_text("@leaf.rsp -c @leaf.rsp")
            expected = ["x", "two words", "#literal", "-c", "x", "two words", "#literal"]
            self.assertEqual(audit.expand_response(["@nested.rsp"], root, root), expected)
            with patch.object(audit, "RESPONSE_TOTAL_LIMIT", 44):
                self.assertEqual(audit.expand_response(["@leaf.rsp"] * 2, root, root),
                                 expected[:3] * 2)
                with self.assertRaisesRegex(ValueError, "byte budget"):
                    audit.expand_response(["@leaf.rsp"] * 3, root, root)
            with patch.object(audit, "RESPONSE_FILE_LIMIT", 20):
                with self.assertRaisesRegex(ValueError, "byte budget"):
                    audit.expand_response(["@leaf.rsp"], root, root)
            with patch.object(audit, "RESPONSE_TOKEN_LIMIT", 8):
                self.assertEqual(audit.expand_response(["@leaf.rsp"] * 2, root, root),
                                 expected[:3] * 2)
                with self.assertRaisesRegex(ValueError, "argument count"):
                    audit.expand_response(["@leaf.rsp"] * 3, root, root)
            (root / "a.rsp").write_text("@b.rsp")
            (root / "b.rsp").write_text("@a.rsp")
            with self.assertRaisesRegex(ValueError, "cycle"):
                audit.expand_response(["@a.rsp"], root, root)
            (root / "empty.rsp").write_text("")
            with patch.object(audit, "RESPONSE_TOKEN_LIMIT", 4):
                self.assertEqual(audit.expand_response(["@empty.rsp"] * 4, root, root), [])
                with self.assertRaisesRegex(ValueError, "argument count"):
                    audit.expand_response(["@empty.rsp"] * 5, root, root)
            with patch.object(audit, "RESPONSE_REFERENCE_LIMIT", 4):
                self.assertEqual(audit.expand_response(["@empty.rsp"] * 4, root, root), [])
                with self.assertRaisesRegex(ValueError, "reference count"):
                    audit.expand_response(["@empty.rsp"] * 5, root, root)
            (root / "crlf.rsp").write_bytes(b"'a\r\nb'\r\n-c")
            self.assertEqual(audit.expand_response(["@crlf.rsp"], root, root), ["a\nb", "-c"])

    def test_compiler_log_diagnostics_do_not_trip_strict_parser(self):
        # Clang diagnostics can quote source text containing a tool path. That is
        # not a compiler invocation and must not fail an otherwise valid audit.
        diagnostic = ('2026-11-26T16:49:47.2705010Z   115 | '
                      '{ "AXP/usr/local/ndk/bin/clang --target=armv7-none-linux-android29')
        self.assertEqual(list(compiler_commands(diagnostic, strict=True)), [])
        malformed = '2026-11-26T16:49:47.2705010Z /ndk/bin/clang "unterminated'
        with self.assertRaisesRegex(ValueError, "Malformed compiler command"):
            list(compiler_commands(malformed, strict=True))

    def test_nested_ccache_link_evidence(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            nested = root / "build"
            nested.mkdir()
            log = ("cd build && ccache /usr/bin/ccache /ndk/bin/clang++ -O3 -c ../src/a.cpp -o a.o\n"
                   "cd build && /usr/bin/ccache /usr/bin/ccache /ndk/bin/clang -O3 -c ../src/b.c -o b.o\n"
                   "cd build && /ndk/bin/clang++ -shared a.o b.o -o libretro.so\n")
            commands, graph = target_commands(log, root, root, nested / "libretro.so",
                                               ("a.cpp", "b.c"))
            self.assertEqual(graph["unresolved_local_inputs"], [])
            self.assertEqual(graph["linked_compile_commands"], 2)
            self.assertEqual(len(commands), 3)

    def test_external_archive_contract(self):
        from core_build_policy import external_archive_evidence
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            relative = "src/.deps/lib/libzstd.a"
            path = root / relative
            path.parent.mkdir(parents=True)
            obj = bytearray(64)
            obj[:7] = b"\x7fELF" + bytes((2, 1, 1))
            struct.pack_into("<HHI", obj, 16, 1, 183, 1)
            header = b"member.o/       " + b"0           " + b"0     " + b"0     " + b"644     " + b"64        " + bytes((96, 10))
            self.assertEqual(len(header), 60)
            path.write_bytes(b"!<arch>\n" + header + obj)
            missing, proof = external_archive_evidence(root, "armsx2", "arm64-v8a", [relative, "unknown.a"])
            self.assertEqual(missing, ["unknown.a"])
            self.assertEqual(proof[relative]["elf_members"], 1)
            self.assertFalse(proof[relative]["compiler_flags_verified"])
            self.assertEqual(len(proof[relative]["sha256"]), 64)
            self.assertEqual(external_archive_evidence(root, "cemu", "arm64-v8a", [relative]), ([relative], {}))
            struct.pack_into("<H", obj, 18, 62)
            path.write_bytes(b"!<arch>\n" + header + obj)
            with self.assertRaises(ValueError):
                external_archive_evidence(root, "armsx2", "arm64-v8a", [relative])

    def test_dolphin_and_ppsspp_explicit_optimization(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            mbed = root / "Externals/mbedtls/CMakeLists.txt"
            mbed.parent.mkdir(parents=True)
            mbed.write_text('set(CMAKE_C_FLAGS_RELEASE     "-O2")\n' * 2)
            prepare_cmake(root, "dolphin", "optimized")
            self.assertEqual(mbed.read_text().count("-O3 -DNDEBUG"), 2)
            source = root / "Common/Input/InputState.cpp"
            source.parent.mkdir(parents=True)
            source.write_text("#include <cstdio>\n")
            decoder = root / "GPU/Common/TextureDecoder.cpp"
            decoder.parent.mkdir(parents=True)
            decoder.write_text(r'"QuickTexHashNEON_next:\n"' + "\n" +
                               r'"blo QuickTexHashNEON_next\n"' + "\n")
            cmake = root / "CMakeLists.txt"
            cmake.write_text("\n".join(f'target_compile_options({target} PRIVATE "-O2")'
                                       for target in ("udis86", "cityhash", "zlib")))
            presentation = root / "libretro/LibretroVulkanPresentation.cpp"
            presentation.parent.mkdir(parents=True)
            # Keep the actual pinned allocation/acquire/retirement anchors in this fixture.
            presentation.write_text("#include \"libretro/LibretroVulkanPresentation.h\"\n\n#include \"Common/GPU/Vulkan/VulkanContext.h\"\n\nusing namespace PPSSPP_VK;\n\nLibretroVulkanPresentation::LibretroVulkanPresentation(retro_hw_render_interface_vulkan *vulkan, VkFormat format, VkExtent2D extent)\n\t: vulkan_(vulkan), format_(format), extent_(extent), requestedExtent_(PackExtent(extent)) {\n}\n\nuint32_t LibretroVulkanPresentation::ImageCountFromMask(uint32_t mask) {\n\tuint32_t count = 0;\n\twhile (mask) {\n\t\tcount++;\n\t\tmask >>= 1;\n\t}\n\treturn count;\n}\n\nbool LibretroVulkanPresentation::IsValidImageIndex(uint32_t imageIndex) const {\n\treturn imageIndex < images_.size() && imageIndex < 32 && (syncIndexMask_ & (1u << imageIndex)) != 0;\n}\n\nbool LibretroVulkanPresentation::Create(VulkanContext *context) {\n\tdedicatedAllocation_ = context->Extensions().KHR_dedicated_allocation;\n\n\tsyncIndexMask_ = vulkan_->get_sync_index_mask(vulkan_->handle);\n\tuint32_t count = ImageCountFromMask(syncIndexMask_);\n\tauto fail = [this, context]() {\n\t\tDestroy(context);\n\t\treturn false;\n\t};\n\n\tVkDevice device = context->GetDevice();\n\timages_.resize(count);\n\tfor (uint32_t i = 0; i < count; i++) {\n\t\tImage &img = images_[i];\n\n\t\tVkImageCreateInfo info{ VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO };\n\t\tinfo.flags = VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;\n\t\tinfo.imageType = VK_IMAGE_TYPE_2D;\n\t\tinfo.format = format_;\n\t\tinfo.extent = { extent_.width, extent_.height, 1 };\n\t\tinfo.mipLevels = 1;\n\t\tinfo.arrayLayers = 1;\n\t\tinfo.samples = VK_SAMPLE_COUNT_1_BIT;\n\t\tinfo.tiling = VK_IMAGE_TILING_OPTIMAL;\n\t\tinfo.usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;\n\t\tinfo.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;\n\t\tif (vkCreateImage(device, &info, nullptr, &img.image) != VK_SUCCESS) {\n\t\t\treturn fail();\n\t\t}\n\n\t\tVkMemoryRequirements memreq;\n\t\tvkGetImageMemoryRequirements(device, img.image, &memreq);\n\n\t\tVkMemoryAllocateInfo alloc{ VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO };\n\t\talloc.allocationSize = memreq.size;\n\n\t\tVkMemoryDedicatedAllocateInfoKHR dedicated{ VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO_KHR };\n\t\tif (dedicatedAllocation_) {\n\t\t\talloc.pNext = &dedicated;\n\t\t\tdedicated.image = img.image;\n\t\t}\n\n\t\tif (!context->MemoryTypeFromProperties(memreq.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, &alloc.memoryTypeIndex)) {\n\t\t\treturn fail();\n\t\t}\n\t\tif (vkAllocateMemory(device, &alloc, nullptr, &img.memory) != VK_SUCCESS) {\n\t\t\treturn fail();\n\t\t}\n\t\tif (vkBindImageMemory(device, img.image, img.memory, 0) != VK_SUCCESS) {\n\t\t\treturn fail();\n\t\t}\n\n\t\timg.retroImage.create_info.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;\n\t\timg.retroImage.create_info.image = img.image;\n\t\timg.retroImage.create_info.viewType = VK_IMAGE_VIEW_TYPE_2D;\n\t\timg.retroImage.create_info.format = format_;\n\t\timg.retroImage.create_info.components = { VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY, VK_COMPONENT_SWIZZLE_IDENTITY };\n\t\timg.retroImage.create_info.subresourceRange.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;\n\t\timg.retroImage.create_info.subresourceRange.layerCount = 1;\n\t\timg.retroImage.create_info.subresourceRange.levelCount = 1;\n\t\tif (vkCreateImageView(device, &img.retroImage.create_info, nullptr, &img.retroImage.image_view) != VK_SUCCESS) {\n\t\t\treturn fail();\n\t\t}\n\t\timg.retroImage.image_layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;\n\t}\n\n\treturn true;\n}\n\nvoid LibretroVulkanPresentation::Destroy(VulkanContext *context) {\n\tVkDevice device = context->GetDevice();\n\tfor (Image &img : images_) {\n\t\tif (img.retroImage.image_view) {\n\t\t\tvkDestroyImageView(device, img.retroImage.image_view, nullptr);\n\t\t}\n\t\tif (img.image) {\n\t\t\tvkDestroyImage(device, img.image, nullptr);\n\t\t}\n\t\tif (img.memory) {\n\t\t\tvkFreeMemory(device, img.memory, nullptr);\n\t\t}\n\t}\n\timages_.clear();\n\tsyncIndexMask_ = 0;\n\tstd::lock_guard<std::mutex> lock(mutex_);\n\tpresentPending_ = false;\n\tcondVar_.notify_all();\n}\n\nbool LibretroVulkanPresentation::NeedsRecreate() const {\n\treturn vulkan_->get_sync_index_mask(vulkan_->handle) != syncIndexMask_ || requestedExtent_ != PackExtent(extent_);\n}\n\nbool LibretroVulkanPresentation::Recreate(VulkanContext *context) {\n\tDestroy(context);\n\tconst uint32_t requested = requestedExtent_;\n\textent_ = { requested >> 16, requested & 0xFFFF };\n\treturn Create(context);\n}\n\nVkResult LibretroVulkanPresentation::AcquireNextImage(VulkanContext *vulkan, VkSemaphore signalSemaphore, uint32_t *imageIndex) {\n\t// Unlike a real swapchain, RetroArch doesn't signal signalSemaphore for us here - PrepareSubmit()\n\t// strips any wait on it before the real vkQueueSubmit, matching the old hack's behavior.\n\tif (vulkan_->get_sync_index_mask(vulkan_->handle) != syncIndexMask_) {\n\t\treturn VK_ERROR_OUT_OF_DATE_KHR;\n\t}\n\tvulkan_->wait_sync_index(vulkan_->handle);\n\t*imageIndex = vulkan_->get_sync_index(vulkan_->handle);\n\tif (!IsValidImageIndex(*imageIndex)) {\n\t\treturn VK_ERROR_OUT_OF_DATE_KHR;\n\t}\n\treturn VK_SUCCESS;\n}\n\nVkResult LibretroVulkanPresentation::QueuePresent(VulkanContext *vulkan, VkQueue queue, uint32_t imageIndex, VkSemaphore waitSemaphore) {\n\tif (vulkan_->get_sync_index_mask(vulkan_->handle) != syncIndexMask_ || !IsValidImageIndex(imageIndex)) {\n\t\treturn VK_ERROR_OUT_OF_DATE_KHR;\n\t}\n\tstd::unique_lock<std::mutex> lock(mutex_);\n\tvulkan_->set_image(vulkan_->handle, &images_[imageIndex].retroImage, 0, nullptr, vulkan_->queue_index);\n\treturn VK_SUCCESS;\n}\n\nvoid LibretroVulkanPresentation::BeginPresent() {\n\tstd::lock_guard<std::mutex> lock(mutex_);\n\tpresentPending_ = true;\n}\n\nvoid LibretroVulkanPresentation::EndPresent() {\n\tstd::lock_guard<std::mutex> lock(mutex_);\n\tpresentPending_ = false;\n\tcondVar_.notify_all();\n}\n\nvoid LibretroVulkanPresentation::LockQueue() {\n\tvulkan_->lock_queue(vulkan_->handle);\n}\n\nvoid LibretroVulkanPresentation::UnlockQueue() {\n\tvulkan_->unlock_queue(vulkan_->handle);\n}\n\nvoid LibretroVulkanPresentation::PrepareSubmit(VkSubmitInfo &submitInfo) {\n\tsubmitInfo.waitSemaphoreCount = 0;\n\tsubmitInfo.pWaitSemaphores = nullptr;\n\tsubmitInfo.signalSemaphoreCount = 0;\n\tsubmitInfo.pSignalSemaphores = nullptr;\n}\n\nvoid LibretroVulkanPresentation::WaitForPresentation() {\n\tstd::unique_lock<std::mutex> lock(mutex_);\n\tcondVar_.wait(lock, [this] { return !presentPending_; });\n}\n")
            presentation.with_suffix(".h").write_text("#pragma once\n\n#include <atomic>\n#include <vector>\n#include <mutex>\n#include <condition_variable>\n\n// Must come before <libretro_vulkan.h>: this is what defines VK_USE_PLATFORM_WIN32_KHR (etc.) before\n// the first inclusion of ext/vulkan/vulkan.h - since that header is include-guarded, whichever include\n// reaches it first determines whether the platform-specific declarations (e.g.\n// PFN_vkCreateWin32SurfaceKHR) exist for the rest of this translation unit.\n#include \"Common/GPU/Vulkan/VulkanPresentation.h\"\n\n#define VK_NO_PROTOTYPES\n#include <libretro_vulkan.h>\n\n// Implements VulkanContext's pluggable presentation backend (see VulkanPresentation.h) against\n// libretro's retro_hw_render_interface_vulkan: instead of a real VK_KHR_swapchain (which doesn't exist in\n// this model - RetroArch owns the real presentation surface itself), PPSSPP renders into its own rotating\n// set of VkImages, sized to match RetroArch's sync index mask, and hands each finished frame back via\n// set_image() rather than vkQueuePresentKHR.\nclass LibretroVulkanPresentation : public VulkanPresentation {\npublic:\n\t// vulkan must remain valid for the lifetime of this object - it's owned by RetroArch, not us.\n\tLibretroVulkanPresentation(retro_hw_render_interface_vulkan *vulkan, VkFormat format, VkExtent2D extent);\n\n\tbool Create(VulkanContext *context);\n\tvoid Destroy(VulkanContext *context) override;\n\tbool NeedsRecreate() const override;\n\tbool Recreate(VulkanContext *context) override;\n\n\tVkResult AcquireNextImage(VulkanContext *vulkan, VkSemaphore signalSemaphore, uint32_t *imageIndex) override;\n\tVkResult QueuePresent(VulkanContext *vulkan, VkQueue queue, uint32_t imageIndex, VkSemaphore waitSemaphore) override;\n\tvoid BeginPresent() override;\n\tvoid EndPresent() override;\n\n\tuint32_t GetImageCount() const override { return (uint32_t)images_.size(); }\n\tVkImage GetImage(uint32_t index) const override { return images_[index].image; }\n\tVkExtent2D GetExtent() const override { return extent_; }\n\tVkFormat GetFormat() const override { return format_; }\n\n\tVkImageLayout GetPresentLayout() const override { return VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL; }\n\n\tvoid LockQueue() override;\n\tvoid UnlockQueue() override;\n\t// RetroArch's shared VkQueue model doesn't let semaphores cross the frontend/core boundary\n\t// meaningfully - strip them before the real vkQueueSubmit.\n\tvoid PrepareSubmit(VkSubmitInfo &submitInfo) override;\n\n\t// Called from LibretroVulkanContext::SwapBuffers(), mirroring the old free-function\n\t// vk_libretro_wait_for_presentation().\n\tvoid WaitForPresentation();\n\n\t// RetroArch samples the whole image, whatever frame size we report, so the images have to be the\n\t// frame's size. They're recreated at the start of a later frame.\n\tvoid RequestExtent(VkExtent2D extent) {\n\t\trequestedExtent_ = PackExtent(extent);\n\t}\n\nprivate:\n\tstruct Image {\n\t\tVkImage image = VK_NULL_HANDLE;\n\t\tVkDeviceMemory memory = VK_NULL_HANDLE;\n\t\tretro_vulkan_image retroImage{};\n\t};\n\n\tretro_hw_render_interface_vulkan *vulkan_;\n\tVkFormat format_;\n\tVkExtent2D extent_;\n\tstd::atomic<uint32_t> requestedExtent_;\n\tbool dedicatedAllocation_ = false;\n\tuint32_t syncIndexMask_ = 0;\n\n\tstd::vector<Image> images_;\n\n\tstd::mutex mutex_;\n\tstd::condition_variable condVar_;\n\tbool presentPending_ = false;\n\n\tstatic uint32_t PackExtent(VkExtent2D extent) { return (extent.width << 16) | extent.height; }\n\tstatic uint32_t ImageCountFromMask(uint32_t mask);\n\tbool IsValidImageIndex(uint32_t imageIndex) const;\n};\n")
            prepare_cmake(root, "ppsspp", "optimized-a57")
            self.assertIn("0x24154u", presentation.read_text())
            self.assertIn("0x24155u", presentation.read_text())
            self.assertIn("0x24156u", presentation.read_text())
            self.assertIn("images_[*imageIndex]->refs.load", presentation.read_text())
            self.assertIn("Image::Release(img)", presentation.read_text())
            self.assertIn("std::vector<Image*>", presentation.with_suffix(".h").read_text())
            self.assertLess(presentation.read_text().index("vulkan_->set_image("),
                            presentation.read_text().index("Libretro::environ_cb(0x24154u"))
            from core_hotpath_patches import patched_sources
            self.assertIn("libretro/LibretroVulkanPresentation.cpp",
                          patched_sources("ppsspp", "arm64-v8a", "baseline"))
            self.assertIn("#include <cstdlib>", source.read_text())
            self.assertEqual(decoder.read_text(), r'"1:\n"' + "\n" +
                             r'"blo 1b\n"' + "\n")
            self.assertEqual(cmake.read_text().count('"-O3"'), 3)

    def test_command_boundaries_and_working_directory(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            nested = root / "nested"
            nested.mkdir()
            (nested / "flags.rsp").write_text("-O3 -c test.c -o test.o")
            log = ("warning: clang -c diagnostic.c -o diagnostic.o\n"
                   "cd nested && /ndk/bin/clang @flags.rsp && echo @not-a-response-file\n"
                   "[12/20] : && clang -shared test.o -o test.so && :\n")
            commands = list(compiler_commands(log, root, root, strict=True))
            self.assertEqual(commands, [
                ["-O3", "-c", "test.c", "-o", "test.o"],
                ["-shared", "test.o", "-o", "test.so"],
            ])

    def test_fail_closed_publish(self):
        for ref, cores, abis, profile in [
            ("refs/heads/feature", "", "", "baseline"),
            ("refs/heads/main", "mgba", "", "baseline"),
            ("refs/heads/main", "", "arm64-v8a", "baseline"),
            ("refs/heads/main", "", "", "thinlto"),
        ]:
            with self.subTest(ref=ref, cores=cores, abis=abis, profile=profile):
                with self.assertRaises(ValueError):
                    plan(self.catalog, "workflow_dispatch", ref, True, cores, abis, profile)

    def test_unknown_selection(self):
        for cores in ("nope", "mgba,invalid", "mgba,mgba", "mgba,"):
            with self.assertRaises(ValueError):
                plan(self.catalog, "workflow_dispatch", "refs/heads/main", False, cores)

    def test_dolphin_zlib_native_simd_thinlto_barrier(self):
        from core_build_policy import _DOLPHIN_ZLIB_NATIVE_SIMD
        prefix = "src/Externals/zlib-ng/zlib-ng/arch/"
        for abi, jit, profile in (("x86_64", "Jit64", "optimized"),
                                  ("arm64-v8a", "JitArm64", "optimized-a57")):
            flags = ["-O3", "-flto=thin"]
            if abi == "arm64-v8a":
                flags.append("-mtune=cortex-a57")
            required = ["Source/Core/Core/PowerPC/" + jit + "/Jit.cpp",
                        "Source/Core/DolphinLibretro/Input.cpp",
                        "Source/Core/DolphinLibretro/Audio.cpp",
                        "Source/Core/DolphinLibretro/Vulkan.cpp"]
            normal = [["clang++", *flags, "-c", src] for src in required]
            simd = [["clang", *flags, *isa, "-fno-lto", "-c", prefix + src]
                    for src, isa in _DOLPHIN_ZLIB_NATIVE_SIMD[abi].items()]
            link = ["clang++", "-shared", "-flto=thin", "a.o"]
            def audit(commands, core="dolphin", selected_abi=abi):
                return audit_commands("", profile, core=core, abi=selected_abi,
                                      scoped_commands=commands)
            result = audit(normal + simd + [link])
            self.assertEqual(result["thinlto_compiles"], len(normal))
            self.assertEqual(result["native_simd_sources"], sorted(_DOLPHIN_ZLIB_NATIVE_SIMD[abi]))
            self.assertEqual(result["compile_lto_modes"]["-fno-lto"], len(simd))
            invalid = [simd[0][:-1] + [prefix + "generic.c"],
                       simd[0][:-1] + ["other/arch/" + simd[0][-1].split("/")[-1]],
                       [arg for arg in simd[0] if arg not in _DOLPHIN_ZLIB_NATIVE_SIMD[abi][next(iter(_DOLPHIN_ZLIB_NATIVE_SIMD[abi]))]],
                       [arg for arg in simd[0] if arg != "-flto=thin"]]
            for bad in invalid:
                with self.assertRaisesRegex(ValueError, "ThinLTO not effective"):
                    audit(normal + [bad, link])
            with self.assertRaisesRegex(ValueError, "ThinLTO not effective"):
                audit(normal + simd + [link], core=None)
            with self.assertRaisesRegex(ValueError, "ThinLTO not effective"):
                audit(normal + simd + [link], selected_abi="x86")
            with self.assertRaisesRegex(ValueError, "ThinLTO not effective"):
                audit(normal + simd + [["clang++", "-shared", "a.o"]])
            with self.assertRaisesRegex(ValueError, "overrides requested -O3"):
                audit(normal + [[arg if arg != "-O3" else "-O2" for arg in simd[0]], link])
            with self.assertRaisesRegex(ValueError, "Duplicate Dolphin"):
                audit(normal + simd + [simd[0], link])

    def test_citra_keeps_only_libressl_explicit_bzero_at_o0(self):
        flags = ["-O3", "-flto=thin"]
        normal = [["clang++", *flags, "-c", "/w/src/src/audio_core/libretro_sink.cpp"]]
        bzero = ["clang", *flags, "-O0", "-c", "/w/src/externals/libressl/crypto/compat/explicit_bzero.c"]
        link = ["clang++", "-shared", "-flto=thin", "a.o"]
        audit = lambda commands, core="citra": audit_commands("", "optimized", core=core, abi="arm64-v8a",
                                                              scoped_commands=commands)
        result = audit(normal + [bzero, link])
        self.assertEqual(result["compile_commands"], 2)
        with self.assertRaisesRegex(ValueError, "overrides requested -O3"):
            audit(normal + [bzero, link], core="citra2018")
        with self.assertRaisesRegex(ValueError, "overrides requested -O3"):
            audit(normal + [bzero[:-1] + ["/w/src/externals/libressl/crypto/other.c"], link])
        with self.assertRaisesRegex(ValueError, "security -O0"):
            audit(normal + [bzero, bzero, link])

    def test_citra_soundtouch_ofast_becomes_o3_fast_math(self):
        from core_build_policy import prepare_cmake
        externals = ("if(NOT USE_SYSTEM_SOUNDTOUCH)\n    set(INTEGER_SAMPLES ON CACHE BOOL \"\")\n"
                     "    add_subdirectory(soundtouch EXCLUDE_FROM_ALL)\n"
                     "    target_compile_definitions(SoundTouch PUBLIC SOUNDTOUCH_INTEGER_SAMPLES)\nendif()\n")
        error = "#if defined(__GLIBC__) && (_GNU_SOURCE || (_POSIX_C_SOURCE < 200112L && _XOPEN_SOURCE < 600))\n"
        for profile in ("baseline", "optimized", "optimized-a57"):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "externals").mkdir()
                (root / "src/common").mkdir(parents=True)
                (root / "externals/CMakeLists.txt").write_text(externals)
                (root / "src/common/error.cpp").write_text(error)
                prepare_cmake(root, "citra", profile)
                text = (root / "externals/CMakeLists.txt").read_text()
                if profile == "baseline":
                    self.assertEqual(externals, text)
                else:
                    self.assertIn('REPLACE "^-Ofast$" "-O3;-ffast-math"', text)
                    self.assertLess(text.index("add_subdirectory(soundtouch"), text.index("get_target_property"))
                    self.assertIn("FATAL_ERROR", text)

    def test_scummvm_keeps_its_upstream_o1_through_thinlto(self):
        flags = ["-O3", "-flto=thin", "-O1"]
        compile_ = [["clang++", *flags, "-c", "/w/src/backends/platform/libretro/src/libretro-graphics-surface.cpp"],
                    ["clang", *flags, "-DHAVE_OPENGLES2", "-c", "/w/src/backends/platform/libretro/src/libretro-core.cpp"],
                    ["clang", *flags, "-c", "/w/src/engines/scumm/scumm.cpp"]]
        link = ["clang++", "-shared", "-flto=thin", "-Wl,-version-script=link.T", "-O1", "a.o"]
        audit = lambda commands, core="scummvm", profile="optimized": audit_commands(
            "", profile, core=core, abi="arm64-v8a", scoped_commands=commands)
        self.assertEqual(audit(compile_ + [link])["compile_commands"], 3)
        tuned = [command[:1] + ["-mtune=cortex-a57"] + command[1:] for command in compile_]
        self.assertEqual(audit(tuned + [link], profile="optimized-a57")["compile_commands"], 3)
        with self.assertRaisesRegex(ValueError, "must keep -O1"):
            audit(compile_ + [link[:-2] + ["a.o"]])
        with self.assertRaisesRegex(ValueError, "overrides requested -O3"):
            audit([*compile_[:2], [arg if arg != "-O1" else "-O2" for arg in compile_[2]], link])
        with self.assertRaisesRegex(ValueError, "overrides requested -O3"):
            audit(compile_ + [link], core="stella")

    def test_scummvm_android_link_level(self):
        from core_build_policy import prepare_ndk
        from core_vulkan_frame_contract import SCUMMVM_GL_PATCHES
        def port(root):
            (root / "jni").mkdir()
            (root / "src").mkdir()
            (root / "src/libretro-core.cpp").write_text("".join(old for old, _ in SCUMMVM_GL_PATCHES))
        recipe = ("COREFLAGS := $(DEFINES) -DUSE_CXX11 -O1 -U_FORTIFY_SOURCE -Wno-undefined-var-template\n"
                  "LOCAL_LDFLAGS         := -Wl,-version-script=$(ROOT_PATH)/link.T\n")
        for profile in ("baseline", "optimized", "optimized-a57"):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                port(root)
                (root / "jni" / "Android.mk").write_text(recipe)
                prepare_ndk(root, "scummvm", profile)
                text = (root / "jni" / "Android.mk").read_text()
                if profile == "baseline":
                    self.assertEqual(recipe, text)
                else:
                    self.assertIn("link.T -O1 -Wl,-mllvm,-import-instr-limit=0 -Wl,--icf=safe\n", text)
                    self.assertIn("-O1 -U_FORTIFY_SOURCE -g0", text)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            port(root)
            (root / "jni" / "Android.mk").write_text(recipe.replace("-O1 -U", "-O2 -U"))
            with self.assertRaises(ValueError):
                prepare_ndk(root, "scummvm", "optimized")

    def test_actual_flags(self):
        log = ("clang -O2 -O3 -flto=thin -c a.c -o a.o\n"
               "/ndk/bin/aarch64-linux-android29-clang++ -O3 -flto=thin -c b.cpp -o b.o\n"
               "clang -c a.S -o asm.o\n"
               "clang++ -flto=thin -shared a.o b.o -o lib.so\n")
        result = audit_commands(log, "o3-thinlto")
        self.assertEqual(result["compile_commands"], 2)
        self.assertEqual(result["thinlto_compiles"], 2)
        self.assertEqual(result["thinlto_links"], 1)
        with self.assertRaises(ValueError):
            audit_commands(log.replace("-O2 -O3", "-O3 -O2"), "o3-thinlto")
        with self.assertRaises(ValueError):
            audit_commands(log.replace("-flto=thin -shared", "-shared"), "thinlto")
        with self.assertRaises(ValueError):
            audit_commands(log.replace("-flto=thin -c a.c", "-flto=thin -fno-lto -c a.c"), "thinlto")
        with self.assertRaises(ValueError):
            audit_commands("", "thinlto")

    def test_preserve_ndk_flags(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "Application.mk"
            path.write_text("APP_LDFLAGS := -Wl,--gc-sections\nAPP_CPPFLAGS := -fexceptions\n")
            ndk_flags(path, "thinlto", "-Wno-invalid-specialization")
            result = path.read_text()
            self.assertIn("APP_LDFLAGS := -Wl,--gc-sections", result)
            self.assertIn("APP_CPPFLAGS := -fexceptions", result)
            self.assertIn("APP_CPPFLAGS += -Wno-invalid-specialization", result)
            self.assertIn("APP_CFLAGS += -flto=thin", result)
            self.assertIn("APP_LDFLAGS += -Wl,-z,max-page-size=16384 -flto=thin", result)

    def test_elf_abi_identity(self):
        for abi, machine, elfclass in (("arm64-v8a", 183, 2), ("armeabi-v7a", 40, 1),
                                       ("x86_64", 62, 2), ("x86", 3, 1)):
            with self.subTest(abi=abi), tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / "core.so"
                header = bytearray(64 if elfclass == 2 else 52)
                header[:7] = b"\x7fELF" + bytes((elfclass, 1, 1))
                struct.pack_into("<HHI", header, 16, 3, machine, 1)
                path.write_bytes(header)
                self.assertEqual(verify_elf_abi(path, abi),
                                 {"elf_class": elfclass * 32, "elf_machine": machine})
                for offset, value in ((4, 3 - elfclass), (5, 2), (16, 2), (18, 0), (20, 0)):
                    bad = bytearray(header)
                    bad[offset] = value
                    path.write_bytes(bad)
                    with self.assertRaises(ValueError):
                        verify_elf_abi(path, abi)
                path.write_bytes(header[:20])
                with self.assertRaises(ValueError):
                    verify_elf_abi(path, abi)

    def test_dynamic_dependencies(self):
        valid = " 0x00000001 (NEEDED) Shared library: [libc.so]\n"
        with patch("core_build_policy.subprocess.check_output", return_value=valid):
            self.assertEqual(dynamic_dependencies("readelf", Path("test.so")), ["libc.so"])
        for invalid in (
            " (NEEDED) Shared library: [/tmp/libc.so]",
            " (NEEDED) Shared library: [libunbundled.so]",
            " (NEEDED) unknown format",
            " (RUNPATH) Library runpath: [/tmp]",
            " (TEXTREL) 0x0",
        ):
            with self.subTest(invalid=invalid), patch("core_build_policy.subprocess.check_output", return_value=valid + invalid):
                with self.assertRaises(ValueError):
                    dynamic_dependencies("readelf", Path("test.so"))

    def test_noods_shared_software_frame_contract(self):
        from core_vulkan_frame_contract import prepare_vulkan_frame_contract, CORE_SOURCES
        from core_hotpath_patches import patched_sources
        core = "noods"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "src/libretro/libretro.cpp"
            path.parent.mkdir(parents=True)
            source = ('#include <cstring>\n'
                      "static void renderVideo()\n{\n"
                      "  auto height = layout.minHeight << shift;\n" +
                      "    copyScreen(\n      &buffer[0], videoBuffer.data(),\n      width\n    );\n" * 3 +
                      "        videoBuffer.data(), touchX, touchY,\n"
                      "        layout.minWidth << shift, (layout.botWidth / 256) << shift\n"
                      "  videoCallback(videoBuffer.data(), width, height, width * 4);\n"
                      "}\nstatic void renderAudio()\n{\n}\n")
            path.write_text(source)
            prepare_vulkan_frame_contract(path.parent, core)
            patched = path.read_text()
            self.assertEqual(patched.count("&buffer[0], output,"), 3)
            self.assertEqual(patched.count("      stride\n    );"), 3)
            self.assertIn("output, touchX, touchY,", patched)
            self.assertIn("stride, (layout.botWidth / 256) << shift", patched)
            self.assertIn("videoCallback(output, width, height, size_t(stride) * sizeof(uint32_t))", patched)
            self.assertIn("memset(output + y * stride, 0, size_t(width) * sizeof(uint32_t))", patched)
            self.assertIn("frame.format == RETRO_PIXEL_FORMAT_XRGB8888", patched)
            self.assertIn("std::numeric_limits<int>::max()) / size_t(height)", patched)
            self.assertTrue(CORE_SOURCES[core] <= patched_sources(core, "arm64-v8a", "baseline"))
            broken = source.replace("      width\n    );", "      other\n    );", 1)
            path.write_text(broken)
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(path.parent, core)
            self.assertEqual(path.read_text(), broken)

    def test_melonds_shared_software_frame_pixels(self):
        import shutil
        import subprocess
        from core_vulkan_frame_contract import MELONDS_OUTPUT_FRAME
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ compiler unavailable")
        # Compile the actual injected class, not a second implementation.
        prefix = r"""
#include <cassert>
#include <cstdint>
#include <cstddef>
#include <cstring>
#include <limits>
#include <vector>
namespace glm {
struct uvec2 { unsigned x, y; uvec2(unsigned a, unsigned b): x(a), y(b) {} };
}
constexpr unsigned NDS_SCREEN_WIDTH = 256, NDS_SCREEN_HEIGHT = 192;
enum { RETRO_MEMORY_ACCESS_READ = 1, RETRO_MEMORY_ACCESS_WRITE = 2,
       RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER = 42,
       RETRO_PIXEL_FORMAT_XRGB8888 = 1, RETRO_PIXEL_FORMAT_RGB565 = 2 };
struct retro_framebuffer {
    void* data = nullptr; unsigned width = 0, height = 0;
    size_t pitch = 0; unsigned format = 0, access_flags = 0;
};
static retro_framebuffer reply;
static bool available;
namespace retro {
bool environment(unsigned cmd, void* ptr) {
    auto* f = static_cast<retro_framebuffer*>(ptr);
    assert(cmd == RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER);
    assert(f->width == 256 && f->height == 384 && f->access_flags == 3);
    if (!available) return false;
    *f = reply; return true;
}
}
namespace MelonDsDs {
struct PixelBuffer {
    std::vector<uint32_t> pixels = std::vector<uint32_t>(256 * 384, 0xdecafbad);
    uint32_t* operator[](unsigned y) { return pixels.data() + y * 256; }
    glm::uvec2 Size() { return {256,384}; }
    unsigned Stride() { return 256 * 4; }
};
struct SoftwareRenderState { class OutputFrame; };
}
"""
        suffix = r"""
int main() {
    using namespace MelonDsDs;
    PixelBuffer fallback;
    std::vector<uint32_t> top(256 * 192, 0xff123456), bottom(256 * 192, 0xffabcdef);
    const uint32_t guard = 0xdeadbeef;
    std::vector<uint32_t> mapped(272 * 384, guard);
    reply = {mapped.data(),256,384,272*4,RETRO_PIXEL_FORMAT_XRGB8888,3};
    available = true;
    {
        SoftwareRenderState::OutputFrame frame(fallback);
        assert(frame[0] == mapped.data() && frame.Stride() == 272*4);
        frame.Clear();
        for (unsigned y=0;y<384;++y) {
            assert(mapped[y*272] == 0 && mapped[y*272+255] == 0);
            for (unsigned x=256;x<272;++x) assert(mapped[y*272+x] == guard);
        }
        frame.CopyDirect(top.data(), {0,0});
        frame.CopyDirect(bottom.data(), {0,192});
        frame[glm::uvec2(17,200)] = 0xff000001;
        for (unsigned y=0;y<384;++y) {
            for (unsigned x=0;x<256;++x)
                assert(mapped[y*272+x] == (y==200 && x==17 ? 0xff000001 :
                    y<192 ? 0xff123456 : 0xffabcdef));
            for (unsigned x=256;x<272;++x) assert(mapped[y*272+x] == guard);
        }
        assert(fallback.pixels.front() == 0xdecafbad);
    }
    const auto valid = reply;
    for (unsigned bad=0;bad<9;++bad) {
        reply = valid;
        available = true;
        switch (bad) {
        case 0: available=false; break;
        case 1: reply.data=nullptr; break;
        case 2: reply.width=255; break;
        case 3: reply.height=383; break;
        case 4: reply.format=RETRO_PIXEL_FORMAT_RGB565; break;
        case 5: reply.pitch=255*4; break;
        case 6: reply.pitch=272*4+1; break;
        case 7: reply.data=reinterpret_cast<unsigned char*>(mapped.data())+1; break;
        case 8: reply.access_flags=RETRO_MEMORY_ACCESS_WRITE; break;
        }
        SoftwareRenderState::OutputFrame frame(fallback);
        assert(frame[0] == fallback.pixels.data() && frame.Stride() == 256*4);
        frame.CopyDirect(top.data(), {0,0});
        frame.CopyRows(bottom.data(), {0,192}, {256,192});
        assert(fallback.pixels[256*191+255]==0xff123456);
        assert(fallback.pixels.back()==0xffabcdef);
    }
}
"""
        with tempfile.TemporaryDirectory() as directory:
            src = Path(directory) / "frame.cpp"
            exe = Path(directory) / "frame"
            src.write_text(prefix + MELONDS_OUTPUT_FRAME + suffix)
            subprocess.run([compiler, "-std=c++17", "-O2", "-Wall", "-Wextra",
                            str(src), "-o", str(exe)], check=True, timeout=30)
            subprocess.run([str(exe)], check=True, timeout=10)

    def test_melonds_shared_software_frame_contract(self):
        from core_vulkan_frame_contract import prepare_melonds_software_frame, CORE_SOURCES
        from core_hotpath_patches import patched_sources
        core = "melondsds"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "src/libretro/render"
            path.mkdir(parents=True)
            header = ("        void CopyScreen(const uint32_t* src,\n"
                      "        void DrawCursor(const InputState& input,\n"
                      "        void CombineScreens(\n")
            source = ('#include "software.hpp"\n'
                      "// TODO: Consider using RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER\n"
                      "    PrepareBuffers(config, screenLayout);\n"
                      "    CombineScreens(top, bottom, screenLayout);\n"
                      "    DrawCursor(input, config, screenLayout);\n"
                      "    PrepareBuffers(config, screenLayout);\n"
                      "    CombineScreens(top, bottom, screenLayout);\n"
                      "    buffer.Stride(), buffer.Stride());\n"
                      "void SoftwareRenderState::CopyScreen(const uint32_t* src, other) {}\n"
                      "void SoftwareRenderState::DrawCursor(const InputState& input, other) {}\n"
                      "void SoftwareRenderState::CombineScreens(\n    other) { CopyScreen(top, other); }\n")
            (path / "software.hpp").write_text(header)
            (path / "software.cpp").write_text(source)
            prepare_melonds_software_frame(root)
            patched = (path / "software.cpp").read_text()
            self.assertEqual(patched.count("OutputFrame buffer(this->buffer);"), 2)
            self.assertIn("RETRO_ENVIRONMENT_GET_CURRENT_SOFTWARE_FRAMEBUFFER", patched)
            self.assertIn("frame.format == RETRO_PIXEL_FORMAT_XRGB8888", patched)
            self.assertIn("frame.pitch % sizeof(uint32_t) == 0", patched)
            self.assertIn("CopyRows(src, dst, glm::uvec2(NDS_SCREEN_WIDTH, NDS_SCREEN_HEIGHT))", patched)
            self.assertIn("buffer.Width() * sizeof(uint32_t), buffer.Stride());", patched)
            self.assertIn("CombineScreens(buffer, top, bottom, screenLayout);", patched)
            self.assertIn("CopyScreen(buffer, top, other);", patched)
            self.assertIn("class OutputFrame;", (path / "software.hpp").read_text())
            self.assertTrue(CORE_SOURCES[core] <= patched_sources(core, "arm64-v8a", "baseline"))
            broken = source.replace("PrepareBuffers(config, screenLayout);", "wrong();", 1)
            (path / "software.cpp").write_text(broken)
            (path / "software.hpp").write_text(header)
            with self.assertRaises(ValueError):
                prepare_melonds_software_frame(root)
            self.assertEqual((path / "software.cpp").read_text(), broken)
            self.assertEqual((path / "software.hpp").read_text(), header)

    def test_mupen_vulkan_scanout_contract(self):
        from core_vulkan_frame_contract import prepare_vulkan_frame_contract, CORE_SOURCES
        from core_hotpath_patches import patched_sources
        core = "mupen64plus_next_gles3"
        relative = "mupen64plus-video-paraLLEl/rdp.cpp"
        callback = "vulkan->set_image(vulkan->handle, &retro_images[index], 0, nullptr, VK_QUEUE_FAMILY_IGNORED);"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / relative
            path.parent.mkdir()
            (root / "libretro").mkdir()
            source = "extern retro_environment_t environ_cb;\n" + (callback + "\n") * 2 + ("static uint64_t pending_timeline_value, timeline_value;\n"
                "\t//frontend->wait_for_timeline(pending_timeline_value);\n\t//pending_timeline_value = timeline_value;\n"
                "\ttimeline_value = 0;\n\tpending_timeline_value = 0;\n"
                "\ttimeline_value = frontend->signal_timeline();\n\n"
                "frontend->wait_for_timeline(frontend->signal_timeline());\n"
                "auto image = frontend->scanout(opts);\n"
                "frontend->begin_frame_context();\n")
            path.write_text(source)
            prepare_vulkan_frame_contract(root / "libretro", core)
            patched = path.read_text()
            self.assertEqual(patched.count("AmbientVulkanFrameSource proof"), 2)
            self.assertEqual(patched.count("environ_cb(0x24155u, &lease)"), 2)
            self.assertNotIn("timeline_value", patched)
            self.assertIn("frontend->wait_for_timeline(frontend->signal_timeline());", patched)
            self.assertIn("auto image = frontend->scanout(opts);", patched)
            self.assertIn("frontend->begin_frame_context();", patched)
            self.assertIn("image->get_create_info()", patched)
            self.assertIn("image->get_view().get_create_info()", patched)
            self.assertIn("view.levels == 1 && view.layers == 1", patched)
            for channel in "rgba":
                self.assertIn(f"identity(info.swizzle.{channel}, VK_COMPONENT_SWIZZLE_{channel.upper()})", patched)
                self.assertIn(f"identity(view.swizzle.{channel}, VK_COMPONENT_SWIZZLE_{channel.upper()})", patched)
            self.assertIn("info.usage, info.levels, info.layers, info.samples", patched)
            self.assertIn("static_cast<Vulkan::Image*>(token)->add_reference()", patched)
            self.assertIn("static_cast<Vulkan::Image*>(token)->release_reference()", patched)
            self.assertTrue(CORE_SOURCES[core] <= patched_sources(core, "arm64-v8a", "optimized"))
            self.assertTrue(CORE_SOURCES[core] <= patched_sources(core, "armeabi-v7a", "baseline"))
            self.assertNotIn(relative, patched_sources(core, "x86_64", "optimized"))
            broken = source.replace(callback, "other_callback();", 1)
            path.write_text(broken)
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(root / "libretro", core)
            self.assertEqual(path.read_text(), broken)

    def test_c_core_vulkan_source_contracts(self):
        from core_vulkan_frame_contract import CORE_SOURCES
        from core_hotpath_patches import patched_sources
        from core_build_policy import prepare_ndk
        cases = (
            ("parallel_n64", "mupen64plus-video-paraLLEl/parallel.c",
             "extern retro_environment_t environ_cb;\n",
             "vulkan->set_image(vulkan->handle, &retro_images[index], 0, NULL, VK_QUEUE_FAMILY_IGNORED);", 2, "image->info.usage"),
            ("mednafen_psx_hw", "rhi/rhi_lib_vulkan.c",
             '#include "libretro_vulkan.h"\n',
             "vulkan->set_image(vulkan->handle, image, 0,\n         NULL, VK_QUEUE_FAMILY_IGNORED);",
             1, "info->usage"),
        )
        for core, relative, header, callback, count, usage in cases:
            with self.subTest(core=core), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                source = header + (callback + "\n") * count
                if core == "parallel_n64":
                    source += "static void hold(granite_image_t **slot, granite_image_t *image)\n"
                if core == "mednafen_psx_hw":
                    source += ("if (c->reference_count.count != 1)\n         continue;\n"
                        "static void image_add_reference(struct Image *self) { counter_add_ref(&self->reference_count); }\n"
                        "static void image_release_reference(struct Image *self);\n")
                path.write_text(source)
                prepare_ndk(root, core, "baseline")
                patched = path.read_text()
                self.assertEqual(patched.count("AmbientVulkanFrameSource proof"), count)
                self.assertEqual(patched.count("environ_cb(0x24154u, &proof)"), count)
                self.assertIn(usage, patched)
                if core == "parallel_n64":
                    self.assertEqual(patched.count("environ_cb(0x24155u, &lease)"), count)
                    self.assertIn("image, ambient_vi_retain, ambient_vi_release", patched)
                if core == "mednafen_psx_hw":
                    self.assertIn("environ_cb(0x24155u, &lease)", patched)
                    self.assertIn("ambient_scanout_retain, ambient_scanout_release", patched)
                    self.assertIn("!show_vram", patched)
                self.assertLess(patched.index(callback), patched.index("AmbientVulkanFrameSource proof"))
                self.assertTrue(CORE_SOURCES[core] <= patched_sources(core, "arm64-v8a", "baseline"))
                broken = source.replace("->set_image(", "->other_callback(")
                path.write_text(broken)
                with self.assertRaises(ValueError):
                    prepare_ndk(root, core, "baseline")
                self.assertEqual(path.read_text(), broken)

    def test_swanstation_direct_vulkan_source_contract(self):
        from core_vulkan_frame_contract import prepare_vulkan_frame_contract, CORE_SOURCES
        from core_hotpath_patches import patched_sources
        fixtures = {
            "src/common/vulkan/texture.h": "              VkImageViewType view_type, VkImageTiling tiling, VkImageUsageFlags usage);\n",
            "src/common/vulkan/texture.cpp": "                     VkImageViewType view_type, VkImageTiling tiling, VkImageUsageFlags usage)\n{\n  VkImageCreateInfo image_info = {VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,\n                                  nullptr,\n                                  0,\n",
            "src/core/gpu_hw_vulkan.h": "  Vulkan::Texture m_frame_texture;\n  retro_vulkan_image m_frame_view = {};\n  VkFramebuffer m_frame_framebuffer = VK_NULL_HANDLE;\n",
            "src/core/gpu_hw_vulkan.cpp": "  Vulkan::Util::SafeDestroyFramebuffer(m_frame_framebuffer);\n  m_frame_texture.Destroy();\n  if (m_frame_texture.GetWidth() == width && m_frame_texture.GetHeight() == height)\n    return true;\n  g_vulkan_context->DeferFramebufferDestruction(m_frame_framebuffer);\n  m_frame_texture.Destroy(true);\n#include <cstring>\nLog_SetChannel(GPU_HW_Vulkan);\n\n  m_frame_texture.TransitionToLayout(cmdbuffer, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);\n\n  m_ri->set_image(m_ri->handle, &m_frame_view, 0, nullptr, VK_QUEUE_FAMILY_IGNORED);\n\n  static constexpr VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |\n                                             VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;\n\n  if (!m_frame_texture.Create(width, height, 1, 1, FRAMEBUFFER_FORMAT, VK_SAMPLE_COUNT_1_BIT, view_type, tiling, usage))\n\n  m_frame_view.create_info.format = FRAMEBUFFER_FORMAT;\n\n  m_frame_view.create_info.subresourceRange = range;\n",
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative, source in fixtures.items():
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(source)
            prepare_vulkan_frame_contract(root, "swanstation")
            presentation = (root / "src/core/gpu_hw_vulkan.cpp").read_text()
            self.assertIn("0x24154u", presentation)
            self.assertIn("AmbientVulkanFrameSource proof", presentation)
            self.assertLess(presentation.index("->set_image("), presentation.index("AmbientVulkanFrameSource proof"))
            self.assertIn("VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT", presentation)
            self.assertIn("0x24155u", presentation)
            self.assertIn("if (m_ambient_frames[alternate].pins) return false;", presentation)
            # Deferral takes its argument by value, so the slot must no
            # longer own that handle even when the next allocation fails.
            retire = ("if (m_ambient_frames[m_ambient_frame_index].framebuffer != VK_NULL_HANDLE)\n"
                      "    g_vulkan_context->DeferFramebufferDestruction(m_ambient_frames[m_ambient_frame_index].framebuffer);\n"
                      "  m_ambient_frames[m_ambient_frame_index].framebuffer = VK_NULL_HANDLE;\n"
                      "  m_ambient_frames[m_ambient_frame_index].view = {};\n"
                      "  m_ambient_frames[m_ambient_frame_index].texture.Destroy(true);")
            self.assertIn(retire, presentation)
            self.assertLess(presentation.index(retire),
                            presentation.index("if (!m_ambient_frames[m_ambient_frame_index].texture.Create("))
            self.assertIn("std::array<AmbientFrameSlot, 2>", (root / "src/core/gpu_hw_vulkan.h").read_text())
            self.assertIn("flags,", (root / "src/common/vulkan/texture.cpp").read_text())
            self.assertTrue(CORE_SOURCES["swanstation"] <= patched_sources("swanstation", "arm64-v8a", "baseline"))
            # A changed upstream anchor must fail before modifying any source.
            for relative, source in fixtures.items():
                (root / relative).write_text(source)
            broken = root / "src/core/gpu_hw_vulkan.cpp"
            broken.write_text(broken.read_text().replace("->set_image(", "->different_callback("))
            original_header = (root / "src/common/vulkan/texture.h").read_bytes()
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(root, "swanstation")
            self.assertEqual((root / "src/common/vulkan/texture.h").read_bytes(), original_header)

    def test_flycast_direct_vulkan_source_contract(self):
        from core_vulkan_frame_contract import prepare_vulkan_frame_contract, CORE_SOURCES
        from core_hotpath_patches import patched_sources
        fixtures = {
            "core/rend/vulkan/vk_context_lr.h": "\tstd::vector<std::unique_ptr<FramebufferAttachment>> colorAttachments;\n",
            "core/rend/vulkan/texture.h": "class FramebufferAttachment\n{\npublic:\n\tvoid Init(u32 width, u32 height, vk::Format format, const vk::ImageUsageFlags& usage, const std::string& name = \"\");\n",
            "core/rend/vulkan/texture.cpp": "void FramebufferAttachment::Init(u32 width, u32 height, vk::Format format, const vk::ImageUsageFlags& usage, const std::string& name)\n\n\tif (usage & vk::ImageUsageFlagBits::eTransferSrc)\n\n\tvk::ImageCreateInfo imageCreateInfo(vk::ImageCreateFlags(), vk::ImageType::e2D, format, vk::Extent3D(extent, 1), 1, 1, vk::SampleCountFlagBits::e1,\n\t\t\tvk::ImageTiling::eOptimal, usage,\n\n\t\tvk::ImageViewCreateInfo imageViewCreateInfo(vk::ImageViewCreateFlags(), image.get(), vk::ImageViewType::e2D,\n\t\t\t\tformat, vk::ComponentMapping(),\tvk::ImageSubresourceRange(depth ? vk::ImageAspectFlagBits::eDepth : vk::ImageAspectFlagBits::eColor, 0, 1, 0, 1));\n\nvoid TextureCache::Cleanup()\n",
            "core/rend/vulkan/vk_context_lr.cpp": "\tif (colorAttachments[currentImage])\n\t{\n\t\tvk::Extent2D caExtent = colorAttachments[currentImage]->getExtent();\n\tframebuffers.clear();\n\tcolorAttachments.clear();\n#include <set>\n\n\n\tretro_image.image_layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;\n\n\tretro_image.create_info.format = VK_FORMAT_R8G8B8A8_UNORM;\n\n\tretro_image.create_info.subresourceRange.levelCount = 1;\n\n\tretro_render_if->set_image(retro_render_if->handle, &retro_image, 0, nullptr, vk::QueueFamilyIgnored);\n\n\t\t\t\tvk::ImageUsageFlagBits::eColorAttachment | vk::ImageUsageFlagBits::eSampled,\n\t\t\t\t\"COLOR ATTACHMENT \" + std::to_string(currentImage));\n",
        }
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for relative, source in fixtures.items():
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(source)
            prepare_vulkan_frame_contract(root, "flycast")
            presentation = (root / "core/rend/vulkan/vk_context_lr.cpp").read_text()
            self.assertIn("0x24154u", presentation)
            self.assertIn("AmbientVulkanFrameSource proof", presentation)
            self.assertLess(presentation.index("->set_image("), presentation.index("AmbientVulkanFrameSource proof"))
            self.assertIn("eMutableFormat", presentation)
            self.assertIn("0x24155u", presentation)
            self.assertIn("std::swap(colorAttachments[currentImage], ambientAlternateAttachment)", presentation)
            self.assertIn("ambientAlternateFramebuffer.reset()", presentation)
            self.assertIn("readback &&", (root / "core/rend/vulkan/texture.cpp").read_text())
            self.assertTrue(CORE_SOURCES["flycast"] <= patched_sources("flycast", "arm64-v8a", "baseline"))
            # A changed upstream anchor must fail before modifying any source.
            for relative, source in fixtures.items():
                (root / relative).write_text(source)
            broken = root / "core/rend/vulkan/vk_context_lr.cpp"
            broken.write_text(broken.read_text().replace("->set_image(", "->different_callback("))
            original_header = (root / "core/rend/vulkan/texture.h").read_bytes()
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(root, "flycast")
            self.assertEqual((root / "core/rend/vulkan/texture.h").read_bytes(), original_header)

    @patch("core_build_policy.prepare_vulkan_frame_contract")
    def test_swanstation_explicit_ipo_candidates(self, prepare_frame_contract):
        original = ('# Enable LTO/LTCG on Release builds.\n'
                    'if(CMAKE_BUILD_TYPE MATCHES "Release")\n'
                    '  set(CMAKE_INTERPROCEDURAL_OPTIMIZATION ON)\nendif()\n')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "CMakeLists.txt"
            path.write_text(original)
            prepare_cmake(root, "swanstation", "baseline")
            self.assertEqual(path.read_text(), original)
            prepare_cmake(root, "swanstation", "core-hotpaths")
            self.assertEqual(path.read_text(), original)
            prepare_cmake(root, "mgba", "o3")
            self.assertEqual(path.read_text(), original)
            prepare_cmake(root, "swanstation", "o3")
            self.assertIn("if(FALSE)", path.read_text())
            with self.assertRaises(ValueError):
                prepare_cmake(root, "swanstation", "thinlto")

    def test_panda3ds_ipo_is_not_allowed_to_override_explicit_profile(self):
        original = ("if(ENABLE_LTO OR ENABLE_USER_BUILD)\n"
                    "  set_target_properties(panda3ds_libretro PROPERTIES INTERPROCEDURAL_OPTIMIZATION TRUE)\n"
                    "endif()\n")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / "CMakeLists.txt"
            path.write_text(original)
            prepare_cmake(root, "panda3ds", "baseline")
            self.assertEqual(path.read_text(), original)
            prepare_cmake(root, "panda3ds", "optimized-a57")
            self.assertIn("if(FALSE)", path.read_text())
            self.assertIn("INTERPROCEDURAL_OPTIMIZATION TRUE", path.read_text())
            with self.assertRaises(ValueError):
                prepare_cmake(root, "panda3ds", "optimized")

    def test_extended_acceleration_contracts_are_architecture_specific(self):
        self.assertIn("jit_fastmem_build", requirements("melondsds", "arm64-v8a", "optimized"))
        self.assertNotIn("jit_fastmem_build", requirements("melondsds", "armeabi-v7a", "optimized"))
        self.assertNotIn("dynarmic", requirements("citra2018", "arm64-v8a", "optimized"))
        self.assertIn("dynarmic", requirements("citra2018", "x86_64", "optimized"))
        self.assertIn("vif_neon", requirements("armsx2", "arm64-v8a", "optimized-a57"))
        self.assertIn("spu2_neon", requirements("armsx2", "arm64-v8a", "optimized-a57"))
        for profile in ("core-hotpaths", "optimized", "optimized-a57"):
            saturn = requirements("mednafen_saturn", "arm64-v8a", profile)
            for dsp in ("scsp_dsp_jit", "scu_dsp_jit"):
                self.assertIn(("WANT_JIT", "1"), saturn[dsp][1])
            commands = [["-D" + key + "=" + value for key, value in macros] + ["-c", source]
                        for source, macros in saturn.values()]
            self.assertTrue(all(audit_acceleration(commands, "mednafen_saturn", "arm64-v8a", profile).values()))
            with self.assertRaises(ValueError):
                audit_acceleration([[flag for flag in cmd if flag != "-DWANT_JIT=1"] for cmd in commands],
                                   "mednafen_saturn", "arm64-v8a", profile)
        self.assertEqual(requirements("mednafen_saturn", "armeabi-v7a", "optimized")["scsp_dsp_jit"][1], ())
        rules = requirements("vice_x64sc", "arm64-v8a", "optimized")
        commands = [["-D" + key + "=" + value for key, value in macros] + ["-c", source]
                    for source, macros in rules.values()]
        self.assertTrue(all(audit_acceleration(commands, "vice_x64sc", "arm64-v8a", "optimized").values()))
        with self.assertRaises(ValueError):
            audit_acceleration(commands, "vice_x64", "arm64-v8a", "optimized")

    def test_threaded_snes_candidate(self):
        matrix = plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                      profile="snes9x2010-threaded")["include"]
        self.assertEqual({item["core"] for item in matrix}, {"snes9x2010"})
        self.assertEqual({item["abi"] for item in matrix}, set(self.catalog["abis"]))
        self.assertTrue(all(item["artifact"].startswith("candidate-") for item in matrix))
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/main", True, profile="snes9x2010-threaded")
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False, cores="mgba",
                 profile="snes9x2010-threaded")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "jni").mkdir()
            (root / "build").mkdir()
            recipe = root / "jni/Android.mk"
            source = "include $(CORE_DIR)/build/Makefile.common\nLOCAL_CFLAGS    := $(COREFLAGS)\n"
            recipe.write_text(source)
            (root / "build/Makefile.common").write_text(
                "ifneq ($(HAVE_THREADS),0)\n"
                "SOURCES_C += rthreads/rthreads.c rthreads/retro_eventcount.c\nendif\n")
            prepare_ndk(root, "snes9x2010", "baseline")
            self.assertEqual(recipe.read_text(), source)
            prepare_ndk(root, "snes9x2010", "snes9x2010-threaded")
            self.assertIn("HAVE_THREADS := 1\ninclude", recipe.read_text())
            self.assertIn("$(COREFLAGS) -DHAVE_THREADS", recipe.read_text())
            recipe.write_text("changed")
            with self.assertRaises(ValueError):
                prepare_ndk(root, "snes9x2010", "snes9x2010-threaded")
        log = ("clang -DHAVE_THREADS -c src/ppu.c -o ppu.o\n"
               "clang -DHAVE_THREADS -DFRONTEND_SUPPORTS_RGB565 -c libretro/libretro.c -o core.o\n"
               "clang -c rthreads/rthreads.c -o threads.o\n"
               "clang -c rthreads/retro_eventcount.c -o event.o\n")
        commands = list(compiler_commands(log))
        self.assertTrue(all(audit_acceleration(commands, "snes9x2010", "arm64-v8a",
                                               "snes9x2010-threaded").values()))
        with self.assertRaises(ValueError):
            audit_acceleration(commands[:-1], "snes9x2010", "arm64-v8a", "snes9x2010-threaded")

    def test_every_catalog_core_has_build_contracts(self):
        self.assertEqual(AUDITED, {core["core"] for core in self.catalog["cores"]})
        for entry in self.catalog["cores"]:
            core = entry["core"]
            for abi in entry.get("abis", self.catalog["abis"]):
                with self.subTest(core=core, abi=abi):
                    rules = requirements(core, abi, "baseline")
                    # Even interpreter-only targets need linked hotpath evidence.
                    self.assertTrue(rules)
                    commands = [
                        ["-D" + key + "=" + value for key, value in macros]
                        + ["-c", "upstream/" + source]
                        for source, macros in rules.values()
                    ]
                    actual = audit_acceleration(commands, core, abi, "baseline")
                    self.assertTrue(all(actual[k] for k in rules))
                    with self.assertRaises(ValueError):
                        audit_acceleration([], core, abi, "baseline")

    def test_source_hotpath_candidates(self):
        matrix = plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                      profile="core-hotpaths")["include"]
        self.assertEqual({item["core"] for item in matrix},
                         {core["core"] for core in self.catalog["cores"]})
        self.assertEqual(len(matrix), sum(len(c.get("abis", self.catalog["abis"])) for c in self.catalog["cores"]))
        self.assertTrue(all(item["artifact"].startswith("candidate-core-hotpaths-") for item in matrix))
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/main", True, profile="core-hotpaths")
        with self.assertRaises(ValueError):
            plan(self.catalog, "workflow_dispatch", "refs/heads/feature", False,
                 cores="not-a-registered-core", profile="core-hotpaths")

    def test_select_by_exports_not_filename_order(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "a.so").write_bytes(b"not a core")
            core = root / "z.so"
            core.write_bytes(b"core")
            (root / "copy.so").write_bytes(b"core")
            with patch("core_build_policy.exports", side_effect=lambda _, p: REQUIRED_EXPORTS if p.name != "a.so" else set()):
                self.assertEqual(select_library("nm", root, "*.so").read_bytes(), b"core")
                (root / "different.so").write_bytes(b"another core")
                with self.assertRaises(ValueError):
                    select_library("nm", root, "*.so")


if __name__ == "__main__":
    unittest.main()
