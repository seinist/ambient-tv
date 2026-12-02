"""Regression coverage for current device receipt qualification."""
import copy
import hashlib
import unittest
from core_device_qualification import ABIS, JITS, qualify, validate_capture_receipts
from test_core_device_qualification import CATALOG, SHA, summary


def make_digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def attach_receipts(comparison, selected, salt, interchange=True):
    receipts = {}
    comparison["capture_evidence_sha256"] = receipts
    timing = comparison["measured_timing_sha256"] = make_digest("timing")
    reports = {p: comparison["profiles"][p]["runs"][0]["build_report_sha256"] for p in selected}

    def receipt(name, profile, row, replay=False, export=False, state_input=None):
        data = {file: make_digest(salt + "/" + name + "/" + file)
                for file in ("metadata.json", "capture-summary.json", "capture.csv", "capture-thermal.csv")}
        data["build.json"] = reports[profile]
        for field, file in (("trace_sha256", "capture.csv"), ("thermal_sha256", "capture-thermal.csv"),
                            ("build_report_sha256", "build.json")):
            row[field] = data[file]
        if replay:
            data["capture-output.json"] = make_digest(salt + "/" + name + "/proof")
            row.update(output_proof_sha256=data["capture-output.json"], timing_sha256=timing,
                       state_input_sha256=state_input, state_loaded=state_input is not None)
            if export:
                data["capture-state.bin"] = make_digest(salt + "/" + name + "/state")
                row["state_output_sha256"] = data["capture-state.bin"]
            if profile in JITS.values():
                data["jit-counters.txt"] = make_digest(salt + "/" + name + "/jit")
                row["jit_counters"] = {"compiled_blocks": 4}
        receipts[name] = data

    for p in selected:
        for index, row in zip(comparison["rounds"], comparison["profiles"][p]["runs"], strict=True):
            receipt(f"round-{index:02d}-{p}", p, row)
        receipt("verify-" + p, p, comparison["output_correctness"][p], replay=True, export=interchange)
    if interchange:
        baseline_state = comparison["output_correctness"]["baseline"]["state_output_sha256"]
        for p in selected:
            receipt("restore-" + p, p, comparison["state_interchange"][p], replay=True, state_input=baseline_state)
            if p != "baseline":
                state = comparison["output_correctness"][p]["state_output_sha256"]
                pair = comparison["reverse_state_interchange"][p]
                receipt("restore-own-" + p, p, pair[p], replay=True, state_input=state)
                receipt("restore-base-from-" + p, "baseline", pair["baseline"], replay=True, state_input=state)
    else:
        comparison.pop("state_interchange", None)
        comparison.pop("reverse_state_interchange", None)
    return comparison


def current_summary(run=1, abi=ABIS[0], page=4096, cores=None, interchange=True):
    item = summary(run, abi, page, cores or ["all"])
    for core, record in item["results"].items():
        attach_receipts(record["comparison"], record["profiles"], f"{run}/{core}", interchange)
        if not interchange:
            record.update(state_validation="limited", state_validation_limitation="No state support")
    return item


