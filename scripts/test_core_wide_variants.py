"""bsnes-hd and Genesis Plus GX Wide reuse the audited recipes of their parent cores.

The parent recipes carry the bit-exact equivalence tests (bsnes input snapshot,
Genesis pattern cache and FM flush). These checks pin that the fork recipes are the
same code, differing only where the forks renamed an anchor.
"""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from core_hotpath_patches import (BSNES_INPUT, BSNES_ARM_SWAP_OLD, BSNES_ARM_SWAP_NEW, BSNES_ARM_INIT_OLD,
                                  BSNES_ARM_CALL_OLD, BSNES_ARM_CALL_NEW)
from core_hotpath_remaining import PATCHES


class WideVariantRecipeTest(unittest.TestCase):
    def test_bsnes_hd_uses_the_bsnes_input_snapshot_and_libco_fix(self):
        patches = PATCHES["bsnes_hd_beta"]
        libretro = "bsnes/target-libretro/libretro.cpp"
        program = "bsnes/target-libretro/program.cpp"
        self.assertEqual(patches, [
            [libretro, '#include "program.cpp"',
             BSNES_INPUT + '\nstatic AmbientJoypadSnapshot ambientJoypad;\n\n#include "program.cpp"'],
            [libretro, "void retro_init()\n{\n", "void retro_init()\n{\n\tambientJoypad.negotiate(environ_cb);\n"],
            [libretro, "void retro_deinit()\n{\n", "void retro_deinit()\n{\n\tambientJoypad.negotiate(nullptr);\n"],
            [libretro, "\tinput_poll();\n", "\tinput_poll();\n\tAmbientJoypadFrame ambientFrame(ambientJoypad);\n"],
            [program, "return input_state(libretro_port, libretro_device, libretro_index, libretro_id);",
             "return ambientJoypad.state(input_state, libretro_port, libretro_device, libretro_index, libretro_id);"],
        ])

    def test_bsnes_hd_libco_fix_follows_thinlto_profiles(self):
        # libco's ARM32 backend is linked only on armeabi-v7a; the build policy applies the bsnes
        # ThinLTO fix there instead of demanding linked evidence on every ABI.
        from core_build_policy import prepare_ndk
        upstream = "/* head */\n" + BSNES_ARM_SWAP_OLD + "\n" + BSNES_ARM_INIT_OLD + "\n" + BSNES_ARM_CALL_OLD + "\n"
        for profile in ("baseline", "optimized", "optimized-a57"):
            with tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                jni = root / "bsnes/target-libretro"
                (jni / "jni").mkdir(parents=True)
                (jni / "jni/Android.mk").write_text("LOCAL_MODULE := retro\n")
                (root / "libco").mkdir()
                (root / "libco/arm.c").write_text(upstream)
                prepare_ndk(jni, "bsnes_hd_beta", profile)
                text = (root / "libco/arm.c").read_text()
                if profile == "baseline":
                    self.assertEqual(upstream, text)
                else:
                    self.assertIn(BSNES_ARM_SWAP_NEW, text)
                    self.assertIn(BSNES_ARM_CALL_NEW, text)
                    self.assertNotIn(BSNES_ARM_INIT_OLD, text)

    def test_genesis_wide_differs_only_in_renamed_anchors(self):
        parent = PATCHES["genesis_plus_gx"]
        wide = PATCHES["genesis_plus_gx_wide"]
        self.assertEqual(len(parent), len(wide))
        for index, ((path, old, new), (wide_path, wide_old, wide_new)) in enumerate(zip(parent, wide)):
            self.assertEqual(path, wide_path)
            if index == 0:
                # Wide's FM flush feeds its own blip buffer variable.
                rename = lambda text: text.replace("snd.blips[0]", "fmblip")
            elif "#ifdef LSB_FIRST" in old:
                # Wide's Mode 5 cache tests MSB_FIRST; the Android recipe defines LSB_FIRST.
                rename = lambda text: text.replace("#ifdef LSB_FIRST", "#ifndef MSB_FIRST")
            else:
                rename = lambda text: text
            self.assertEqual((rename(old), rename(new)), (wide_old, wide_new), index)
            self.assertNotEqual(wide_old, wide_new)

    def test_genesis_wide_fm_flush_equivalence(self):
        compiler = shutil.which("c++")
        if compiler is None:
            self.skipTest("No C++ compiler")
        _, old, new = PATCHES["genesis_plus_gx_wide"][0]
        old, new = old.replace("\r\n", "\n"), new.replace("\r\n", "\n")
        source = """
#include <cassert>
#include <vector>
static struct { bool hq_fm; } config;
static int fmblip;
static bool audio_hard_disable = false;
static std::vector<int> events;
static void blip_add_delta(int, int t, int l, int r) { events.insert(events.end(), {t,l,r}); }
static void blip_add_delta_fast(int, int t, int l, int r) { events.insert(events.end(), {-t,l,r}); }
static std::vector<int> fm_original(int preamp, const int* ptr) {
    int time=0, prev_l=0, prev_r=0, l, r;
    const int cycles=128, fm_cycles_ratio=4;
    events.clear();
""" + old + """
    events.insert(events.end(), {time,prev_l,prev_r});
    return events;
}
static std::vector<int> fm_candidate(int preamp, const int* ptr) {
    int time=0, prev_l=0, prev_r=0, l, r;
    const int cycles=128, fm_cycles_ratio=4;
    events.clear();
""" + new + """
    events.insert(events.end(), {time,prev_l,prev_r});
    return events;
}
int main() {
    int audio[64];
    for (int i=0;i<64;i++) audio[i]=(i*7717)%65536-32768;
    for (int gain : {0,25,100,150,200})
        for (int quality=0;quality<2;quality++) {
            config.hq_fm=quality;
            assert(fm_original(gain,audio)==fm_candidate(gain,audio));
        }
    (void)fmblip;
}
"""
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "fm.cpp"
            binary = path.with_suffix("")
            path.write_text(source)
            subprocess.run([compiler, "-std=c++11", "-O2", "-fsanitize=undefined", str(path), "-o", str(binary)],
                           check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
