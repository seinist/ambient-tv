"""Regression coverage for interrupted signed channel index promotion."""
import base64
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from core_release_incremental import index_matches_release, plan_index_repair, prepare_index_repair


class IndexRepairTest(unittest.TestCase):
    def setUp(self):
        self.profile = "optimized"
        self.tag = "core-experiments-optimized--20261130-123-1"
        self.entry = {"core": "mgba", "abi": "arm64-v8a"}
        self.record = {"tag": self.tag, "entry": self.entry}
        self.manifest = json.dumps({"version": 1, "tag": self.tag, "profile": self.profile,
                                    "created": "2026-11-30T12:00:00Z", "cores": []}).encode()
        self.signature = b"signature fixture"
        self.identity = {"tag": self.tag, "manifest_sha256": hashlib.sha256(self.manifest).hexdigest(),
                         "signature_sha256": hashlib.sha256(self.signature).hexdigest()}
        self.result = {"publish": False, "matrix": {"include": []}, "reuse": [self.record], "total": 1}

    def response(self, manifest=None, signature=None):
        def enc(data):
            return base64.b64encode(data).decode()
        return json.dumps({
            "manifest": enc(self.manifest if manifest is None else manifest),
            "signature": enc(self.signature if signature is None else signature)})

    def test_exact_index_payload_not_just_tag(self):
        refs = json.dumps([{"ref": "refs/heads/core-index-optimized", "object": {"sha": "a"*40}}])
        for payload, expected in ((self.response(), True), (self.response(b"other"), False),
                                  (self.response(signature=b"other"), False), ('{"manifest":"!"}', False),
                                  ("null", False), ("not JSON", False)):
            with self.subTest(payload=payload), patch("core_release_incremental.gh", side_effect=[refs, payload]) as gh:
                self.assertEqual(index_matches_release("owner/repo", self.profile, self.identity), expected)
                self.assertIn("ref=" + "a"*40, gh.call_args.args[-1])
                self.assertIn("Accept: application/vnd.github.raw+json", gh.call_args.args)
        with patch("core_release_incremental.gh", return_value="[]"):
            self.assertFalse(index_matches_release("owner/repo", self.profile, self.identity))
        with patch("core_release_incremental.gh", side_effect=OSError("network")):
            with self.assertRaises(OSError):
                index_matches_release("owner/repo", self.profile, self.identity)

    def test_only_unchanged_public_complete_snapshot_is_repaired(self):
        with patch("core_release_incremental.index_matches_release", return_value=False) as matches:
            repair = plan_index_repair("owner/repo", self.profile, self.result, self.identity)
            self.assertEqual(repair, dict(self.result, publish=True, repair_index=self.identity))
            self.assertFalse(self.result["publish"])
            matches.assert_called_once()
            for profile, result in (("citra-arm64-jit", self.result), (self.profile, dict(self.result, publish=True))):
                self.assertIs(plan_index_repair("owner/repo", profile, result, self.identity), result)
            matches.assert_called_once()
            for incomplete in (dict(self.result, total=2), dict(self.result, reuse=[dict(self.record, tag="old")]),
                               dict(self.result, matrix={"include": [self.entry]})):
                with self.assertRaisesRegex(ValueError, "complete unchanged"):
                    plan_index_repair("owner/repo", self.profile, incomplete, self.identity)
        with patch("core_release_incremental.index_matches_release", return_value=True):
            self.assertIs(plan_index_repair("owner/repo", self.profile, self.result, self.identity), self.result)

    def test_repair_revalidates_snapshot_and_exact_download(self):
        def history(repo, profile, desired, root, latest_identity):
            latest_identity.update(self.identity)
            return {("mgba", "arm64-v8a"): self.record}, {("mgba", "arm64-v8a")}
        def download(*args):
            target = Path(args[args.index("--dir")+1])
            (target / "manifest.json").write_bytes(self.manifest)
            (target / "manifest.json.sig").write_bytes(self.signature)
        with tempfile.TemporaryDirectory() as temp, \
                patch("core_release_incremental.signed_history", side_effect=history), \
                patch("core_release_incremental.stage_reuse") as stage, \
                patch("core_release_incremental.gh", side_effect=download):
            target = Path(temp) / "index"
            prepare_index_repair("owner/repo", self.profile, self.identity, [self.record], target)
            self.assertEqual((target / "manifest.json").read_bytes(), self.manifest)
            stage.assert_called_once()
            with self.assertRaisesRegex(ValueError, "changed since"):
                prepare_index_repair("owner/repo", self.profile, dict(self.identity, tag="old"), [self.record], target)
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                prepare_index_repair("owner/repo", self.profile, self.identity, [self.record]*2, target)
            stage.assert_called_once()
            # A second download that differs from the signed planning bytes is rejected.
            def tampered(*args):
                download(*args)
                (target / "manifest.json.sig").write_bytes(b"tampered")
            with patch("core_release_incremental.gh", side_effect=tampered):
                with self.assertRaisesRegex(ValueError, "payload changed"):
                    prepare_index_repair("owner/repo", self.profile, self.identity, [self.record], target)


    def test_exact_digests_do_not_bypass_current_client_admission(self):
        refs = json.dumps([{"ref": "refs/heads/core-index-optimized", "object": {"sha": "a"*40}}])
        valid = json.loads(self.manifest)
        with patch("core_release_incremental.gh", side_effect=[refs, self.response()]):
            self.assertFalse(index_matches_release("owner/repo", self.profile, dict(self.identity, tag="other")))
        for malformed in (dict(valid, cores=None), dict(valid, created=None),
                          dict(valid, extra="\ud800"), dict(valid, extra={"x"*1025: 1})):
            raw = json.dumps(malformed).encode()
            identity = dict(self.identity, manifest_sha256=hashlib.sha256(raw).hexdigest())
            with patch("core_release_incremental.gh", side_effect=[refs, self.response(manifest=raw)]):
                self.assertFalse(index_matches_release("owner/repo", self.profile, identity))
        with patch("core_channel_index.MAX_INDEX_BYTES", 1), \
             patch("core_release_incremental.gh", side_effect=[refs, self.response()]):
            self.assertFalse(index_matches_release("owner/repo", self.profile, self.identity))


if __name__ == "__main__":
    unittest.main()
