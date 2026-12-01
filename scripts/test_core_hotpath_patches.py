import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_patches import (BSNES_INPUT, BSNES_ARM_SWAP_OLD, BSNES_ARM_SWAP_NEW,
                                  BSNES_ARM_INIT_OLD, BSNES_ARM_CALL_OLD, BSNES_ARM_CALL_NEW, MESEN_OLD, MESEN_NEW, MESEN_SCANLINE_OLD, MESEN_SCANLINE_NEW, SAMEBOY_OLD, SAMEBOY_NEW, SAMEBOY_AUDIO_OLD, SAMEBOY_AUDIO_NEW,
                                  PCE_OLD, PCE_NEW, PCE_SPRITE_HEADER_OLD, PCE_SPRITE_HEADER_NEW,
                                  PCE_SPRITE_LOOP_OLD, PCE_SPRITE_LOOP_NEW, PCE_SAT_DMA_OLD, PCE_SAT_DMA_NEW, SGX_OLD, SGX_NEW, SGX_VDC_OLD, SGX_VDC_NEW,
                                  SGX_VPC_OLD, SGX_VPC_NEW, SGX_VPC_INNER_OLD, SGX_VPC_INNER_NEW,
                                  SGX_SPRITE_HEADER_OLD, SGX_SPRITE_HEADER_NEW, SGX_SPRITE_LOOP_OLD, SGX_SPRITE_LOOP_NEW,
                                  SGX_SAT_DMA_OLD, SGX_SAT_DMA_NEW,
                                  NGP_OLD, NGP_NEW,
                                  WSWAN_ROTATE_OLD, WSWAN_ROTATE_NEW,
                                  WSWAN_TCACHE_TABLE_OLD, WSWAN_TCACHE_TABLE_NEW, WSWAN_TCACHE_OLD, WSWAN_TCACHE_NEW,
                                  WSWAN_COLOR_HEAD_OLD, WSWAN_COLOR_HEAD_NEW, WSWAN_COLOR_BG_OLD,
                                  WSWAN_COLOR_BG_NEW, WSWAN_COLOR_FG_OLD, WSWAN_COLOR_FG_NEW,
                                  WSWAN_WINDOW_OLD, WSWAN_WINDOW_NEW,
                                  WSWAN_SPRITE_HEAD_OLD, WSWAN_SPRITE_HEAD_NEW, WSWAN_SPRITE_OLD, WSWAN_SPRITE_NEW,
                                  WSWAN_RESOLVED_HEAD_OLD, WSWAN_RESOLVED_HEAD_NEW,
                                  WSWAN_RESOLVED_WRITE_OLD, WSWAN_RESOLVED_WRITE_NEW,
                                  WSWAN_RESOLVED_FORMAT_OLD, WSWAN_RESOLVED_FORMAT_NEW,
                                  WSWAN_RESOLVED_RESET_OLD, WSWAN_RESOLVED_RESET_NEW,
                                  WSWAN_RESOLVED_SCAN_OLD, WSWAN_RESOLVED_SCAN_NEW,
                                  WSWAN_MONO_HEAD_OLD, WSWAN_MONO_HEAD_NEW, WSWAN_MONO_SCAN_OLD, WSWAN_MONO_SCAN_NEW,
                                  NGP_SCANLINE_OLD, NGP_SCANLINE_NEW, NGP_DRAW_OLD, NGP_DRAW_NEW,
                                  VB_BRIGHT_OLD, VB_BRIGHT_NEW, VB_LUT_OLD, VB_LUT_NEW,
                                  VB_SELECT_OLD, VB_SELECT_NEW, VB_CALL_OLD, VB_CALL_NEW,
                                  VB_PRESCALE_OLD, VB_PRESCALE_NEW, LYNX_LINE_OLD, LYNX_LINE_NEW,
                                  LYNX_COLLISION_OLD, LYNX_COLLISION_NEW,
                                  FIXED_STATE_DECL, FIXED_WRITE_OLD, FIXED_WRITE_NEW,
                                  FIXED_GROW_OLD, FIXED_GROW_NEW, FIXED_SAVE,
                                  FIXED_RETRO_OLD, FIXED_RETRO_NEW, prepare_hotpaths,
                                  replace_once)