class DeviceReceiptTests(unittest.TestCase):
    def checked(self, item):
        return qualify(CATALOG, [item], SHA, "10", "20", require_receipts=True)

    def test_inventory_and_retained_evidence(self):
        for abi in ABIS:
            for interchange in (True, False):
                item = current_summary(abi=abi, interchange=interchange)
                record = item["results"]["all"]
                comparison = record["comparison"]
                n = len(record["profiles"])
                verified = validate_capture_receipts(comparison, record["profiles"])
                self.assertEqual(len(verified), 4*n + (3*n-2 if interchange else 0))
                retained = self.checked(item)["coverage"][0]["run_evidence"][0]
                self.assertEqual(retained["capture_evidence_sha256"], verified)
                self.assertEqual(retained["replay_provenance"]["verify-baseline"]["output_proof_sha256"],
                                 verified["verify-baseline"]["capture-output.json"])
                comparison["capture_evidence_sha256"].clear()
                self.assertTrue(retained["capture_evidence_sha256"])

    def test_every_file_and_capture_is_required(self):
        original = current_summary()
        for name, receipt in original["results"]["all"]["comparison"]["capture_evidence_sha256"].items():
            for file in receipt:
                with self.subTest(name=name, file=file):
                    item = copy.deepcopy(original)
                    item["results"]["all"]["comparison"]["capture_evidence_sha256"][name].pop(file)
                    with self.assertRaises(ValueError):
                        self.checked(item)
            item = copy.deepcopy(original)
            item["results"]["all"]["comparison"]["capture_evidence_sha256"].pop(name)
            with self.assertRaises(ValueError):
                self.checked(item)

    def test_replay_linkage_rejects_mismatches(self):
        mutations = (
            lambda c: c["profiles"]["baseline"]["runs"][0].update(trace_sha256="0"*64),
            lambda c: c["output_correctness"]["optimized"].update(thermal_sha256="0"*64),
            lambda c: c["output_correctness"]["optimized"].update(output_proof_sha256="0"*64),
            lambda c: c["output_correctness"]["optimized"].update(timing_sha256="0"*64),
            lambda c: c["output_correctness"]["optimized"].update(state_output_sha256="0"*64),
            lambda c: c["state_interchange"]["optimized"].update(state_input_sha256="0"*64),
            lambda c: c["state_interchange"]["optimized"].update(timing_sha256="0"*64),
            lambda c: c["reverse_state_interchange"]["optimized"]["baseline"].update(state_input_sha256="0"*64),
            lambda c: c["reverse_state_interchange"]["optimized"]["baseline"].update(timing_sha256="0"*64),
            lambda c: c["capture_evidence_sha256"].update(extra=c["capture_evidence_sha256"]["verify-baseline"]),
            lambda c: c.pop("capture_evidence_sha256"),
            lambda c: c.pop("measured_timing_sha256"),
        )
        for mutate in mutations:
            item = current_summary()
            mutate(item["results"]["all"]["comparison"])
            with self.assertRaises(ValueError):
                self.checked(item)

    def test_duplicate_replay_across_devices(self):
        a, b = current_summary(1), current_summary(2)
        first = a["results"]["all"]["comparison"]
        second = b["results"]["all"]["comparison"]
        duplicate = first["capture_evidence_sha256"]["verify-baseline"]["capture.csv"]
        second["capture_evidence_sha256"]["verify-baseline"]["capture.csv"] = duplicate
        second["output_correctness"]["baseline"]["trace_sha256"] = duplicate
        for items in ([a,b], [b,a]):
            with self.assertRaisesRegex(ValueError, "Repeated trace artifact"):
                qualify(CATALOG, items, SHA, "10", "20", require_receipts=True)

    def test_legacy_offline_not_current_receipt_qualified(self):
        old = summary(1, ABIS[0], 4096, ["all"])
        self.assertFalse(qualify(CATALOG, [old], SHA, "10", "20")["current_capture_receipts_complete"])
        with self.assertRaisesRegex(ValueError, "Missing current capture"):
            self.checked(old)

    def test_limited_rewind_still_requires_matching_state_output(self):
        item = current_summary()
        record = item["results"]["all"]
        record.update(state_validation="limited", state_validation_limitation="Rewind unsupported")
        retained = self.checked(item)["coverage"][0]["run_evidence"][0]
        self.assertIn("restore-optimized", retained["replay_provenance"])
        self.assertFalse(self.checked(item)["full_state_coverage"])
        for group in ("state_interchange", "reverse_state_interchange"):
            bad = copy.deepcopy(item)
            c = bad["results"]["all"]["comparison"]
            proof = c[group]["optimized"] if group == "state_interchange" else c[group]["optimized"]["optimized"]
            proof["video_hash"] = "0"*16
            with self.assertRaisesRegex(ValueError, "Mismatching replay proof"):
                self.checked(bad)

    def test_complete_current_matrix(self):
        items = [current_summary(1, cores=["all","arm"]),
                 current_summary(2, page=16384, cores=["all","arm"]),
                 *[current_summary(i+3, abi=abi) for i, abi in enumerate(ABIS[1:])]]
        report = qualify(CATALOG, items, SHA, "10", "20", require_receipts=True)
        self.assertTrue(report["shell_matrix_complete"])
        self.assertTrue(report["current_capture_receipts_complete"])
        self.assertEqual(report, qualify(CATALOG, reversed(items), SHA, "10", "20", require_receipts=True))


if __name__ == "__main__":
    unittest.main()
