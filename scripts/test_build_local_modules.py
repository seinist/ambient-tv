import argparse
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_local_modules as local  # noqa: E402
from lang_packs import Signer  # noqa: E402


def shared_library(directory: Path, soname: str, page_size: int = 16384) -> bytes:
    source = directory / "empty.c"
    source.write_text("int ambient_module_probe(void) { return 1; }\n")
    output = directory / soname
    subprocess.run(["gcc", "-shared", "-fPIC", "-nostdlib", f"-Wl,-z,max-page-size={page_size}",
                    f"-Wl,-soname,{soname}", "-o", str(output), str(source)],
                   check=True, capture_output=True)
    return output.read_bytes()


class BuildLocalModulesTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.key = self.root / "key.pem"
        subprocess.run(["openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", str(self.key)],
                       check=True, capture_output=True)
        self.public = self.root / "public.pem"
        subprocess.run(["openssl", "ec", "-in", str(self.key), "-pubout", "-out", str(self.public)],
                       check=True, capture_output=True)
        self.library = shared_library(self.root, "liblibrashader_capi.so")

    def tearDown(self):
        self.temp.cleanup()

    def apk(self, name, abis):
        path = self.root / name
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("classes.dex", b"dex")
            for abi in abis:
                archive.writestr(f"lib/{abi}/liblibrashader_capi.so", self.library)
                archive.writestr(f"lib/{abi}/libambient.so", b"not an engine")
        return path

    def args(self, apks, abis="arm64-v8a armeabi-v7a", only=None, version=7):
        return argparse.Namespace(
            apk=apks, abis=abis, output=self.root / "out", version=version, label="1.2.3.45-local",
            vlc_aar=None, monogram_dex_dir=None, smarttube_dex_dir=None, libretrodroid_dex_dir=None, only=only)

    def build(self, args):
        signer = Signer(key_pem=self.key)
        try:
            return local.build(args, signer)
        finally:
            signer.close()

    def test_stamped_bundles_share_full_apk_identity(self):
        stamp = local.module_version.new_stamp()
        apks = [self.apk("arm64.apk", ["arm64-v8a"]), self.apk("armv7.apk", ["armeabi-v7a"])]
        for apk in apks:
            with zipfile.ZipFile(apk, "a") as out:
                out.writestr(local.module_version.ASSET, f"{stamp}\n")
        for version in (7, stamp + 1):
            with self.assertRaisesRegex(ValueError, "differs from"):
                self.build(self.args(apks, version=version))
        bundles = self.build(self.args(apks, version=stamp))
        self.assertEqual(3, len(bundles))
        for bundle in bundles:
            with zipfile.ZipFile(bundle) as archive:
                manifest = json.loads(archive.read("manifest.json"))
                self.assertEqual({stamp}, {row["version"] for row in manifest["modules"]})

    def test_signed_bundle_per_module_and_abi(self):
        apks = [self.apk("arm64.apk", ["arm64-v8a"]), self.apk("armv7.apk", ["armeabi-v7a"])]
        bundles = self.build(self.args(apks))
        self.assertEqual([bundle.name for bundle in bundles], [
            "ambient-tv-modules-shaders-arm64-v8a-1.2.3.45-local.zip",
            "ambient-tv-modules-shaders-armeabi-v7a-1.2.3.45-local.zip",
            "ambient-tv-modules-shadertoy-any-1.2.3.45-local.zip"])
        # The Shadertoy presets: one ABI-independent asset package with its own catalog.
        with zipfile.ZipFile(bundles[2]) as archive:
            self.assertEqual(archive.namelist(), ["manifest.json", "manifest.json.sig", "shadertoy--any--baseline.zip"])
            catalog = json.loads(archive.read("manifest.json"))
            self.assertEqual(catalog["tag"], "modules-local-shadertoy-v7")
            (self.root / "assets.zip").write_bytes(archive.read("shadertoy--any--baseline.zip"))
        with zipfile.ZipFile(self.root / "assets.zip") as inner:
            names = inner.namelist()
        self.assertIn("assets/visualizer/shadertoy/presets.json", names)
        self.assertTrue(all(name.startswith("assets/visualizer/shadertoy/") for name in names))
        manifests = set()
        for bundle, abi in zip(bundles[:2], ("arm64-v8a", "armeabi-v7a")):
            with zipfile.ZipFile(bundle) as archive:
                names = archive.namelist()
                self.assertEqual(names[:2], ["manifest.json", "manifest.json.sig"])
                self.assertEqual(names[2:], [f"shaders--{abi}--baseline.zip"])
                self.assertTrue(all(info.compress_type == zipfile.ZIP_STORED for info in archive.infolist()))
                manifest = archive.read("manifest.json")
                signature = archive.read("manifest.json.sig")
                manifests.add(manifest)
                (self.root / "m").write_bytes(manifest)
                (self.root / "s").write_bytes(signature)
                verified = subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(self.public), "-signature",
                                           str(self.root / "s"), str(self.root / "m")], capture_output=True)
                self.assertEqual(verified.returncode, 0)
                package = archive.read(f"shaders--{abi}--baseline.zip")
            (self.root / "package.zip").write_bytes(package)
            with zipfile.ZipFile(self.root / "package.zip") as inner:
                contents = inner.namelist()
            self.assertIn("lib/liblibrashader_capi.so", contents)
            self.assertIn("licenses/notices.zip", contents)
            self.assertTrue(any(name.endswith(".slangp") for name in contents))
        # One catalog per module for all ABIs: every bundle of a module carries the same signed manifest.
        self.assertEqual(len(manifests), 1)
        catalog = json.loads(manifests.pop())
        self.assertEqual(catalog["tag"], "modules-local-shaders-v7")
        self.assertEqual({(entry["module"], entry["abi"], entry["version"]) for entry in catalog["modules"]},
                         {("shaders", "arm64-v8a", 7), ("shaders", "armeabi-v7a", 7)})
        summary = json.loads((self.root / "out/ambient-tv-modules-1.2.3.45-local.json").read_text())
        self.assertEqual(summary["modules"], [{"module": "shaders", "tag": "modules-local-shaders-v7", "bundles": [
            "ambient-tv-modules-shaders-arm64-v8a-1.2.3.45-local.zip",
            "ambient-tv-modules-shaders-armeabi-v7a-1.2.3.45-local.zip"]},
            {"module": "shadertoy", "tag": "modules-local-shadertoy-v7", "bundles": [
                "ambient-tv-modules-shadertoy-any-1.2.3.45-local.zip"]}])

    def test_unaligned_abi_is_left_out(self):
        apks = [self.apk("arm64.apk", ["arm64-v8a"]), self.apk("armv7.apk", ["armeabi-v7a"])]
        with zipfile.ZipFile(apks[1], "w") as archive:
            archive.writestr("lib/armeabi-v7a/liblibrashader_capi.so",
                             shared_library(self.root, "liblibrashader_capi.so", page_size=4096))
        bundles = self.build(self.args(apks))
        self.assertEqual([bundle.name for bundle in bundles], ["ambient-tv-modules-shaders-arm64-v8a-1.2.3.45-local.zip",
                                                               "ambient-tv-modules-shadertoy-any-1.2.3.45-local.zip"])
        with zipfile.ZipFile(bundles[0]) as archive:
            catalog = json.loads(archive.read("manifest.json"))
        self.assertEqual([entry["abi"] for entry in catalog["modules"]], ["arm64-v8a"])
        summary = json.loads((self.root / "out/ambient-tv-modules-1.2.3.45-local.json").read_text())
        self.assertEqual([(item["module"], item["abi"]) for item in summary["skipped"]], [("shaders", "armeabi-v7a")])

    def test_rebuild_removes_stale_bundles(self):
        apks = [self.apk("arm64.apk", ["arm64-v8a"])]
        stale = self.root / "out/ambient-tv-modules-x86-old.zip"
        stale.parent.mkdir()
        stale.write_bytes(b"old")
        self.build(self.args(apks, abis="arm64-v8a"))
        self.assertFalse(stale.exists())

    def test_rejects_inconsistent_inputs(self):
        arm64 = self.apk("arm64.apk", ["arm64-v8a"])
        with self.assertRaisesRegex(ValueError, "exactly one Full APK per ABI"):
            self.build(self.args([arm64, self.apk("again.apk", ["arm64-v8a"])], abis="arm64-v8a"))
        with self.assertRaisesRegex(ValueError, "cover"):
            self.build(self.args([arm64]))
        with self.assertRaisesRegex(ValueError, "unknown modules"):
            self.build(self.args([arm64], abis="arm64-v8a", only="shaders,nonsense"))
        with self.assertRaisesRegex(ValueError, "not built"):
            self.build(self.args([arm64], abis="arm64-v8a", only="mpv"))
        with self.assertRaisesRegex(ValueError, "invalid version"):
            self.build(self.args([arm64], abis="arm64-v8a", version=0))
        partial = self.apk("partial.apk", ["armeabi-v7a"])
        with zipfile.ZipFile(partial, "a") as archive:
            archive.writestr("lib/x86/libambient.so", b"x")
        with self.assertRaisesRegex(ValueError, "only built for"):
            self.build(self.args([arm64, partial], abis="arm64-v8a armeabi-v7a x86"))

    def test_no_engine(self):
        path = self.root / "plain.apk"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("lib/arm64-v8a/libambient.so", b"x")
        with self.assertRaisesRegex(ValueError, "no module engine"):
            self.build(self.args([path], abis="arm64-v8a"))


    def keystore(self, name, dname):
        path = self.root / name
        subprocess.run(["keytool", "-genkeypair", "-noprompt", "-keystore", str(path), "-storetype", "PKCS12",
                        "-storepass", "secret1", "-keypass", "secret1", "-alias", "key", "-keyalg", "EC",
                        "-groupname", "secp256r1", "-validity", "1", "-dname", dname], check=True, capture_output=True)
        return path

    def run_cli(self, *args):
        env = dict(__import__("os").environ, AMBIENT_TV_KEYSTORE_PASSWORD="secret1", AMBIENT_TV_KEY_PASSWORD="secret1")
        return subprocess.run([sys.executable, str(Path(local.__file__)), *args], capture_output=True, text=True, env=env)

    @unittest.skipUnless(__import__("shutil").which("keytool"), "keytool required")
    def test_cli_signs_only_with_a_release_keystore(self):
        apk = self.apk("arm64.apk", ["arm64-v8a"])
        common = ["--apk", str(apk), "--abis", "arm64-v8a", "--output", str(self.root / "cli"),
                  "--version", "3", "--label", "test", "--alias", "key"]
        debug = self.run_cli(*common, "--keystore", str(self.keystore("debug.p12", "CN=Android Debug, O=Android, C=US")))
        self.assertNotEqual(0, debug.returncode)
        self.assertIn("Android debug key", debug.stderr)
        self.assertFalse((self.root / "cli").exists())
        no_pem = self.run_cli(*common, "--key-pem", str(self.key))
        self.assertNotEqual(0, no_pem.returncode)
        release = self.run_cli(*common, "--keystore", str(self.keystore("release.p12", "CN=Ambient TV, O=seinist")))
        self.assertEqual(0, release.returncode, release.stderr)
        self.assertTrue((self.root / "cli/ambient-tv-modules-shaders-arm64-v8a-test.zip").is_file())

if __name__ == "__main__":
    unittest.main()
