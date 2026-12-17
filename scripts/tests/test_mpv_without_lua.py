"""libmpv is built without Lua; nothing in Ambient TV may depend on mpv's Lua scripts."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PATCH = ROOT / "native/ambientmpv/patches/mpv-libmpv-profile-without-lua.patch"


class MpvWithoutLuaTests(unittest.TestCase):
    def test_both_build_passes_disable_lua_and_fail_closed(self):
        android = (ROOT / "scripts/build_mpv_android.sh").read_text(encoding="utf-8")
        vulkan = (ROOT / "scripts/build_mpv_vulkan.sh").read_text(encoding="utf-8")
        self.assertIn("s/-D{lua,libcurl}=enabled/-Dlua=disabled -Dlibcurl=enabled/", android)
        self.assertIn("review the Lua removal", android)
        # The Lua edit precedes every mpv build of the script.
        self.assertLess(android.index("-Dlua=disabled -Dlibcurl=enabled"),
                        android.index("./buildall.sh --arch"))
        self.assertIn("grep -q -- '-Dlua=disabled'", vulkan)
        self.assertLess(vulkan.index("-Dlua=disabled"), vulkan.index("./buildall.sh"))

    def test_builtin_profiles_drop_only_lua_script_settings(self):
        patch = PATCH.read_text(encoding="utf-8")
        self.assertIn("+++ b/etc/builtin.conf", patch)
        removed = [line[1:] for line in patch.splitlines() if line.startswith("-") and not line.startswith("---")]
        added = [line[1:] for line in patch.splitlines() if line.startswith("+") and not line.startswith("+++")]
        self.assertTrue(removed)
        for line in removed:
            self.assertRegex(line, r"^(osc=no|script-opt=\S+)$")
        for line in added:
            self.assertTrue(line.startswith("#"), line)
        # The patch hash makes a changed patch rebuild the native runtime.
        self.assertIn("native/ambientmpv/patches/mpv-*.patch",
                      (ROOT / "scripts/mpv_patch_hash.sh").read_text(encoding="utf-8"))

    def test_player_uses_no_mpv_lua_script_features(self):
        sources = [p for p in (ROOT / "app/src").rglob("*.kt")] + list((ROOT / "native/ambientmpv").glob("*.[ch]"))
        forbidden = re.compile(
            r'"(?:script-binding|script-message(?:-to)?|load-script|osc|ytdl|ytdl-format|ytdl-raw-options|'
            r'load-stats-overlay|load-console|load-select|load-positioning|load-commands|load-context-menu|'
            r'load-auto-profiles|scripts|script-opts)"')
        for path in sources:
            text = path.read_text(encoding="utf-8", errors="replace")
            if "Mpv" not in text and "mpv" not in text:
                continue
            match = forbidden.search(text)
            self.assertIsNone(match, f"{path.relative_to(ROOT)} uses {match and match.group(0)}")


if __name__ == "__main__":
    unittest.main()
