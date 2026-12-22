"""Recipes that switch on a core's own GPU renderer: ScummVM (OpenGL ES) and TyrQuake (Vulkan)."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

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

    def test_audits_require_the_gpu_renderer(self):
        for profile in ("baseline", "optimized", "optimized-a57"):
            self.assertEqual(requirements("tyrquake", "arm64-v8a", profile)["vulkan_renderer"],
                             ("common/backend_vulkan.c", (("RHI_HAVE_VULKAN", "1"),)))
            self.assertIn("gles_renderer", requirements("scummvm", "arm64-v8a", profile))


if __name__ == "__main__":
    unittest.main()
