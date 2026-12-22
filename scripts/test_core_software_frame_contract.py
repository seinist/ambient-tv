"""Frame-local software targets for new cores, including source-drift rejection."""
from pathlib import Path
import tempfile
import unittest

from core_vulkan_frame_contract import SOFTWARE_CORE_PATCHES, CORE_SOURCES, prepare_vulkan_frame_contract


class DirectSoftwareCoreTest(unittest.TestCase):
    def test_patches_are_atomic_and_applied_for_each_core(self):
        for core, patches in SOFTWARE_CORE_PATCHES.items():
            with self.subTest(core=core), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                path = root / next(iter(CORE_SOURCES[core]))
                path.parent.mkdir(parents=True)
                fixture = "\n".join(old for old, _ in patches)
                path.write_bytes(fixture.encode())
                prepare_vulkan_frame_contract(root, core)
                actual = path.read_bytes().decode()
                for _, new in patches:
                    self.assertIn(new, actual)
                invalid = fixture.replace(patches[-1][0], "drift")
                path.write_bytes(invalid.encode())
                with self.assertRaises(ValueError):
                    prepare_vulkan_frame_contract(root, core)
                self.assertEqual(path.read_bytes().decode(), invalid)

    def test_pokemini_fallback_and_stride_are_explicit(self):
        patch = "\n".join(new for _, new in SOFTWARE_CORE_PATCHES["pokemini"])
        for contract in ("ambient_output = video_buffer", "!CommandLine.rumblelvl",
                         "RETRO_PIXEL_FORMAT_RGB565", "RETRO_MEMORY_ACCESS_WRITE",
                         "ambient_frame.pitch % sizeof(uint16_t)", "INT_MAX / video_height",
                         "PokeMini_VideoBlit(ambient_output, ambient_pitch)",
                         "video_cb(ambient_output, video_width, video_height"):
            self.assertIn(contract, patch)

    def test_vitaquake2_padded_rows_and_resize(self):
        from core_vulkan_frame_contract import VITAQUAKE2_FRAME_PATCHES, prepare_vitaquake2_software_frame
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            originals = {}
            for name, changes in VITAQUAKE2_FRAME_PATCHES.items():
                target = root / name
                target.parent.mkdir(parents=True, exist_ok=True)
                originals[target] = "\n".join(old for old, _ in changes)
                target.write_bytes(originals[target].encode())
            renderer = root / "libretro/swimpl.c"
            renderer.write_text("invalid")
            with self.assertRaises(ValueError):
                prepare_vitaquake2_software_frame(root)
            frontend = root / "libretro/libretro.c"
            self.assertEqual(frontend.read_bytes().decode(), originals[frontend])
            renderer.write_bytes(originals[renderer].encode())
            prepare_vitaquake2_software_frame(root)
            self.assertIn("fb->pitch <= SIZE_MAX / (size_t)scr_height", frontend.read_text())
            self.assertIn("(const uint8_t*)tex_buffer + (size_t)y * row, row", frontend.read_text())
            self.assertIn("sw_present_width != scr_width || sw_present_height != scr_height", renderer.read_text())
            self.assertIn("sw_last_width == scr_width && sw_last_height == scr_height", frontend.read_text())
            self.assertIn("video_cb(NULL, scr_width, scr_height, sw_last_pitch)", frontend.read_text())
            self.assertNotIn("sw_fb_status == SW_FB_UNSUPPORTED", frontend.read_text())
            self.assertIn("sw_heap_valid = 1;", renderer.read_text())
            self.assertIn("sw_heap_valid = 0;", renderer.read_text())

    def test_freeintv_compositor_uses_frame_local_strides_and_is_atomic(self):
        from core_vulkan_frame_contract import FREEINTV_CLEAR_OLD, FREEINTV_PRESENT_OLD
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            target = root / "src/libretro.c"
            target.parent.mkdir()
            fixture = ("static void render_multi_screen(void)\r\n{\r\n"
                       "    unsigned int* multi_buffer;\r\n" + FREEINTV_CLEAR_OLD +
                       "    multi_buffer[y * WORKSPACE_WIDTH + x] = 0;\r\n" * 19 +
                       "if (y >= WORKSPACE_HEIGHT) continue;\r\n                for (x = h->x\r\n}\r\n"
                       + FREEINTV_PRESENT_OLD)
            invalid = fixture.replace("multi_buffer[y * WORKSPACE_WIDTH + x]", "other", 1)
            target.write_bytes(invalid.encode())
            with self.assertRaises(ValueError):
                prepare_vulkan_frame_contract(root, "freeintv")
            self.assertEqual(target.read_bytes().decode(), invalid)
            target.write_bytes(fixture.encode())
            prepare_vulkan_frame_contract(root, "freeintv")
            result = target.read_bytes().decode()
            self.assertIn("size_t stride", result)
            self.assertEqual(result.count("multi_buffer[(size_t)y * stride + x]"), 20)
            self.assertIn("Video(output, WORKSPACE_WIDTH, WORKSPACE_HEIGHT, pitch);", result)
            self.assertIn("fb.pitch <= SIZE_MAX / WORKSPACE_HEIGHT", result)
            self.assertNotIn("multi_buffer[y * WORKSPACE_WIDTH", result)
