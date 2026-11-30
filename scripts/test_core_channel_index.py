import base64
import json
from pathlib import Path
import tempfile
import unittest
from core_channel_index import PROFILES, encode, publish, verified_payload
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
        manifest = b'{"version":1,"tag":"cores-20261130-1-1","profile":"baseline","created":"2026-11-30T00:00:00Z","cores":[]}'
        def payload(signature):
            return json.dumps({"manifest": base64.b64encode(manifest).decode(),
                               "signature": base64.b64encode(signature).decode()})
        previous, incoming = payload(b"previous-signature"), payload(b"new-signature")
        verified = (json.loads(manifest), "same timestamp", manifest)
        ref = "refs/heads/core-index-baseline"
        old = "a" * 40
        with patch("core_channel_index.encode", return_value=incoming.encode()), \
             patch("core_channel_index.verified_payload", return_value=verified) as verify, \
             patch("core_channel_index.git", side_effect=[old + "\t" + ref, "", old, str(len(previous)), previous]) as git:
            publish(Path("unused"), "baseline")
            self.assertEqual(verify.call_count, 2)
            verify.assert_any_call(incoming.encode(), "baseline")
            verify.assert_any_call(previous, "baseline")
            self.assertEqual(git.call_count, 5)  # No new blob, tree, commit or push.

    def test_ambiguous_channel_json_rejected(self):
        valid = b'{"version":1,"tag":"cores-20261130-1-1","profile":"baseline","created":"2026-11-30T00:00:00Z"}'
        malformed = [
            valid.replace(b'"version":1', b'"version":2,"version":1'),
            valid.replace(b'"version":1', b'"version":1,"\\u0076ersion":1'),
            valid[:-1] + b',"cores":[{"id":"a","id":"b"}]}',
            *(valid[:-1] + b',"value":' + x + b'}' for x in (b'NaN', b'Infinity', b'-Infinity')),
            valid.decode().encode("utf-16"),
            valid.decode().encode("utf-32"),
            b'\xef\xbb\xbf' + valid,
            valid[:-1] + b',"value":"\xff"}',
        ]
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path/"manifest.json.sig").write_bytes(b"sig")
            for raw in malformed:
                with self.subTest(raw=raw):
                    (path/"manifest.json").write_bytes(raw)
                    with self.assertRaises(ValueError):
                        encode(path, "baseline")
                    envelope = json.dumps({"manifest": base64.b64encode(raw).decode(),
                                           "signature": base64.b64encode(b"sig").decode()})
                    with patch("core_channel_index.subprocess.run") as verify:
                        with self.assertRaises(ValueError):
                            verified_payload(envelope, "baseline")
                        verify.assert_called_once()
            (path/"manifest.json").write_bytes(valid)
            payload = encode(path, "baseline")
            for raw in (payload.decode().encode("utf-16"),
                        payload.replace(b'"manifest":', b'"manifest":"discarded","manifest":'),
                        payload.replace(b'"signature":', b'"signature":"discarded","signature":')):
                with self.subTest(envelope=raw), patch("core_channel_index.subprocess.run") as verify:
                    with self.assertRaises(ValueError):
                        verified_payload(raw, "baseline")
                    verify.assert_not_called()
            with patch("core_channel_index.subprocess.run"):
                self.assertEqual(verified_payload(payload, "baseline")[2], valid)

    def test_wire_and_structure_limits(self):
        from core_channel_index import validate_index_structure, MAX_INDEX_BYTES
        for value in ({"a": "😀"}, {"😀" * 512: 1}, {"a": [0]}):
            validate_index_structure(value)
        for value in ({"a": "\ud800"}, {"\udc00": 0}, {"😀" * 513: 1},
                      {"k" + str(i): 0 for i in range(16_385)}):
            with self.assertRaises(ValueError):
                validate_index_structure(value)
        def nested(count):
            value = 0
            for _ in range(count):
                value = [value]
            return {"a": value}
        validate_index_structure(nested(63))
        with self.assertRaises(ValueError):
            validate_index_structure(nested(64))
        with patch("core_channel_index.subprocess.run") as verify:
            with self.assertRaisesRegex(ValueError, "size limit"):
                verified_payload(b" " * (MAX_INDEX_BYTES + 1), "baseline")
            verify.assert_not_called()
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp)
            (path / "manifest.json.sig").write_bytes(b"sig")
            manifest = {"tag": "cores-1", "profile": "baseline", "extra": "a" * (MAX_INDEX_BYTES * 3 // 4)}
            (path / "manifest.json").write_text(json.dumps(manifest))
            with self.assertRaisesRegex(ValueError, "size limit"):
                encode(path, "baseline")
