import base64
import json
from pathlib import Path
import tempfile
import unittest
from core_channel_index import PROFILES, encode, publish
from unittest.mock import patch

class ChannelIndexTest(unittest.TestCase):
    def test_exact_signed_bytes_are_preserved(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)
            raw=b'{"version":1,"tag":"cores-20261128-1-1","profile":"baseline","cores":[]}\n'
            (path/"manifest.json").write_bytes(raw)
            (path/"manifest.json.sig").write_bytes(b"sig")
            result=json.loads(encode(path,"baseline"))
            self.assertEqual(base64.b64decode(result["manifest"]),raw)
            self.assertEqual(base64.b64decode(result["signature"]),b"sig")
            with self.assertRaises(ValueError):
                encode(path,"optimized")

    def test_only_three_public_channels(self):
        self.assertEqual(PROFILES, {"baseline", "optimized", "optimized-a57"})
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path/"manifest.json.sig").write_bytes(b"sig")
            for profile in PROFILES:
                prefix = "cores-" if profile == "baseline" else "core-experiments-"+profile+"--"
                raw = json.dumps({"tag": prefix+"20261130-1-1", "profile": profile}).encode()
                (path/"manifest.json").write_bytes(raw)
                self.assertEqual(base64.b64decode(json.loads(encode(path, profile))["manifest"]), raw)
            for profile in ("citra-arm64-jit", "yabause-arm64-jit", "o3", "thinlto",
                            "core-hotpaths", "pgo-use", "pgo-generate", "tune-a57",
                            "picodrive-sh2", "snes9x2010-threaded", "unknown"):
                with self.subTest(profile=profile):
                    raw = json.dumps({"tag": "core-experiments-"+profile+"--20261130-1-1",
                                      "profile": profile}).encode()
                    (path/"manifest.json").write_bytes(raw)
                    with patch("core_channel_index.subprocess.run") as verify, patch("core_channel_index.git") as git:
                        with self.assertRaisesRegex(ValueError, "not publishable"):
                            publish(path, profile)
                        verify.assert_not_called()
                        git.assert_not_called()

    def test_authenticated_same_manifest_with_distinct_signature_is_idempotent(self):
        manifest = b'{"version":1,"tag":"cores-20261130-1-1","profile":"baseline"}'
        def payload(signature):
            return json.dumps({"manifest": base64.b64encode(manifest).decode(),
                               "signature": base64.b64encode(signature).decode()})
        previous, incoming = payload(b"previous-signature"), payload(b"new-signature")
        verified = (json.loads(manifest), "same timestamp", manifest)
        ref = "refs/heads/core-index-baseline"
        old = "a" * 40
        with patch("core_channel_index.encode", return_value=incoming.encode()), \
             patch("core_channel_index.verified_payload", return_value=verified) as verify, \
             patch("core_channel_index.git", side_effect=[old + "\t" + ref, "", old, previous]) as git:
            publish(Path("unused"), "baseline")
            self.assertEqual(verify.call_count, 2)
            verify.assert_any_call(incoming.encode(), "baseline")
            verify.assert_any_call(previous, "baseline")
            self.assertEqual(git.call_count, 4)  # No new blob, tree, commit or push.
