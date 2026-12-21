"""Compile the actual patched quit helper without requiring an IWAD or Android."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import SOFTWARE_CORE_PATCHES


class PrBoomQuitTest(unittest.TestCase):
    def test_quit_is_idempotent_and_latches_before_notifying_frontend(self):
        patches = SOFTWARE_CORE_PATCHES["prboom"]
        declaration = next(new for old, new in patches if old == "static bool in_retro_run = false;")
        helper = next(new for _, new in patches if "static bool ambient_finish_quit(void)" in new)
        helper = helper.split("\nvoid retro_run(void)", 1)[0]
        cc = os.environ.get("CC", "cc")
        self.assertTrue(shutil.which(cc), "C compiler required for quit contract")
        source = """
#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#define RETRO_ENVIRONMENT_SHUTDOWN 7
static bool quit_pressed, accepted;
static int exits, notifications;
""" + declaration + """
static void I_SafeExit(int code) {
    assert(!code && ambient_game_stopped && !in_retro_run);
    ++exits;
}
static bool notify(unsigned command, void *data) {
    assert(command == RETRO_ENVIRONMENT_SHUTDOWN && !data);
    assert(ambient_game_stopped && !in_retro_run);
    ++notifications;
    return accepted;
}
static bool (*environ_cb)(unsigned, void *) = notify;
""" + helper + """
int main(void) {
    assert(ambient_finish_quit() && !exits && !notifications);
    for (int i = 0; i < 3; ++i) {
        ambient_game_stopped = false;
        quit_pressed = false;
        in_retro_run = true;
        accepted = i == 0;
        if (i == 2) environ_cb = NULL;
        assert(!ambient_finish_quit());
        quit_pressed = true;
        assert(ambient_finish_quit());
        assert(ambient_finish_quit());
        assert(exits == i + 1);
        assert(notifications == (i == 2 ? 2 : i + 1));
    }
    return 0;
}
"""
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path / "quit.c").write_text(source)
            subprocess.run([cc, "-std=c99", "-Wall", "-Wextra", "-Werror",
                            str(path / "quit.c"), "-o", str(path / "quit")], check=True)
            subprocess.run([str(path / "quit")], check=True)

    def test_run_and_load_unload_are_guarded(self):
        patches = SOFTWARE_CORE_PATCHES["prboom"]
        replacements = "\n".join(new for _, new in patches)
        self.assertIn("if (ambient_finish_quit())\n      return;\n\n   I_PollHDRPaperWhite();", replacements)
        frame = next(new for _, new in patches if "D_DoomLoop();" in new)
        self.assertLess(frame.index("D_DoomLoop();"), frame.rindex("ambient_finish_quit()"))
        self.assertLess(frame.rindex("ambient_finish_quit()"), frame.index("I_UpdateSound();"))
        self.assertIn("quit_pressed = false;\n   ambient_game_stopped = false;\n   return true;", replacements)
        self.assertIn("void retro_unload_game(void)\n{\n   ambient_game_stopped = true;\n   in_retro_run = false;", replacements)
        self.assertIn("char **argv = load_argv;\n\n   ambient_game_stopped = true;", replacements)
