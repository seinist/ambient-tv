"""Compile the actual per-engine shutdown latches from production patched sources.

These tests do not require proprietary game data or a graphics driver. The
updater suite independently verifies the complete source preparation contract.
"""
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

from core_vulkan_frame_contract import CORE_SOURCES, prepare_vulkan_frame_contract
from core_hotpath_patches import patched_sources

FIXTURES = Path(__file__).parent / "tests/fixtures/engine_lifecycle_anchors.json"
CASES = {
    # NDK root, frontend source, helper, live/finished state
    "openlara": ("src/platform/libretro", "src/platform/libretro/main.cpp",
                 "ambient_quit_requested", "namespace Core { bool isQuit; }",
                 "Core::isQuit = false;", "Core::isQuit = true;"),
    "nxengine": (".", "nxengine/libretro/libretro.cpp",
                 "ambient_quit_requested", "struct Game { bool running; } game;",
                 "game.running = true;", "game.running = false;"),
    "reminiscence": (".", "src/libretro.cpp", "ambient_quit_requested",
                    "struct Game { bool running; } instance; Game *game = &instance;",
                    "game->running = true;", "game->running = false;"),
    "cannonball": (".", "src/main/libretro/main.c", "ambient_request_quit", "", "", ""),
    "ecwolf": ("src/libretro", "src/libretro/libretro.cpp", "ambient_request_shutdown", "", "", ""),
}

PREAMBLE = r"""
#include <cassert>
#include <cstddef>
enum { RETRO_ENVIRONMENT_SHUTDOWN = 7 };
static unsigned requests;
static bool ambient_stopped = true;
static bool declined(unsigned cmd, void *data) {
    assert(cmd == RETRO_ENVIRONMENT_SHUTDOWN && data == NULL);
    ++requests;
    return false;
}
static bool (*environ_cb)(unsigned, void *) = declined;
"""


class CoreEngineLifecycleTest(unittest.TestCase):
    def test_patched_latches_stop_once_even_if_frontend_declines_and_rearm_on_load(self):
        compiler = shutil.which("c++")
        if not compiler:
            self.skipTest("C++ host compiler required")
        fixtures = json.loads(FIXTURES.read_text())
        self.assertEqual(set(fixtures), set(CASES))
        for name, (jni, frontend, helper, state, live, stopped) in CASES.items():
            with self.subTest(core=name), tempfile.TemporaryDirectory() as work:
                root = Path(work)
                for path, anchors in fixtures[name].items():
                    target = root / path
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_text("\n".join(anchors))
                self.assertEqual(set(fixtures[name]), CORE_SOURCES[name])
                prepare_vulkan_frame_contract(root / jni, name)
                patched = (root / frontend).read_text()
                body = re.search(r"^static (?:bool|void) " + helper +
                                 r"\((?:void)?\)\n\{.*?^\}", patched, re.M | re.S)
                self.assertIsNotNone(body)
                if state:
                    exercise = f"""
                      {live}
                      assert(!{helper}() && !ambient_stopped);
                      {stopped}
                      assert({helper}() && ambient_stopped);
                      assert({helper}() && ambient_stopped);
                    """
                else:
                    exercise = f"{helper}(); {helper}(); assert(ambient_stopped);"
                extra = ""
                if name == "ecwolf":
                    # The normal menu exit throws a dedicated exception, not
                    # CFatalError, so the active frame is unwound immediately.
                    quit_body = re.search(r"^void Libretro_RequestQuit\(void\)\n\{.*?^\}",
                                          patched, re.M | re.S)
                    self.assertIsNotNone(quit_body)
                    extra = "struct AmbientQuit {};\n" + quit_body.group()
                    exercise = """
                      try { Libretro_RequestQuit(); assert(false); }
                      catch (const AmbientQuit &) {}
                      assert(ambient_stopped);
                      ambient_request_shutdown();
                    """
                source = root / "probe.cpp"
                source.write_text(PREAMBLE + state + "\n" + body.group() + "\n" + extra + f"""
                int main() {{
                    for (unsigned session = 1; session <= 3; ++session) {{
                        ambient_stopped = false;
                        {exercise}
                        assert(requests == session);
                    }}
                }}
                """)
                binary = root / "probe"
                subprocess.run([compiler, "-std=c++98", "-Wall", "-Wextra", "-Werror",
                                str(source), "-o", str(binary)], check=True)
                subprocess.run([str(binary)], check=True, timeout=5)

    def test_lifecycle_translation_units_are_required_in_every_public_profile(self):
        for name in CASES:
            for profile in ("baseline", "optimized", "optimized-a57"):
                for abi in ("armeabi-v7a", "arm64-v8a", "x86", "x86_64"):
                    with self.subTest(core=name, profile=profile, abi=abi):
                        self.assertTrue(CORE_SOURCES[name] <= patched_sources(name, abi, profile))


if __name__ == "__main__":
    unittest.main()