class CoreHotpathTests(unittest.TestCase):
    def test_bsnes_pinned_anchors_fail_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            base = root / "bsnes/target-libretro"
            base.mkdir(parents=True)
            libretro = base / "libretro.cpp"
            program = base / "program.cpp"
            original = ('#include "program.cpp"\n'
                        'RETRO_API void retro_init()\n{\n}\n'
                        'RETRO_API void retro_deinit()\n{\n}\n'
                        'RETRO_API void retro_run()\n{\n\tinput_poll();\n}\n')
            dispatch = "return input_state(libretro_port, libretro_device, libretro_index, libretro_id);"
            libretro.write_text(original)
            arm = root / "libco/arm.c"
            arm.parent.mkdir()
            arm_original = BSNES_ARM_SWAP_OLD + BSNES_ARM_INIT_OLD + BSNES_ARM_CALL_OLD
            arm.write_text(arm_original)
            program.write_text("changed")
            with self.assertRaises(ValueError):
                prepare_hotpaths(root, "bsnes")
            self.assertEqual(libretro.read_text(), original)
            program.write_text(dispatch)
            arm.write_text("changed")
            with self.assertRaises(ValueError):
                prepare_hotpaths(root, "bsnes")
            self.assertEqual(libretro.read_text(), original)
            self.assertEqual(program.read_text(), dispatch)
            arm.write_text(arm_original)
            prepare_hotpaths(root, "bsnes")
            self.assertEqual(arm.read_text(), BSNES_ARM_SWAP_NEW + BSNES_ARM_CALL_NEW)
            self.assertIn("AmbientJoypadFrame ambientFrame(ambientJoypad)", libretro.read_text())
            self.assertIn("ambientJoypad.state(input_state,", program.read_text())
            with self.assertRaises(ValueError):
                prepare_hotpaths(root, "bsnes")
            with self.assertRaises(ValueError):
                prepare_hotpaths(root, "unknown")

    def test_bsnes_arm_thumb_thinlto_link(self):
        clang, lld, readelf = (shutil.which(tool) for tool in ("clang", "ld.lld", "readelf"))
        if not all((clang, lld, readelf)):
            self.skipTest("Clang, LLD and readelf required for ARM interworking test")
        source = "typedef void *cothread_t;\n" + BSNES_ARM_SWAP_NEW + """
static cothread_t co_active_handle;
void co_switch(cothread_t handle) {
  cothread_t co_previous_handle = co_active_handle;
""" + BSNES_ARM_CALL_NEW + "\n}\n"
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            swap = root / "swap.c"
            swap.write_text(source)
            caller = root / "caller.c"
            caller.write_text("extern void co_switch(void *);\n"
                              "void call_switch(void *p) { co_switch(p); co_switch(p); }\n")
            flags = [clang, "--target=armv7a-linux-android21", "-mthumb",
                     "-O3", "-flto=thin", "-fPIC"]
            objects = []
            for src in (swap, caller):
                obj = src.with_suffix(".o")
                subprocess.run([*flags, "-c", str(src), "-o", str(obj)], check=True)
                self.assertEqual(obj.read_bytes()[:4], b"BC\xc0\xde")
                objects.append(str(obj))
            library = root / "test.so"
            subprocess.run([*flags, "-fuse-ld=lld", "-nostdlib", "-shared",
                            "-Wl,--fatal-warnings,--no-undefined", *objects,
                            "-o", str(library)], check=True)
            symbols = subprocess.check_output([readelf, "-Ws", str(library)], text=True)
            rows = [line.split() for line in symbols.splitlines()
                    if line.split() and line.split()[-1].startswith("co_swap_function")]
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0][3], "FUNC")
            self.assertEqual(int(rows[0][1], 16) & 1, 0)  # ARM, not Thumb.

    def test_other_pinned_anchors(self):
        for core, relative, old, new in (
                ("mesen", "Libretro/libretro.cpp", MESEN_OLD, MESEN_NEW),
                ("sameboy", "libretro/libretro.c", SAMEBOY_OLD + "\n" + SAMEBOY_AUDIO_OLD,
                 SAMEBOY_NEW + "\n" + SAMEBOY_AUDIO_NEW),
                ("mednafen_pce_fast", "libretro.c", PCE_OLD, PCE_NEW),
                ("mednafen_supergrafx", "libretro.cpp", SGX_OLD, SGX_NEW)):
            with self.subTest(core=core), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                path = root / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("before\n" + old + "\nafter")
                if core == "mesen":
                    video = root / "Core/DefaultVideoFilter.cpp"
                    video.parent.mkdir(parents=True)
                    video.write_text(MESEN_SCANLINE_OLD)
                if core == "mednafen_pce_fast":
                    vdc = root / "mednafen/pce_fast/vdc.c"
                    vdc.parent.mkdir(parents=True)
                    vdc.write_text(PCE_SPRITE_HEADER_OLD + "\n" + PCE_SPRITE_LOOP_OLD + PCE_SAT_DMA_OLD)
                if core == "mednafen_supergrafx":
                    vdc = root / "mednafen/pce_fast/vdc.cpp"
                    vdc.parent.mkdir(parents=True)
                    vdc.write_text("before\n" + SGX_VDC_OLD + SGX_VPC_OLD +
                                   SGX_SPRITE_HEADER_OLD + SGX_SPRITE_LOOP_OLD + SGX_SAT_DMA_OLD + "after")
                    inner = vdc.with_name("vpc_mix_inner.inc")
                    inner.write_text(SGX_VPC_INNER_OLD)
                prepare_hotpaths(root, core)
                self.assertEqual(path.read_text(), "before\n" + new + "\nafter")
                if core == "mesen":
                    self.assertEqual(video.read_text(), MESEN_SCANLINE_NEW)
                if core == "mednafen_pce_fast":
                    self.assertEqual(vdc.read_text(), PCE_SPRITE_HEADER_NEW + "\n" + PCE_SPRITE_LOOP_NEW + PCE_SAT_DMA_NEW)
                if core == "mednafen_supergrafx":
                    self.assertEqual(vdc.read_text(), "before\n" + SGX_VDC_NEW + SGX_VPC_NEW +
                                     SGX_SPRITE_HEADER_NEW + SGX_SPRITE_LOOP_NEW + SGX_SAT_DMA_NEW + "after")
                    self.assertEqual(inner.read_text(), SGX_VPC_INNER_NEW)
                with self.assertRaises(ValueError):
                    prepare_hotpaths(root, core)

    def test_fixed_state_source_transform(self):
        for core in ("mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"):
            with self.subTest(core=core), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "mednafen").mkdir()
                writer = root / ("mednafen/state.cpp" if core == "mednafen_lynx" else "mednafen/state.c")
                header = root / "mednafen/state.h"
                entry = root / ("libretro.cpp" if core in {"mednafen_vb", "mednafen_lynx"} else "libretro.c")
                header.write_text("int MDFNSS_SaveSM(void *st, int, int, const void*, const void*, const void*);\n")
                writer.write_text("static int32_t smem_write(StateMem *st, void *buffer, uint32_t len)\n{\n"
                                  + FIXED_WRITE_OLD + FIXED_GROW_OLD + "\n   }\n}\n")
                old = FIXED_RETRO_OLD.replace("   st.initial_malloc = 0;\n", "") if core == "mednafen_vb" else FIXED_RETRO_OLD
                prefix = {"mednafen_ngp": NGP_OLD, "mednafen_wswan": WSWAN_ROTATE_OLD}.get(core, "")
                entry.write_text(prefix + "\n" + old)
                graphics = None
                if core == "mednafen_ngp":
                    graphics = root / "mednafen/ngp/gfx.c"
                    graphics.parent.mkdir()
                    graphics.write_text(NGP_SCANLINE_OLD + "\n" + NGP_DRAW_OLD)
                elif core == "mednafen_wswan":
                    graphics = root / "mednafen/wswan/tcache.c"
                    graphics.parent.mkdir()
                    graphics.write_text(WSWAN_TCACHE_TABLE_OLD + WSWAN_TCACHE_OLD)
                    color = graphics.with_name("gfx.c")
                    color.write_text(WSWAN_COLOR_HEAD_OLD + WSWAN_COLOR_BG_OLD + WSWAN_COLOR_FG_OLD + WSWAN_WINDOW_OLD
                                     + WSWAN_SPRITE_HEAD_OLD + WSWAN_SPRITE_OLD
                                     + WSWAN_RESOLVED_HEAD_OLD
                                     + WSWAN_RESOLVED_WRITE_OLD
                                     + WSWAN_RESOLVED_FORMAT_OLD
                                     + WSWAN_RESOLVED_RESET_OLD
                                     + WSWAN_RESOLVED_SCAN_OLD + WSWAN_MONO_HEAD_OLD + WSWAN_MONO_SCAN_OLD)
                elif core == "mednafen_vb":
                    graphics = root / "mednafen/vb/vip.c"
                    graphics.parent.mkdir()
                    graphics.write_text("\n".join((VB_LUT_OLD, VB_BRIGHT_OLD, VB_SELECT_OLD, VB_CALL_OLD, VB_PRESCALE_OLD)))
                elif core == "mednafen_lynx":
                    graphics = root / "mednafen/lynx/mikie.cpp"
                    graphics.parent.mkdir()
                    graphics.write_text(LYNX_LINE_OLD)
                    collision = graphics.with_name("susie.cpp")
                    collision.write_text(LYNX_COLLISION_OLD)
                # A late anchor mismatch must not partially apply the NGP AV fix
                # or leave a modified state writer/header behind.
                original_writer = writer.read_text()
                original_header = header.read_text()
                original_entry = entry.read_text()
                writer.write_text(original_writer.replace(FIXED_GROW_OLD, "/* drift */"))
                changed_writer = writer.read_text()
                with self.assertRaises(ValueError):
                    prepare_hotpaths(root, core)
                self.assertEqual(writer.read_text(), changed_writer)
                self.assertEqual(header.read_text(), original_header)
                self.assertEqual(entry.read_text(), original_entry)
                writer.write_text(original_writer)
                if graphics is not None:
                    original_graphics = graphics.read_text()
                    late_anchor = {"mednafen_ngp": NGP_DRAW_OLD, "mednafen_vb": VB_CALL_OLD,
                                   "mednafen_wswan": WSWAN_TCACHE_OLD,
                                   "mednafen_lynx": LYNX_LINE_OLD}[core]
                    graphics.write_text(original_graphics.replace(late_anchor, "/* graphics drift */"))
                    changed_graphics = graphics.read_text()
                    with self.assertRaises(ValueError):
                        prepare_hotpaths(root, core)
                    self.assertEqual(writer.read_text(), original_writer)
                    self.assertEqual(header.read_text(), original_header)
                    self.assertEqual(entry.read_text(), original_entry)
                    self.assertEqual(graphics.read_text(), changed_graphics)
                    graphics.write_text(original_graphics)
                if core == "mednafen_wswan":
                    original_color = color.read_bytes()
                    color.write_bytes(original_color.replace(WSWAN_SPRITE_OLD.encode(), b"/* late color drift */"))
                    snapshot = {p: p.read_bytes() for p in (writer, header, entry, graphics, color)}
                    with self.assertRaises(ValueError):
                        prepare_hotpaths(root, core)
                    self.assertEqual(snapshot, {p: p.read_bytes() for p in snapshot})
                    color.write_bytes(original_color)
                if core == "mednafen_lynx":
                    original_collision = collision.read_bytes()
                    collision.write_bytes(b"/* late collision drift */")
                    snapshot = {p: p.read_bytes() for p in (writer, header, entry, graphics, collision)}
                    with self.assertRaises(ValueError):
                        prepare_hotpaths(root, core)
                    self.assertEqual(snapshot, {p: p.read_bytes() for p in snapshot})
                    collision.write_bytes(original_collision)
                prepare_hotpaths(root, core)
                self.assertIn(FIXED_RETRO_NEW, entry.read_text())
                self.assertIn(FIXED_WRITE_NEW, writer.read_text())
                self.assertIn(FIXED_GROW_NEW, writer.read_text())
                self.assertIn(FIXED_SAVE, writer.read_text())
                self.assertIn("bool AmbientSaveFixed", header.read_text())
                if core == "mednafen_ngp":
                    self.assertIn(NGP_NEW, entry.read_text())
                    self.assertIn(NGP_SCANLINE_NEW, graphics.read_text())
                    self.assertIn(NGP_DRAW_NEW, graphics.read_text())
                elif core == "mednafen_wswan":
                    self.assertIn(WSWAN_ROTATE_NEW, entry.read_text())
                    self.assertEqual(graphics.read_text(), WSWAN_TCACHE_TABLE_NEW + WSWAN_TCACHE_NEW)
                    self.assertEqual(color.read_text(), WSWAN_COLOR_HEAD_NEW + WSWAN_COLOR_BG_NEW + WSWAN_COLOR_FG_NEW
                                     + WSWAN_WINDOW_NEW + WSWAN_SPRITE_HEAD_NEW + WSWAN_SPRITE_NEW
                                     + WSWAN_RESOLVED_HEAD_NEW
                                     + WSWAN_RESOLVED_WRITE_NEW
                                     + WSWAN_RESOLVED_FORMAT_NEW
                                     + WSWAN_RESOLVED_RESET_NEW
                                     + WSWAN_RESOLVED_SCAN_NEW + WSWAN_MONO_HEAD_NEW + WSWAN_MONO_SCAN_NEW)
                elif core == "mednafen_vb":
                    for new in (VB_BRIGHT_NEW, VB_LUT_NEW, VB_SELECT_NEW, VB_CALL_NEW, VB_PRESCALE_NEW):
                        self.assertIn(new, graphics.read_text())
                elif core == "mednafen_lynx":
                    self.assertIn(LYNX_LINE_NEW, graphics.read_text())
                    self.assertEqual(collision.read_text(), LYNX_COLLISION_NEW)
                with self.assertRaises(ValueError):
                    prepare_hotpaths(root, core)

    def test_fixed_state_bounds_and_equivalence(self):
        # Exercise the actual replacement writer and wrapper under UBSan. The
        # mock upstream serializer intentionally ignores short writes as NGP does.
        source = """
#include <stdint.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <assert.h>
typedef struct {
    uint8_t *data;
    uint32_t loc, len, malloced, initial_malloc;
} StateMem;
""" + FIXED_STATE_DECL + """
static int32_t smem_write(StateMem *st, void *buffer, uint32_t len)
{
""" + FIXED_WRITE_NEW + """
      uint32_t newsize = st->malloced >= 32768 ? st->malloced : 32768;
""" + FIXED_GROW_NEW + """
   }
   memcpy(st->data + st->loc, buffer, len);
   st->loc += len;
   if (st->loc > st->len) st->len = st->loc;
   return len;
}
static uint8_t payload[96];
static uint32_t payload_len = 96;
static bool force_failure = false;
static int MDFNSS_SaveSM(void *ptr, int a, int b, const void *c, const void *d, const void *e) {
    (void)a; (void)b; (void)c; (void)d; (void)e;
    StateMem *st = (StateMem*)ptr;
    uint8_t header[32] = {0};
    memcpy(header, "MDFNSVST", 8);
    smem_write(st, header, sizeof(header));
    smem_write(st, payload, payload_len);
    uint32_t length = st->loc;
    st->loc = 20;
    smem_write(st, &length, sizeof(length));
    return !force_failure;
}
""" + FIXED_SAVE + """
int main(void) {
    for (unsigned i = 0; i < sizeof(payload); ++i) payload[i] = i * 7;
    uint8_t data[160], original[128];
    memset(data, 0x55, sizeof(data));
    StateMem dynamic;
    memset(&dynamic, 0, sizeof(dynamic));
    assert(MDFNSS_SaveSM(&dynamic, 0, 0, NULL, NULL, NULL));
    assert(dynamic.len == 128);
    memcpy(original, dynamic.data, 128);
    free(dynamic.data);
    for (unsigned cap = 0; cap <= sizeof(data) - 16; ++cap) {
        memset(data, 0x55, sizeof(data));
        bool result = AmbientSaveFixed(data, cap);
        assert(result == (cap >= 128));
        for (unsigned i = cap; i < sizeof(data); ++i) assert(data[i] == 0x55);
        if (result) {
            assert(memcmp(data, original, 128) == 0);
            for (unsigned i = 128; i < cap; ++i) assert(data[i] == 0);
        }
        assert(!ambient_fixed_state && !ambient_fixed_failed);
    }
    assert(!AmbientSaveFixed(NULL, 128));
    force_failure = true;
    assert(!AmbientSaveFixed(data, 128));
    force_failure = false;
    assert(AmbientSaveFixed(data, 128));
    // Reject a write which cannot be represented by the signed return type.
    StateMem oversized;
    memset(&oversized, 0, sizeof(oversized));
    oversized.data = data;
    oversized.malloced = UINT32_MAX;
    assert(smem_write(&oversized, payload, UINT32_MAX) == 0);
    assert(oversized.loc == 0 && oversized.len == 0);
}
"""
        self.compile_and_run(source, "cc", "c99", "c")
        self.compile_and_run(source, "c++", "c++11", "cpp")

    def test_pce_input_snapshot(self):
        source = """
#include <stdint.h>
#include <stdbool.h>
#include <assert.h>
enum { RETRO_DEVICE_JOYPAD = 1 };
static unsigned calls;
static uint16_t mask;
static int16_t input_state_cb(unsigned port, unsigned device, unsigned index, unsigned id) {
    assert(port == 0 && device == 1 && index == 0);
    ++calls;
    return (mask >> id) & 1;
}
static bool original(unsigned i, int16_t* joy_bits, bool libretro_supports_bitmasks) {
    (void)joy_bits; (void)libretro_supports_bitmasks;
    const unsigned j = 0;
    const unsigned map[] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};
""" + PCE_OLD + """ return true;
    return false;
}
static bool candidate(unsigned i, int16_t* joy_bits, bool libretro_supports_bitmasks) {
    const unsigned j = 0;
    const unsigned map[] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};
""" + PCE_NEW + """ return true;
    return false;
}
int main(void) {
    for (unsigned m = 0; m <= 65535; ++m) {
        mask = m;
        int16_t sample = (int16_t)m;
        for (unsigned i = 0; i < 16; ++i) {
            bool old = original(i, &sample, true);
            calls = 0;
            assert(candidate(i, &sample, true) == old && calls == 0);
            assert(candidate(i, &sample, false) == old && calls == 1);
        }
    }
}
"""
        self.compile_and_run(source, "cc", "c99", "c")

    def test_sgx_mouse_button_equivalence(self):
        source = """
#include <stdint.h>
#include <stdbool.h>
#include <assert.h>
#define BIT(x) (1u << (x))
enum { RETRO_DEVICE_JOYPAD = 1, RETRO_DEVICE_MOUSE = 2,
       RETRO_DEVICE_ID_JOYPAD_SELECT = 2, RETRO_DEVICE_ID_JOYPAD_START = 3,
       RETRO_DEVICE_ID_JOYPAD_MASK = 256, RETRO_DEVICE_ID_MOUSE_MIDDLE = 6 };
static struct { bool use_bitmasks; } r_input;
static unsigned digital_calls, mouse_calls;
static uint16_t mask;
static bool middle;
static int16_t input_state_cb(unsigned port, unsigned device, unsigned index, unsigned id) {
    assert(port == 0 && index == 0);
    if (device == RETRO_DEVICE_JOYPAD) {
        ++digital_calls;
        return id == RETRO_DEVICE_ID_JOYPAD_MASK ? (int16_t)mask : (mask >> id) & 1;
    }
    assert(device == RETRO_DEVICE_MOUSE && id == RETRO_DEVICE_ID_MOUSE_MIDDLE);
    ++mouse_calls;
    return middle;
}
static unsigned original() {
    unsigned port = 0, button_state = 0;
""" + SGX_OLD + """
    return button_state;
}
static unsigned candidate() {
    unsigned port = 0, button_state = 0;
""" + SGX_NEW + """
    return button_state;
}
int main() {
    for (unsigned m = 0; m <= 65535; ++m)
        for (unsigned mid = 0; mid < 2; ++mid) {
            mask = m; middle = mid;
            digital_calls = mouse_calls = 0;
            unsigned old = original();
            unsigned old_mouse_calls = mouse_calls;
            for (unsigned supported = 0; supported < 2; ++supported) {
                r_input.use_bitmasks = supported;
                digital_calls = mouse_calls = 0;
                assert(candidate() == old && mouse_calls == old_mouse_calls);
                assert(digital_calls == (supported ? 1u : 2u));
            }
        }
}
"""
        self.compile_and_run(source, "c++", "c++11", "cpp")

    def test_mesen_save_buffer_equivalence(self):
        source = """
#include <algorithm>
#include <cassert>
#include <cstring>
#include <sstream>
#include <string>
#include <vector>
using std::string;
static void original(void* data, size_t size, std::stringstream& ss) {
""" + MESEN_OLD + """
}
static void candidate(void* data, size_t size, std::stringstream& ss) {
""" + MESEN_NEW + """
}
int main() {
    for (size_t length = 0; length < 64; ++length)
        for (size_t size = 0; size < 128; ++size) {
            std::stringstream input;
            for (size_t i = 0; i < length; ++i) input.put(static_cast<char>(i * 13));
            std::vector<char> a(size + 16, 0x55), b = a;
            original(a.data(), size, input);
            candidate(b.data(), size, input);
            assert(a == b);
        }
}
"""
        self.compile_and_run(source, "c++", "c++11", "cpp")

    def test_sameboy_dual_screen_equivalence(self):
        source = """
#include <assert.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>
static unsigned w, h, calls;
static unsigned emulated_devices = 2;
static int gameboy[2];
static uint32_t src[2 * 256 * 224], original_out[2 * 256 * 224], candidate_out[2 * 256 * 224];
static uint32_t *frame_buf = src, *frame_buf_copy;
static unsigned GB_get_screen_width(int *gb) { (void)gb; ++calls; return w; }
static unsigned GB_get_screen_height(int *gb) { (void)gb; ++calls; return h; }
static void video_cb(uint32_t *data, unsigned width, unsigned height, size_t pitch) {
    assert(data == frame_buf_copy && width == w * emulated_devices && height == h);
    assert(pitch == width * sizeof(uint32_t));
}
static void original(void) {
""" + SAMEBOY_OLD + """
}
static void candidate(void) {
""" + SAMEBOY_NEW + """
}
int main(void) {
    const unsigned widths[] = {160, 256};
    const unsigned heights[] = {144, 224};
    for (unsigned n = 0; n < 2; ++n) {
        w = widths[n]; h = heights[n];
        for (unsigned i = 0; i < w*h*2; ++i) src[i] = i * 0xabc123u;
        frame_buf_copy = original_out; calls = 0; original();
        unsigned old_calls = calls;
        frame_buf_copy = candidate_out; calls = 0; candidate();
        assert(memcmp(original_out, candidate_out, w*h*2*sizeof(uint32_t)) == 0);
        assert(calls == 2 && old_calls > calls);
    }
}
"""
        self.compile_and_run(source, "cc", "c99", "c", extra=["-Wno-sign-compare"])

    def compile_and_run(self, source, executable, standard, suffix, extra=()):
        compiler = shutil.which(executable)
        self.assertIsNotNone(compiler, f"{executable} is required")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            path = root / ("test." + suffix)
            binary = root / "test"
            path.write_text(source)
            subprocess.run([compiler, "-std=" + standard, "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", *extra, str(path), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)

    def test_bsnes_snapshot_equivalence(self):
        compiler = shutil.which("c++")
        self.assertIsNotNone(compiler, "C++ compiler required for native snapshot test")
        preamble = """
#include <cstdint>
#include <cassert>
using retro_environment_t = bool(*)(unsigned, void*);
using retro_input_state_t = int16_t(*)(unsigned, unsigned, unsigned, unsigned);
constexpr unsigned RETRO_ENVIRONMENT_GET_INPUT_BITMASKS = 51;
constexpr unsigned RETRO_DEVICE_JOYPAD = 1;
constexpr unsigned RETRO_DEVICE_ID_JOYPAD_MASK = 256;
"""
        test = """
static unsigned calls = 0, maskCalls = 0;
static uint16_t masks[5] = {};
static bool capability = true;
static bool environment(unsigned cmd, void*) {
    assert(cmd == RETRO_ENVIRONMENT_GET_INPUT_BITMASKS);
    return capability;
}
static int16_t input(unsigned port, unsigned device, unsigned index, unsigned id) {
    ++calls;
    if (device != RETRO_DEVICE_JOYPAD || index || port >= 5 || (id >= 16 && id != 256))
        return -123;
    if (id == 256) { ++maskCalls; return static_cast<int16_t>(masks[port]); }
    return (masks[port] >> id) & 1;
}
int main() {
    AmbientJoypadSnapshot snapshot;
    snapshot.negotiate(environment);
    for (unsigned mask = 0; mask <= 65535; ++mask) {
        AmbientJoypadFrame frame(snapshot);
        const unsigned port = mask % 5;
        masks[port] = static_cast<uint16_t>(mask);
        unsigned previous = calls;
        for (unsigned id = 0; id < 16; ++id)
            assert(snapshot.state(input, port, 1, 0, id) == static_cast<int16_t>((mask >> id) & 1));
        assert(calls == previous + 1);
    }
    assert(maskCalls == 65536);
    {
        AmbientJoypadFrame frame(snapshot);
        masks[0] = 0x8000;
        masks[4] = 0x4000;
        assert(snapshot.state(input, 0, 1, 0, 15) == 1);
        assert(snapshot.state(input, 4, 1, 0, 14) == 1);
        masks[0] = 0;
        assert(snapshot.state(input, 0, 1, 0, 15) == 1);
        assert(snapshot.state(input, 0, 2, 0, 0) == -123);
        assert(snapshot.state(input, 0, 1, 1, 0) == -123);
        assert(snapshot.state(input, 5, 1, 0, 0) == -123);
    }
    assert(snapshot.state(input, 0, 1, 0, 15) == 0);
    capability = false;
    snapshot.negotiate(environment);
    AmbientJoypadFrame frame(snapshot);
    const unsigned previous = calls;
    for (unsigned id = 0; id < 16; ++id)
        assert(snapshot.state(input, 0, 1, 0, id) == 0);
    assert(calls == previous + 16);
}
"""
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "test.cpp"
            binary = root / "test"
            source.write_text(preamble + BSNES_INPUT + test)
            subprocess.run([compiler, "-std=c++17", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", str(source), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
