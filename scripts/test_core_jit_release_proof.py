"""JIT app-process evidence must come from the final successful result."""
import unittest

from validate_core_device_matrix import parse_app_process_evidence


class AppProcessEvidenceTest(unittest.TestCase):
    sha = "a" * 64
    comparison = {"page_size": 16384, "warmup_frames": 300, "measured_frames": 1800}
    evidence = ("CORE APP EVIDENCE sha=" + sha
                + " page_size=16384 renderer=auto frames=2110 rewind=true state=true"
                " input_frames=2100 audio_frames=96000 nonzero_audio_frames=95000")
    success = "INSTRUMENTATION_RESULT: stream=CORE APP PROCESS AUDIT PASSED"
    code = "INSTRUMENTATION_CODE: -1"

    def parse(self, *lines):
        return parse_app_process_evidence("\n".join(lines), self.sha, "auto", self.comparison)

    def test_final_result_with_repeated_live_status(self):
        actual = self.parse("INSTRUMENTATION_STATUS: stream=" + self.evidence,
                            "INSTRUMENTATION_STATUS_CODE: 0", self.success,
                            self.evidence, "", self.code, "")
        self.assertEqual(actual, {"page_size": 16384, "frames": 2110, "input_frames": 2100,
                                  "audio_frames": 96000, "nonzero_audio_frames": 95000})

    def test_status_alone_failed_or_ambiguous_finish(self):
        for lines in (
            (self.evidence, self.success, self.code),
            (self.success, self.evidence, "INSTRUMENTATION_CODE: 0"),
            (self.success, self.evidence, self.evidence, self.code),
            (self.success, self.evidence, self.success, self.code),
            (self.success, self.evidence, self.code, "INSTRUMENTATION_CODE: 0"),
            (self.success, self.evidence, self.code, "FAIL: teardown"),
            ("INSTRUMENTATION_STATUS: stream=" + self.evidence.replace("frames=2110", "frames=2111"),
             self.success, self.evidence, self.code),
        ):
            with self.subTest(lines=lines), self.assertRaises(ValueError):
                self.parse(*lines)

    def test_full_line_and_workload_binding(self):
        for bad in (
            "prefix " + self.evidence, self.evidence + " suffix",
            self.evidence.replace(self.sha, "b" * 64),
            self.evidence.replace("16384", "4096"),
            self.evidence.replace("renderer=auto", "renderer=vulkan"),
            self.evidence.replace("frames=2110", "frames=9"),
            self.evidence.replace("input_frames=2100", "input_frames=2099"),
            self.evidence.replace("nonzero_audio_frames=95000", "nonzero_audio_frames=0"),
            self.evidence.replace("audio_frames=96000", "audio_frames=1"),
        ):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                self.parse(self.success, bad, self.code)


class JitPromotionEvidenceTest(unittest.TestCase):
    def setUp(self):
        import json
        from pathlib import Path
        import tempfile
        from unittest.mock import patch
        from test_core_device_qualification import ABIS, PIN
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        root = Path(self.directory.name)
        (root / "cores").mkdir()
        (root / "cores/cores.json").write_text(json.dumps({
            "abis": list(ABIS), "cores": [
                {"core": core, "commit": PIN, "abis": [ABIS[0]]}
                for core in ("citra2018", "yabause")]}))
        patcher = patch("validate_core_device_matrix.ROOT", root)
        patcher.start()
        self.addCleanup(patcher.stop)

    def fixture(self, core, jit):
        from test_core_device_qualification import ABIS, HASH, SHA, proof, summary
        from test_core_device_receipts import attach_receipts
        item = summary(1, ABIS[0], 16384, [core])
        item["jit_run_id"] = "30"
        record = item["results"][core]
        comparison = record["comparison"]
        record["profiles"].append(jit)
        comparison["profiles"][jit] = {
            "binary_sha256": HASH,
            "runs": [dict(row) for row in comparison["profiles"]["baseline"]["runs"]]}
        comparison["output_correctness"][jit] = proof(False)
        comparison["state_interchange"][jit] = proof(True)
        comparison["reverse_state_interchange"][jit] = {"baseline": proof(True), jit: proof(True)}
        # Release proofs require current runner receipts with independent captures per profile.
        attach_receipts(comparison, record["profiles"], f"jit/{core}")
        comparison["output_correctness"][jit]["jit_counters"] = {
            k: 1 for k in ("native_ticks_events", "jit_runs", "fastmem_mapped", "compiled_blocks",
                           "fastmem_blocks", "fastmem_direct_reads", "fastmem_direct_writes", "native_blocks")}
        item["app_process"] = {core: {
            "verified": True, "source_sha": SHA, "binary_sha256": HASH,
            "page_size": 16384, "fixture_sha256": HASH, "renderer": "auto",
            "non_debuggable": True, "input_frames": 60, "audio_frames": 1000,
            "nonzero_audio_frames": 900, "frames": 60, "apk_sha256": HASH, "test_apk_sha256": HASH}}
        return item

    def test_both_jit_candidates_recompute_qualification(self):
        from validate_core_device_matrix import JITS, jit_release_proof
        from test_core_device_qualification import SHA, HASH
        for core, jit in JITS.items():
            item = self.fixture(core, jit)
            with self.subTest(core=core):
                result = jit_release_proof(item, SHA, "1", jit)
                self.assertEqual(result["binary_sha256"], HASH)
                self.assertEqual(result["profile"], jit)
                self.assertEqual(result["build_report_sha256"], HASH)

    def test_summary_flags_cannot_replace_underlying_evidence(self):
        from validate_core_device_matrix import JITS, jit_release_proof
        from test_core_device_qualification import SHA
        for core, jit in JITS.items():
            for mutation in (
                lambda r, c, a: c["profiles"][jit]["runs"][0].update(p95_ms=300, p99_ms=400),
                lambda r, c, a: c["profiles"][jit]["runs"].pop(),
                lambda r, c, a: c["state_interchange"][jit].update(video_hash="0" * 16),
                lambda r, c, a: c["reverse_state_interchange"][jit][jit].update(state_loaded=False),
                lambda r, c, a: c["output_correctness"][jit].update(rewind_checked=3),
                lambda r, c, a: c["identity"].update(commit="0" * 40),
                lambda r, c, a: c["output_correctness"][jit]["jit_counters"].update(compiled_blocks=0),
                lambda r, c, a: a.update(renderer="unrecognized"),
            ):
                item = self.fixture(core, jit)
                record = item["results"][core]
                mutation(record, record["comparison"], item["app_process"][core])
                with self.subTest(core=core, mutation=mutation), self.assertRaises(ValueError):
                    jit_release_proof(item, SHA, "1", jit)


if __name__ == "__main__":
    unittest.main()
