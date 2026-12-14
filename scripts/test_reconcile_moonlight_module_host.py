import tempfile
from pathlib import Path
import unittest

import reconcile_moonlight_module_host as moonlight


class MoonlightModuleHostTest(unittest.TestCase):
    def fixture(self, root):
        for relative, changes in moonlight.CHANGES.items():
            path = root / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text("\n".join(before for before, _ in changes))

    def test_integration_is_idempotent_and_checkable(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.fixture(root)
            with self.assertRaises(ValueError):
                moonlight.reconcile(root, check=True)
            self.assertEqual(len(moonlight.CHANGES), moonlight.reconcile(root))
            self.assertEqual(0, moonlight.reconcile(root, check=True))
            self.assertEqual(0, moonlight.reconcile(root))

    def test_transport_operations_cannot_bypass_module_availability(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.fixture(root)
            moonlight.reconcile(root)
            path = root / "app/src/moonlight/java/com/ambient/tv/moonlight/MoonlightSystemTransport.kt"
            text = path.read_text()
            # Five host-id and three owner-scoped operations, plus the helper itself.
            self.assertEqual(8, text.count("requireAvailable()") - 1)
            self.assertIn("available && backend.quitRemoteApp", text)
            self.assertEqual(2, text.count("else MoonlightPairResult.Unavailable"))
            self.assertIn("if (available) backend.pairingOwner(hostId) else null", text)
            # Even one regressed guard invalidates the complete build seam.
            path.write_text(text.replace("requireAvailable(); return backend.loadArtwork", "return backend.loadArtwork"))
            with self.assertRaises(ValueError):
                moonlight.reconcile(root, check=True)

    def test_stream_guard_preserves_existing_diagnostics_and_return(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.fixture(root)
            path = root / "app/src/moonlight/java/com/ambient/tv/moonlight/MoonlightStreamEngine.kt"
            before, after = moonlight.CHANGES[path.relative_to(root).as_posix()][0]
            block = '\n    DiagnosticLog.warn("moonlight", "Stream start rejected")\n    return false\n}\n'
            path.write_text(before + block)
            moonlight.reconcile(root)
            self.assertEqual(after + block, path.read_text())
            self.assertEqual(0, moonlight.reconcile(root, check=True))

    def test_mixed_patched_and_unpatched_anchors_fail_closed(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.fixture(root)
            moonlight.reconcile(root)
            path = root / "scripts/fetch_moonlight_sources.sh"
            before, after = moonlight.CHANGES[path.relative_to(root).as_posix()][0]
            original = path.read_text()
            for extra in (before, after):
                mixed = original + "\n" + extra + "\n"
                path.write_text(mixed)
                for check in (True, False):
                    with self.assertRaises(ValueError):
                        moonlight.reconcile(root, check=check)
                    self.assertEqual(mixed, path.read_text())

    def test_drift_never_partially_modifies_other_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.fixture(root)
            paths = [root / path for path in moonlight.CHANGES]
            paths[-1].write_text("upstream changed")
            before = {path: path.read_bytes() for path in paths}
            with self.assertRaises(ValueError):
                moonlight.reconcile(root)
            self.assertEqual(before, {path: path.read_bytes() for path in paths})


if __name__ == "__main__":
    unittest.main()
