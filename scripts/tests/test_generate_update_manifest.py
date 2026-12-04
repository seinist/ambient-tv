import sys
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import generate_update_manifest as manifest


class SigningCertificateTest(unittest.TestCase):
    def test_legacy_signer(self):
        digest = "a" * 64
        self.assertEqual(manifest.signing_certificates(
            f"Signer #1 certificate SHA-256 digest: {digest}\n"), (digest,))

    def test_scheme_qualified_signer_from_distribution_build(self):
        digest = "e04de6d3d537bc65432d8fce846b22014c0ab9d9f90c85e30c19b3ef4056ed9d"
        self.assertEqual(manifest.signing_certificates(
            "Number of signers: 1\n"
            "V3.0 Signer: certificate DN: CN=Ambient TV Moonlight Verification\n"
            f"V3.0 Signer: certificate SHA-256 digest: {digest}\n"
            f"V3.0 Signer: public key SHA-256 digest: {'b' * 64}\n"), (digest,))

    def test_multiple_signers_and_duplicate_schemes(self):
        a, b = "a" * 64, "b" * 64
        signature = (
            f"V2 Signer #2: certificate SHA-256 digest: {b}\n"
            f"V2 Signer #1: certificate SHA-256 digest: {a.upper()}\n"
            f"V3.0 Signer: certificate SHA-256 digest: {a}\n"
        )
        self.assertEqual(manifest.signing_certificates(signature), (a, b))

    def test_no_certificate_does_not_accept_other_digests(self):
        self.assertEqual(manifest.signing_certificates(
            f"V3.0 Signer: public key SHA-256 digest: {'a' * 64}\n"
            f"V3.0 Signer: certificate SHA-256 digest: {'b' * 63}\n"
            f"Source Stamp Signer certificate SHA-256 digest: {'c' * 64}\n"), ())

    def test_different_signing_identities_still_fail(self):
        a = ("com.ambient.tv", 451, "1.0.451", 29, ("a" * 64,))
        b = ("com.ambient.tv", 451, "1.0.451", 29, ("b" * 64,))
        with mock.patch.object(manifest, "inspect_apk", side_effect=[
            (a, {"abi": "arm64-v8a", "name": "a.apk"}),
            (b, {"abi": "x86", "name": "b.apk"}),
        ]):
            with self.assertRaisesRegex(ValueError, "signing identities"):
                manifest.generate([Path("a.apk"), Path("b.apk")],
                                  "aapt2", "apksigner", ["arm64-v8a", "x86"])


    def test_full_manifest_is_unchanged_and_modular_names_its_packaging(self):
        identity = ("com.ambient.tv", 451, "1.0.451", 29, ("a" * 64,))
        apk = {"abi": "arm64-v8a", "name": "a.apk", "size": 1, "sha256": "a" * 64}
        with mock.patch.object(manifest, "inspect_apk", return_value=(identity, dict(apk))):
            full = manifest.generate([Path("a.apk")], "aapt2", "apksigner", ["arm64-v8a"])
        self.assertNotIn("packaging", full)
        self.assertEqual(["schemaVersion", "packageName", "versionCode", "versionName", "minSdk", "apks"], list(full))
        with mock.patch.object(manifest, "inspect_apk", return_value=(identity, dict(apk))):
            modular = manifest.generate([Path("a.apk")], "aapt2", "apksigner", ["arm64-v8a"], "modular")
        self.assertEqual("modular", modular["packaging"])

if __name__ == "__main__":
    unittest.main()
