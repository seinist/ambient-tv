"""Playback-only LibVLC: build switches, linked-plugin check and app usage."""
import importlib.util
import re
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("vlc_module_policy", ROOT / "scripts/vlc_module_policy.py")
policy = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(policy)

# Plugins linked into libvlc.so before the trim (CI build of VLC_REF c84ef1e, arm64-v8a).
LINKED_BEFORE = """
access_concat access_http_put access_mms access_output_dummy access_output_file access_output_http
access_output_livehttp access_output_rist access_output_shout adaptive adjust adpcm android_audiotrack
archive avcodec avformat demux_chromecast deinterlace dsm dvbsub dvdnav dvdread edummy equalizer es
freetype http https libass libbluray live555 lua mediacodec microdns mkv mp4 mux_mp4 mux_ts nfs
placebo_vk playlist rist rtp rtpvideo scaletempo sftp smb2 spudec stream_out_chromecast stream_out_record
stream_out_transcode subsdec telx ts ttml twolame udp upnp visual webvtt x264 x26410b zvbi
""".split()


def plugin_dir(root: Path, name: str, plugins) -> Path:
    directory = root / name
    directory.mkdir()
    for plugin in plugins:
        (directory / f"lib{plugin}_plugin.a").touch()
    return directory


class VlcModulePolicyTests(unittest.TestCase):
    def test_check_rejects_the_previous_full_build_and_accepts_the_trimmed_one(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            before = plugin_dir(root, "before", LINKED_BEFORE)
            trimmed = [p for p in LINKED_BEFORE if not policy.FORBIDDEN.fullmatch(p)]
            after = plugin_dir(root, "after", trimmed)
            self.assertTrue(policy.check([before]))
            self.assertEqual([], policy.check([after]))
            removed = set(LINKED_BEFORE) - set(trimmed)
            for plugin in ("stream_out_transcode", "access_http_put", "x264", "lua", "upnp", "smb2", "nfs", "sftp",
                           "dvdnav", "libbluray", "archive", "rist", "demux_chromecast"):
                self.assertIn(plugin, removed)
            # Playback plugins are never matched.
            self.assertEqual(set(), policy.REQUIRED & removed)

    def test_check_rejects_a_missing_playback_plugin(self):
        with tempfile.TemporaryDirectory() as tmp:
            trimmed = [p for p in LINKED_BEFORE if not policy.FORBIDDEN.fullmatch(p) and p != "adaptive"]
            problems = policy.check([plugin_dir(Path(tmp), "abi", trimmed)])
            self.assertTrue(any("required plugins missing: adaptive" in p for p in problems))

    def test_rewrite_turns_explicit_libvlcjni_enables_into_disables(self):
        with tempfile.TemporaryDirectory() as tmp:
            script = Path(tmp) / "build-libvlc.sh"
            script.write_text('ARGS="--enable-sout --enable-lua --enable-lua-extra --enable-smb2 '
                              '--enable-dvdread --enable-bluray --enable-vulkan"\n')
            report = policy.rewrite(Path(tmp))
            text = script.read_text()
            for feature in ("sout", "lua", "smb2", "dvdread", "bluray"):
                self.assertIn(f"--disable-{feature} ", text)
                self.assertNotIn(f"--enable-{feature} ", text)
            self.assertIn("--enable-lua-extra", text)
            self.assertIn("--enable-vulkan", text)
            self.assertIn("5 explicit enable(s)", report[0])
            self.assertFalse(any("explicit" in line for line in policy.rewrite(Path(tmp))))
        build = (ROOT / "scripts/build_vlc_vulkan.sh").read_text(encoding="utf-8")
        rewrite = build.index('vlc_module_policy.py" rewrite "$JNI/buildsystem"')
        self.assertLess(rewrite, build.index('stage_signature > "$JNI/.ambient-stage-signature"'))

    def test_seek_audit_harness_provides_what_the_copied_receiver_imports(self):
        receiver = (ROOT / "app/src/main/java/com/ambient/tv/ui/player/backend/VlcTimedMetadataReceiver.kt").read_text()
        harness = ROOT / "native/vlc-aar/seek-audit/src/main/kotlin"
        for module in re.findall(r"(?m)^import (com\.ambient\.tv\.[\w.]+)$", receiver):
            package, name = module.rsplit(".", 1)
            sources = list((harness / package.replace(".", "/")).glob("*.kt"))
            self.assertTrue(any(re.search(rf"\bfun (?:<[^>]+> )?{name}\b", p.read_text()) for p in sources),
                            f"seek-audit lacks {module}")

    def test_every_switch_is_a_vlc_disable_flag(self):
        for flag in policy.DISABLED_FEATURES:
            self.assertRegex(flag, r"^--disable-[a-z0-9]+$")
        self.assertIn("--disable-sout", policy.DISABLED_FEATURES)

    def test_build_script_applies_and_verifies_the_policy(self):
        script = (ROOT / "scripts/build_vlc_vulkan.sh").read_text(encoding="utf-8")
        self.assertIn('export EXTRA_PARAMS="--enable-vulkan --enable-libplacebo $vlc_disabled_features"', script)
        # Part of the source hash, so a changed policy rebuilds VLC in a fresh tree.
        self.assertIn("scripts/build_vlc_vulkan.sh scripts/vlc_module_policy.py", script)
        check = script.index('vlc_module_policy.py" check')
        self.assertLess(script.index("compile-libvlc.sh"), check)
        self.assertLess(check, script.index("# Record native linkage"))
        workflow = (ROOT / ".github/workflows/vlc-ahb-experimental.yml").read_text(encoding="utf-8")
        self.assertIn("- 'scripts/vlc_module_policy.py'", workflow)

    def test_app_uses_no_removed_vlc_feature(self):
        backend = ROOT / "app/src/main/java/com/ambient/tv/ui/player/backend"
        sources = [p for p in (ROOT / "app/src").rglob("*.kt")
                   if "org.videolan.libvlc" in p.read_text(encoding="utf-8", errors="replace")]
        self.assertIn(backend / "VlcPlaybackView.kt", sources)
        forbidden = re.compile(
            r'":?-*sout\b|RendererDiscoverer|MediaDiscoverer|\.setRenderer\(|\.record\(\s*\S*(?:File|Path|dir)|'
            r'"(?:smb|nfs|sftp|dvd|dvdsimple|bluray|archive|rist|upnp)://|":?-*lua\b')
        for path in sources:
            match = forbidden.search(path.read_text(encoding="utf-8"))
            self.assertIsNone(match, f"{path.relative_to(ROOT)} uses {match and match.group(0)}")
        # External links reach the players only as http(s); shares go through MediaFileServer.
        shared = (ROOT / "app/src/main/java/com/ambient/tv/data/shared/SharedMediaLink.kt").read_text(encoding="utf-8")
        self.assertIn('in setOf("http", "https")', shared)


if __name__ == "__main__":
    unittest.main()
