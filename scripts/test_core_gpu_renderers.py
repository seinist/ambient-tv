"""Recipes that switch on a core's own GPU renderer: ScummVM, melonDS DS (OpenGL ES) and TyrQuake (Vulkan)."""
from pathlib import Path
import json
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock

import core_melonds_gles as melonds
import core_vulkan_frame_contract as contract
from core_acceleration_audit import requirements

HARNESS = r'''#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#define USE_OPENGL
#define VIDEO_GRAPHIC_MODE_REQUEST_SW 1
#define VIDEO_GRAPHIC_MODE_REQUEST_HW 2
#define RETRO_LOG_WARN 2
enum retro_pixel_format { NONE };
static const char *directory;
static int warnings;
static uint8_t video_hw_mode;
static struct { bool bottom_left_origin, depth, stencil; } hw_render;
const char *retro_get_system_dir(void) { return directory; }
static void warn(int level, const char *text, ...) { ++warnings; }
static void (*retro_log_cb)(int, const char *, ...) = warn;
@SETUP@	(void)pixel_fmt;
	if (video_hw_mode & VIDEO_GRAPHIC_MODE_REQUEST_HW) {
@ORIGIN@	}
#endif
}
int main(int argc, char **argv) {
	static char huge[5000];
	const char *none[] = { NULL, "", argv[2], huge };
	memset(huge, 'x', sizeof(huge) - 1);
	for (unsigned i = 0; i < 4; ++i) {
		directory = none[i];
		video_hw_mode = VIDEO_GRAPHIC_MODE_REQUEST_HW;
		setup_hw_rendering();
		assert(video_hw_mode == VIDEO_GRAPHIC_MODE_REQUEST_SW && warnings == (int)i + 1 && !hw_render.depth);
	}
	directory = argv[1];
	video_hw_mode = VIDEO_GRAPHIC_MODE_REQUEST_SW;
	setup_hw_rendering();
	assert(video_hw_mode == VIDEO_GRAPHIC_MODE_REQUEST_SW && !hw_render.depth);
	video_hw_mode = VIDEO_GRAPHIC_MODE_REQUEST_HW;
	setup_hw_rendering();
	assert(video_hw_mode == VIDEO_GRAPHIC_MODE_REQUEST_HW && hw_render.depth && hw_render.stencil && warnings == 4);
	return 0;
}
'''


class GpuRendererRecipeTest(unittest.TestCase):
    def test_scummvm_needs_its_shaders_and_a_depth_buffer(self):
        compiler = shutil.which("cc") or shutil.which("gcc") or shutil.which("clang")
        if not compiler:
            self.skipTest("No C compiler")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "with/scummvm/extra/shaders").mkdir(parents=True)
            (root / "without/scummvm/extra").mkdir(parents=True)
            _, origin, setup = contract.SCUMMVM_GL_PATCHES
            (root / "test.c").write_text(HARNESS.replace("@SETUP@", setup[1]).replace("@ORIGIN@", origin[1]))
            subprocess.run([compiler, "-std=gnu11", "-Wall", "-Wno-unused", str(root / "test.c"), "-o", str(root / "test")],
                           check=True, timeout=60)
            subprocess.run([str(root / "test"), str(root / "with"), str(root / "without")], check=True, timeout=30)

    def test_scummvm_drift_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "src/libretro-core.cpp"
            path.parent.mkdir()
            source = "".join(old for old, _ in contract.SCUMMVM_GL_PATCHES)
            path.write_text(source)
            contract.prepare_scummvm_gl(Path(directory))
            self.assertIn("hw_render.depth = true;", path.read_text())
            broken = source.replace("bottom_left_origin", "other_origin")
            path.write_text(broken)
            with self.assertRaises(ValueError):
                contract.prepare_scummvm_gl(Path(directory))
            self.assertEqual(path.read_text(), broken)

    def melonds_tree(self, root):
        for relative, old, _ in contract.MELONDS_GLES_PATCHES:
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text((path.read_text() if path.is_file() else "") + old)

    def prepare_melonds(self, root):
        # The software frame and the wrapper port have tests of their own on real upstream shapes.
        with mock.patch.object(contract, "prepare_melonds_software_frame"), \
                mock.patch.object(melonds, "prepare_core_wrapper_sources"):
            contract.prepare_melonds(root)

    def test_melonds_carries_its_port_and_keeps_one_renderer_per_game(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.melonds_tree(root)
            self.prepare_melonds(root)
            fetch = (root / "cmake/FetchDependencies.cmake").read_text()
            # CMake repeats the patch step on every configure, so it starts from the pinned engine.
            self.assertLess(fetch.index("git checkout -q -f -- ."), fetch.index("git clean -q -f -d -- src"))
            self.assertLess(fetch.index("git clean"), fetch.index("ambient/core_melonds_gles.py"))
            core = (root / "src/libretro/core/core.cpp").read_text()
            self.assertLess(core.index("ParseConfig(Config);"), core.index("Config.SetConfiguredRenderer(*mode);"))
            self.assertLess(core.index("Config.SetConfiguredRenderer(*mode);"), core.index("ApplyConfig(Config);"))
            self.assertIn("ro.opengles.version", (root / "src/libretro/render/opengl.cpp").read_text())
            # The copied patcher resolves every header next to itself, without this repository.
            headers = {path.name for path in (root / "ambient/native_melonds").iterdir()}
            self.assertTrue({"ambient_gles_contract.h", "ambient_gles_pixels.h", "ambient_ds_vram.h"} <= headers)
            self.assertFalse(any("vulkan" in name for name in headers))
            for path in (root / "ambient/native_melonds").iterdir():
                self.assertLessEqual(set(melonds._SHARED_INCLUDE.findall(path.read_text())), headers)
            self.assertEqual((root / "ambient/core_melonds_gles.py").read_text(), Path(melonds.__file__).read_text())

    def test_melonds_drift_is_rejected_before_writing(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            self.melonds_tree(root)
            path = root / "src/libretro/render/opengl.cpp"
            path.write_text(path.read_text().replace("fills in _hw_render", "fills in other"))
            before = (root / "cmake/FetchDependencies.cmake").read_text()
            with self.assertRaises(ValueError):
                self.prepare_melonds(root)
            self.assertEqual((root / "cmake/FetchDependencies.cmake").read_text(), before)
            self.assertFalse((root / "ambient").exists())

    def test_melonds_build_asks_for_opengl_es(self):
        catalog = json.loads((Path(__file__).resolve().parents[1] / "cores/cores.json").read_text())
        args = next(core["args"] for core in catalog["cores"] if core["core"] == "melondsds").split()
        self.assertTrue({"-DENABLE_OPENGL=ON", "-DOPENGL_PROFILE=OpenGLES32", "-DAMBIENT_GLES_RASTER_ONLY=ON"} <= set(args))

    def test_audits_require_the_gpu_renderer(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            self.assertEqual(requirements("tyrquake", "arm64-v8a", profile)["vulkan_renderer"],
                             ("common/backend_vulkan.c", (("RHI_HAVE_VULKAN", "1"),)))
            self.assertIn("gles_renderer", requirements("scummvm", "arm64-v8a", profile))
            for abi in ("arm64-v8a", "armeabi-v7a", "x86_64"):
                self.assertTrue({"gles_renderer", "gles_3d_engine"} <= set(requirements("melondsds", abi, profile)))


if __name__ == "__main__":
    unittest.main()
