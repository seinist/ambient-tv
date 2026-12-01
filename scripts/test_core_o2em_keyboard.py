"""Execute the pin-checked O2EM keyboard compatibility fix, not a model."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_remaining import PATCHES, prepare_remaining, remaining_compatibility_patch
from core_hotpath_patches import patched_sources, replace_once


class O2emKeyboardTest(unittest.TestCase):
    def test_return_release_and_baseline_dispatch(self):
        relative, old, new = next(p for p in PATCHES["o2em"]
                                  if p[1].startswith("static void update_input_virtual_keyboard("))
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / relative
            compatibility = [p for p in PATCHES["o2em"]
                             if remaining_compatibility_patch("o2em", p[0], p[1])]
            source.write_text("\n\n".join(p[1] for p in compatibility))
            prepare_remaining(root, "o2em", replace_once, compatibility_only=True)
            self.assertEqual(source.read_text(), "\n\n".join(p[2] for p in compatibility))
            for profile in ("baseline", "optimized", "optimized-a57"):
                self.assertIn(relative, patched_sources("o2em", "arm64-v8a", profile))
            cc = shutil.which("cc")
            if not cc:
                self.skipTest("C compiler unavailable")
            harness = r"""
#include <stdbool.h>
#include <assert.h>
#include <stdint.h>
enum { RETRO_DEVICE_ID_JOYPAD_SELECT, RETRO_DEVICE_ID_JOYPAD_START,
       RETRO_DEVICE_ID_JOYPAD_Y, RETRO_DEVICE_ID_JOYPAD_UP,
       RETRO_DEVICE_ID_JOYPAD_DOWN, RETRO_DEVICE_ID_JOYPAD_LEFT,
       RETRO_DEVICE_ID_JOYPAD_RIGHT, RETRO_DEVICE_ID_JOYPAD_B };
enum { RETRO_DEVICE_POINTER=1, RETRO_DEVICE_KEYBOARD,
       RETRO_DEVICE_ID_POINTER_PRESSED=1, RETRO_DEVICE_ID_POINTER_X,
       RETRO_DEVICE_ID_POINTER_Y };
enum { RETROK_RETURN=13, VKB_MOVE_RIGHT, VKB_MOVE_LEFT, VKB_MOVE_DOWN, VKB_MOVE_UP };
static bool key[256], vkb_show, physical_return;
static unsigned selected=65;
static struct { bool select,start,y,up,down,left,right,b; } last_btn_state;
static int16_t input_state_cb(unsigned port,unsigned device,unsigned index,unsigned id) {
    (void)port; (void)index;
    return device==RETRO_DEVICE_KEYBOARD && id==RETROK_RETURN && physical_return;
}
static unsigned vkb_get_current_key_scancode(void) { return selected; }
static unsigned vkb_get_virtual_keyboard_position(void) { return 0; }
static void vkb_set_virtual_keyboard_position(unsigned pos) { (void)pos; }
static void pointerToScreenCoordinates(int *x,int *y) { (void)x; (void)y; }
static bool vkb_move_at(int x,int y) { (void)x; (void)y; return false; }
static void vkb_move_key(int dir) { (void)dir; }
"""
            cases = r"""
#define S (1u<<RETRO_DEVICE_ID_JOYPAD_SELECT)
#define E (1u<<RETRO_DEVICE_ID_JOYPAD_START)
#define B (1u<<RETRO_DEVICE_ID_JOYPAD_B)
int main(void) {
    update_input_virtual_keyboard(S); assert(vkb_show);
    update_input_virtual_keyboard(E); assert(key[RETROK_RETURN]);
    update_input_virtual_keyboard(E|B); assert(key[RETROK_RETURN] && key[65]);
    update_input_virtual_keyboard(B); assert(!key[RETROK_RETURN] && key[65]);
    update_input_virtual_keyboard(0); assert(!key[65]);
    update_input_virtual_keyboard(E); assert(key[RETROK_RETURN]);
    update_input_virtual_keyboard(E|S); assert(!vkb_show && !key[RETROK_RETURN]);
    update_input_virtual_keyboard(0);
    update_input_virtual_keyboard(S); assert(vkb_show);
    selected=RETROK_RETURN;
    update_input_virtual_keyboard(B); assert(key[RETROK_RETURN]);
    update_input_virtual_keyboard(E|B); assert(key[RETROK_RETURN]);
    update_input_virtual_keyboard(E); assert(key[RETROK_RETURN]);
    update_input_virtual_keyboard(0); assert(!key[RETROK_RETURN]);
    physical_return=true;
    update_input_virtual_keyboard(0); assert(key[RETROK_RETURN]);
    update_input_virtual_keyboard(S); assert(!vkb_show && key[RETROK_RETURN]);
    return 0;
}
"""
            source.write_text(harness + "\n" + new + "\n" + cases)
            binary = root / "test"
            subprocess.run([cc, "-std=c99", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", str(source), "-o", str(binary)], check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
