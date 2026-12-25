"""Monogram updates: the patch survives harmless upstream changes and the pin moves only when it fits."""
import contextlib
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import update_external_libraries as updater

PATCH = ROOT / "scripts" / "patch_monogram_leave.py"


def patch_helpers(root: Path) -> dict:
    """The edit helpers of the patch script, without running its edits."""
    source = PATCH.read_text(encoding="utf-8")
    namespace = {"__name__": "patch_helpers"}
    with mock.patch.object(sys, "argv", ["patch", str(root)]):
        exec(compile(source[:source.index('\nmessages = "vendor')], str(PATCH), "exec"), namespace)
    return namespace


class MonogramPatchHelperTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.patch = patch_helpers(self.root)

    def write(self, text):
        (self.root / "a.rs").write_text(text, encoding="utf-8")

    def result(self):
        return self.patch["changes"][self.root / "a.rs"]

    def test_amend_survives_reformatting(self):
        self.write("fn a() {\n    call(\n        one,\n        two,\n    );\n    rest();\n}\n")
        self.patch["amend"]("a.rs", "    call(one, two);\n", "    other();\n")
        self.assertEqual("fn a() {\n    other();\n    rest();\n}\n", self.result())
        self.assertEqual([], self.patch["mismatches"])

    def test_amend_does_not_join_words_or_accept_other_code(self):
        self.write("letx = 1;\nlet y = 1;\n")
        self.patch["amend"]("a.rs", "let x = 1;", "let x = 2;")
        self.assertEqual(1, len(self.patch["mismatches"]))

    def test_every_mismatch_is_reported_at_once(self):
        self.write("fn a() {}\n")
        self.patch["amend"]("a.rs", "fn b() {}", "fn c() {}")
        self.patch["amend"]("gone.rs", "fn d() {}", "fn e() {}")
        with self.assertRaises(SystemExit) as stop:
            self.patch["stop_on_mismatch"]()
        self.assertIn("fn b() {}", str(stop.exception))
        self.assertIn("gone.rs: file is gone", str(stop.exception))

    def test_optional_edits_are_all_or_nothing(self):
        self.write("fn a() {}\n")
        with contextlib.redirect_stderr(io.StringIO()) as output, self.patch["optional"]("speed"):
            self.patch["amend"]("a.rs", "fn a() {}", "fn z() {}")
            self.patch["amend"]("a.rs", "fn b() {}", "fn c() {}")
        self.assertIn("skipped optional Monogram optimization (speed)", output.getvalue())
        self.assertEqual({}, self.patch["changes"])
        self.assertEqual([], self.patch["mismatches"])

    def test_append_is_idempotent(self):
        self.write("fn a() {}\n")
        for _ in range(2):
            self.patch["append"]("a.rs", "fn added() {}\n", "fn added(")
        self.assertEqual("fn a() {}\n\nfn added() {}\n", self.result())


class MonogramPinGateTests(unittest.TestCase):
    def run_updater(self, mode, fits):
        new = {"MONOGRAM_VERSION": "99.1.0", "MONOGRAM_REF": "a" * 40, "MONOGRAM_MONO_RS_REF": "b" * 40,
               "MONOGRAM_RUSTLS_PLATFORM_VERIFIER_VERSION": "9.9.9"}
        with tempfile.TemporaryDirectory() as directory, contextlib.ExitStack() as stack:
            path = Path(directory) / "pins.properties"
            original = updater.PROPS.read_bytes()
            path.write_bytes(original)
            stack.enter_context(mock.patch.object(updater, "PROPS", path))
            stack.enter_context(mock.patch.object(updater, "monogram_latest", return_value=new))
            gate = stack.enter_context(mock.patch.object(updater.monogram, "patch_applies", return_value=fits))
            output = stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
            stack.enter_context(mock.patch.object(sys, "argv", ["updater", mode, "--only", "monogram"]))
            self.assertEqual(0, updater.main())
            return gate, output.getvalue(), path.read_bytes() == original, updater.load_props()

    def test_check_does_not_prepare_sources(self):
        gate, _, unchanged, _ = self.run_updater("--check", True)
        gate.assert_not_called()
        self.assertTrue(unchanged)

    def test_pin_stays_when_the_patch_no_longer_fits(self):
        gate, output, unchanged, _ = self.run_updater("--apply", False)
        gate.assert_called_once()
        self.assertTrue(unchanged)
        self.assertIn("WARNING: Monogram kept at", output)
        self.assertNotIn("Monogram pin updated", output)

    def test_pin_moves_when_the_patch_fits(self):
        _, output, unchanged, props = self.run_updater("--apply", True)
        self.assertFalse(unchanged)
        self.assertEqual("99.1.0", props["MONOGRAM_VERSION"])
        self.assertIn("Monogram pin updated", output)


if __name__ == "__main__":
    unittest.main()
