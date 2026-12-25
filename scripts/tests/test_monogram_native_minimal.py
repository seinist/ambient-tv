"""Regressions for the opt-in, minimal Monogram MTProto build."""
import importlib.util
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
SCRIPT = ROOT / "scripts" / "merge_monogram_aars.py"
SPEC = importlib.util.spec_from_file_location("monogram_aar", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)


def make_aar(path: Path, abi: str, common=b"same-bytecode", native=b"native"):
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("AndroidManifest.xml", b"manifest")
        z.writestr("classes.jar", common)
        z.writestr(f"jni/{abi}/libmonogram_mtproto.so", native)


class MinimalMonogramTests(unittest.TestCase):
    def test_only_selected_abis_and_identical_kotlin_are_merged(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            arm = root / "arm.aar"
            emu = root / "emu.aar"
            output = root / "combined.aar"
            make_aar(arm, "arm64-v8a", native=b"arm")
            make_aar(emu, "x86_64", native=b"emu")
            module.merge(output, [f"arm64-v8a={arm}", f"x86_64={emu}"])
            with zipfile.ZipFile(output) as z:
                self.assertEqual(
                    set(z.namelist()),
                    {
                        "AndroidManifest.xml",
                        "classes.jar",
                        "jni/arm64-v8a/libmonogram_mtproto.so",
                        "jni/x86_64/libmonogram_mtproto.so",
                    },
                )
                self.assertEqual(z.read("classes.jar"), b"same-bytecode")

    def test_mismatched_kotlin_bytecode_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            arm = root / "arm.aar"
            emu = root / "emu.aar"
            make_aar(arm, "arm64-v8a")
            make_aar(emu, "x86_64", common=b"different")
            with self.assertRaisesRegex(ValueError, "Non-native AAR content differs"):
                module.merge(root / "out.aar", [f"arm64-v8a={arm}", f"x86_64={emu}"])

    def test_missing_native_runtime_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            wrong = root / "wrong.aar"
            make_aar(wrong, "arm64-v8a")
            with self.assertRaisesRegex(ValueError, "lacks"):
                module.merge(root / "out.aar", [f"x86={wrong}"])

    def test_application_api_keys_are_runtime_only_and_encrypted(self):
        gradle = (ROOT / "app" / "build.gradle.kts").read_text()
        backend = (ROOT / "app/src/monogram/java/com/ambient/tv/data/telegram/MonogramNativeBackend.kt").read_text()
        repository = (ROOT / "app/src/main/java/com/ambient/tv/data/telegram/TelegramRepository.kt").read_text()
        token_store = (ROOT / "app/src/main/java/com/ambient/tv/data/local/TokenStore.kt").read_text()
        settings = (ROOT / "app/src/main/java/com/ambient/tv/ui/settings/MonogramAccountSettings.kt").read_text()
        # The optional native ABI workflow is proposed separately; check it only when present.
        workflow_file = ROOT / ".github/workflows/monogram-native-abi.yml"
        workflow = workflow_file.read_text() if workflow_file.is_file() else ""

        for forbidden in ("MONOGRAM_API_ID", "MONOGRAM_API_HASH"):
            # Public builds and CI never embed Telegram credentials. The only build-time path is
            # the opt-in private key file (build.sh PRIVATE_KEYS), empty unless a file is passed.
            self.assertNotIn(forbidden, workflow)
            self.assertNotIn(f'"{forbidden}" to', gradle)
            self.assertNotIn(f"-P{forbidden}", gradle)
        self.assertIn('findProperty("privateKeysFile")', gradle)
        self.assertIn("privateKeys[name].orEmpty()", gradle)
        gitignore = (ROOT / ".gitignore").read_text()
        self.assertIn("/private-keys.env", gitignore)
        example = (ROOT / "private-keys.env.example").read_text()
        self.assertIn("MONOGRAM_API_HASH=\n", example)
        self.assertIn("tokenStore.monogramCredentials()", backend)
        self.assertIn("TokenStore::class.java", repository)
        self.assertIn("@EncryptedPrefs private val prefs", token_store)
        self.assertIn('putString("monogram_api_id"', token_store)
        self.assertIn('putString("monogram_api_hash"', token_store)
        self.assertIn("PasswordVisualTransformation()", settings)
        self.assertIn("apiCredentialsReady", settings)
        self.assertIn("resetForCredentials()", backend)

    def test_gradle_retry_classifies_dependency_outages_not_compile_failures(self):
        import subprocess
        shell = (ROOT / "scripts" / "build_monogram_native.sh").read_text()
        classifier = shell.split("monogram_gradle_retryable() {", 1)[1].split("\n}", 1)[0]
        function = "monogram_gradle_retryable() {" + classifier + "\n}"
        cases = [
            ("Could not resolve all artifacts for configuration 'classpath'.\nReceived status code 429 from server", True),
            ("Could not resolve all artifacts for configuration 'classpath'.\nCould not find org.jetbrains.kotlin:kotlin-reflect:2.4.21.", True),
            ("Plugin Repositories (could not resolve plugin artifact 'p:v')", True),
            ("e: file:///app.kt:1 Unresolved reference", False),
            ("> Task :app:compileDebugKotlin FAILED\nCould not resolve all artifacts for configuration 'classpath'.", False),
            ("error[E0308]: mismatched types", False),
            ("APK size delta exceeds limit", False),
        ]
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "build.log"
            for message, retry in cases:
                with self.subTest(message=message):
                    log.write_text(message)
                    result = subprocess.run(["bash", "-c", function + '\nmonogram_gradle_retryable "$1"', "bash", str(log)], check=False)
                    self.assertEqual(result.returncode == 0, retry)

    def test_leave_channel_patch_is_pinned_and_native_only(self):
        shell = (ROOT / "scripts" / "build_monogram_native.sh").read_text()
        gradle = (ROOT / "app" / "build.gradle.kts").read_text()
        patch = (ROOT / "scripts" / "patch_monogram_leave.py").read_text()
        self.assertIn('patch=$patch_digest', shell)
        self.assertIn('patch_monogram_leave.py', gradle)
        self.assertIn('ChannelsLeaveChannelRequest', patch)
        self.assertIn('uniffi.monogram_mtproto.leaveChat(', patch)
        self.assertIn('mono_proto_client::dispatch::leave_chat', patch)

    def test_every_patched_upstream_file_gets_a_dated_gpl_modification_notice(self):
        import re
        patch = (ROOT / "scripts" / "patch_monogram_leave.py").read_text()
        self.assertRegex(patch, r'MODIFICATION_DATE = "\d{4}-\d{2}-\d{2}"')
        self.assertIn('NOTICE_MARKER = "Modified by Ambient TV, "', patch)
        # Idempotent: added only when the marker is absent.
        self.assertIn("if NOTICE_MARKER not in result:", patch)
        notices = patch[patch.index("MODIFICATIONS = {"):patch.index("def modification_notice")]
        patched = set(re.findall(r'^\w+ = "((?:native|vendor)/[^"]+)"$', patch, re.M))
        self.assertTrue(patched)
        for relative in patched:
            self.assertIn(f'"{relative}"', notices)

    def test_unofficial_client_notice_and_gpl_scope_are_documented(self):
        for values, text in (("values", "Unofficial client, uses the Telegram API."),
                             ("values-en", "Unofficial client, uses the Telegram API."),
                             ("values-de", "Inoffizieller Client, nutzt die Telegram-API.")):
            strings = (ROOT / "app/src/main/res" / values / "strings.xml").read_text()
            self.assertIn(f'<string name="monogram_unofficial_notice">{text}</string>', strings)
        settings = (ROOT / "app/src/main/java/com/ambient/tv/ui/settings/MonogramAccountSettings.kt").read_text()
        self.assertIn("R.string.monogram_unofficial_notice", settings)
        self.assertIn("Unofficial client, uses the Telegram API.", (ROOT / "README.md").read_text())
        self.assertIn("Inoffizieller Client, nutzt die Telegram-API.", (ROOT / "README.de.md").read_text())
        self.assertIn("GPL-3.0-only", (ROOT / "README.md").read_text())
        self.assertIn("Unofficial client, uses the Telegram API.",
                      (ROOT / "docs/monogram-integration.md").read_text())

    def test_monogram_is_pinned_to_a_release_tag_with_a_verified_commit(self):
        import re
        props = (ROOT / "gradle" / "external-versions.properties").read_text()
        shell = (ROOT / "scripts" / "build_monogram_native.sh").read_text()
        gradle = (ROOT / "app" / "build.gradle.kts").read_text()
        updater = (ROOT / "scripts" / "update_monogram_pin.py").read_text()
        self.assertRegex(props, r"(?m)^MONOGRAM_VERSION=v?\d+(\.\d+)+$")
        self.assertRegex(props, r"(?m)^MONOGRAM_REF=[0-9a-f]{40}$")
        self.assertRegex(props, r"(?m)^MONOGRAM_MONO_RS_REF=[0-9a-f]{40}$")
        # The tag is fetched (not a bare commit) and a moved tag fails the build.
        self.assertIn('"+refs/tags/$version:refs/tags/$version"', shell)
        self.assertIn('[[ "$tag_commit" == "$ref" ]]', shell)
        self.assertIn('[[ "$submodule_commit" == "$mono_rs_ref" ]]', shell)
        self.assertNotIn('fetch --depth=1 origin "$ref"', shell)
        self.assertIn("version=%s", shell)
        self.assertIn('"version=${externalVersion("MONOGRAM_VERSION")}"', gradle)
        # Pin updates follow GitHub releases, pre-releases included, never a branch head.
        self.assertIn("/releases", updater)
        self.assertNotIn("commits/develop", updater)

    def test_latest_release_includes_pre_releases_but_not_drafts(self):
        spec = importlib.util.spec_from_file_location(
            "monogram_pin", ROOT / "scripts" / "update_monogram_pin.py")
        pin = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(pin)
        releases = [
            {"tag_name": "0.4.2", "prerelease": True, "draft": False, "published_at": "2026-10-17T10:19:53Z"},
            {"tag_name": "0.5.0", "prerelease": False, "draft": True, "published_at": None},
            {"tag_name": "0.4.3", "prerelease": True, "draft": False, "published_at": "2026-11-01T12:02:16Z"},
        ]
        self.assertEqual("0.4.3", pin.latest_release(releases)["tag_name"])

    def test_resolve_latest_reads_release_commit_submodule_and_rustls(self):
        spec = importlib.util.spec_from_file_location(
            "monogram_pin_resolve", ROOT / "scripts" / "update_monogram_pin.py")
        pin = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(pin)
        commit, mono_rs = "a" * 40, "b" * 40

        def fake_json(url):
            if url.endswith("/releases?per_page=30"):
                return [{"tag_name": "0.4.3", "prerelease": True, "draft": False,
                         "published_at": "2026-11-01T12:02:16Z"}]
            if "/git/ref/tags/" in url:
                return {"object": {"type": "commit", "sha": commit}}
            if "vendor/mono-rs" in url:
                return {"type": "submodule", "sha": mono_rs}
            raise AssertionError(url)

        lock = b'name = "rustls-platform-verifier-android"\nversion = "0.2.0"\n'
        with mock.patch.object(pin, "get_json", side_effect=fake_json), \
             mock.patch.object(pin, "get", return_value=lock) as fetch:
            pins, meta = pin.resolve_latest()
        fetch.assert_called_once()
        self.assertIn("/native/Cargo.lock", fetch.call_args.args[0])
        self.assertEqual({
            "MONOGRAM_VERSION": "0.4.3",
            "MONOGRAM_REF": commit,
            "MONOGRAM_MONO_RS_REF": mono_rs,
            "MONOGRAM_RUSTLS_PLATFORM_VERIFIER_VERSION": "0.2.0",
        }, pins)
        self.assertEqual({"kind": "pre-release", "published_at": "2026-11-01T12:02:16Z"}, meta)

    def test_unused_sticker_qr_and_waveform_native_code_is_pruned(self):
        shell = (ROOT / "scripts" / "build_monogram_native.sh").read_text()
        patch = (ROOT / "scripts" / "patch_monogram_leave.py").read_text()
        # The media-only build retains core MTProto/UniFFI but not the sticker
        # renderer, the separate native QR stack or audio-waveform helpers.
        self.assertIn("vendor/mono-rs", shell)
        self.assertNotIn("vendor/tlottie vendor/mono-rs", shell)
        # Found by name, so an upstream version bump or reordering does not break the build.
        self.assertIn('UNUSED_CRATES = ("flate2", "openh264", "rxing", "tlottie")', patch)
        self.assertIn('UNUSED_RUST_MODULES = ("lottie", "picker_video", "qr", "vpx", "waveform")', patch)
        self.assertIn("PickerH264.kt", patch)
        self.assertIn("LottieNative.kt", patch)
        self.assertIn("VpxNative.kt", patch)
        self.assertIn("has an unknown form", patch)

    def test_full_release_includes_monogram_by_default(self):
        shell = (ROOT / "build.sh").read_text()
        release = shell.split("build_release() {", 1)[1].split("gen_keystore()", 1)[0]
        self.assertIn('[[ -z "${MONOGRAM_NATIVE+x}" ]]', release)
        self.assertLess(release.index("export MONOGRAM_NATIVE=1"), release.index("ensure_monogram_native"))
        self.assertIn('-PMONOGRAM_NATIVE="$MONOGRAM_NATIVE"', release)
        self.assertEqual(shell.count("export MONOGRAM_NATIVE=1"), 1)
        self.assertEqual(shell.count('-PMONOGRAM_NATIVE="$MONOGRAM_NATIVE"'), 1)

    def test_opt_in_and_native_module_only_build_graph(self):
        gradle = (ROOT / "app" / "build.gradle.kts").read_text()
        shell = (ROOT / "scripts" / "build_monogram_native.sh").read_text()
        self.assertIn('orElse("0").get()', gradle)
        self.assertIn('if (monogramEnabled) {', gradle)
        self.assertIn('sourceSets.getByName("main").java.directories.add("src/monogram/java")', gradle)
        self.assertIn('sourceSets.getByName("main").kotlin.directories.add("src/monogram/java")', gradle)
        self.assertNotIn('.srcDir(', gradle)
        self.assertIn('**/mips/libjnidispatch.so', gradle)
        self.assertIn(':native:mtproto:assembleRelease', shell)
        self.assertNotIn(':native:markup:assemble', shell)
        self.assertNotIn(':app:assemble', shell)
        self.assertNotIn(':network:bridge:assemble', shell)


if __name__ == "__main__":
    unittest.main()
