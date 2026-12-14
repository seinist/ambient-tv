import argparse
import csv
import io
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch
from capture_ui_performance_ab import PACKAGE, TEST, RUNNER, artifacts, boot_identity, capture
from ui_performance_ab import FIELDS, VSYNC_FIELDS, digest, freeze, compare


class CaptureTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.phases = self.root / "phases.json"
        self.phases.write_text('["home-depth/down"]')
        for name in ("a-app", "a-test", "b-app", "b-test"):
            (self.root / name).write_text(name)
        self.args = argparse.Namespace(mode="ab", serial="fixture", aapt="aapt", baseline_sha="a"*40,
            baseline_app=self.root/"a-app", baseline_test=self.root/"a-test", candidate_sha="b"*40,
            candidate_app=self.root/"b-app", candidate_test=self.root/"b-test", scenario="home-depth",
            profile="balanced", refresh_rate="60", fixture="v1", build="debug", phases=self.phases,
            pairs=5, cooldown=0, confirm_reset_audit_app=True, frozen=None)
        self.calls = []
        self.installed = {"com.ambient.tv"}
        self.current = None
        self.run_id = 0
        self.boot_id = "12345678-abcd-1234-abcd-123456789abc"
        self.boot_count = "42"
        self.failed = False
        self.replay_frames = False
        self.replay_calibration = False
        calibration = argparse.Namespace(**vars(self.args))
        calibration.mode = "aa"
        calibration.candidate_sha = calibration.candidate_app = calibration.candidate_test = None
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            aa = capture(calibration, self.root/"aa", run=self.fake_adb, sleep=lambda _: None)
        self.args.frozen = self.root/"frozen.json"
        self.args.frozen.write_text(json.dumps(freeze(aa)))
        self.calls.clear()

    def fake_aapt(self, args, timeout=180):
        name = Path(args[-1]).name
        package = TEST if name.endswith("test") else PACKAGE
        return f"package: name='{package}' versionCode='1'\n".encode()

    def fake_adb(self, args, timeout=180):
        self.calls.append(args[3:])
        parts = args[3:]
        if parts == ["shell", "cat", "/proc/sys/kernel/random/boot_id"]:
            return self.boot_id.encode()
        if parts == ["shell", "settings", "get", "global", "boot_count"]:
            return self.boot_count.encode()
        if parts[:3] == ["shell", "pm", "list"]:
            if parts[3] == "packages":
                return "\n".join("package:" + p for p in self.installed).encode()
            return f"instrumentation:{RUNNER} (target={PACKAGE})".encode()
        if parts[0] == "uninstall":
            self.assertIn(parts[1], (TEST, PACKAGE))
            self.installed.remove(parts[1])
            return b"Success"
        if parts[0] == "install":
            name = Path(parts[1]).name
            if name.endswith("app"):
                self.current = name[0]
                self.installed.add(PACKAGE)
            else:
                self.installed.add(TEST)
            return b"Success"
        if parts[:3] == ["shell", "am", "instrument"]:
            self.run_id += 1
            return b"FAIL: fixture" if self.failed else b"UI PERFORMANCE AUDIT PASSED"
        if parts[0] == "exec-out":
            text = io.StringIO()
            writer = csv.DictWriter(text, fieldnames=["phase", "budget_ns", "dropped_reports", *VSYNC_FIELDS, *FIELDS])
            writer.writeheader()
            for i in range(25):
                row = dict.fromkeys(FIELDS, 1000+i-(50 if self.current == "b" else 0))
                run = 1 if self.replay_frames else self.run_id - (10 if self.replay_calibration else 0)
                vsync = run * 1_000_000 + i * 10
                writer.writerow(dict(row, phase="home-depth/down", budget_ns=2000, dropped_reports=0,
                                     intended_vsync_ns=vsync, actual_vsync_ns=vsync + 1))
            return text.getvalue().encode()
        return b"fixture"

    def test_interleaving_and_isolated_package_reset(self):
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            path = capture(self.args, self.root/"runs", run=self.fake_adb, sleep=lambda _: None)
        apps = [Path(p[1]).name for p in self.calls if p[0] == "install" and p[1].endswith("app")]
        self.assertEqual(["a-app", "b-app", "b-app", "a-app", "a-app", "b-app", "b-app", "a-app", "a-app", "b-app"], apps)
        self.assertIn("com.ambient.tv", self.installed)
        data = json.loads(path.read_text())
        self.assertEqual(digest(self.args.baseline_app), data["configuration"]["baseline_app_sha256"])
        self.assertEqual("uuid:" + self.boot_id, data["configuration"]["boot_identity"])
        self.assertEqual(5, len(data["pairs"]))
        self.assertTrue((path.parent/"pair-01-a"/"before-thermalservice.txt").is_file())

    def test_capture_to_gate(self):
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            ab = capture(self.args, self.root/"ab", run=self.fake_adb, sleep=lambda _: None)
        self.assertEqual("partial_pass", compare(ab, self.args.frozen)["verdict"])
        self.args.frozen.write_text(self.args.frozen.read_text() + "\n")
        with self.assertRaises(ValueError):
            compare(ab, self.args.frozen)

    def test_modified_capture_artifacts_are_rejected(self):
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            path = capture(self.args, self.root/"changed-data", run=self.fake_adb, sleep=lambda _: None)
        raw = path.parent/"pair-01-a"/"ui-frames.csv"
        original = raw.read_bytes()
        raw.write_bytes(original + b"\n")
        with self.assertRaises(ValueError):
            compare(path, self.args.frozen)
        raw.write_bytes(original)
        artifact = path.parent/"artifacts.json"
        artifact.write_bytes(artifact.read_bytes() + b"\n")
        with self.assertRaises(ValueError):
            compare(path, self.args.frozen)

    def test_no_reset_without_consent_or_with_wrong_package(self):
        self.args.confirm_reset_audit_app = False
        with self.assertRaises(ValueError):
            capture(self.args, self.root/"no", run=self.fake_adb)
        self.args.confirm_reset_audit_app = True
        with patch("capture_ui_performance_ab.command", return_value=b"package: name='com.ambient.tv'\n"):
            with self.assertRaises(ValueError):
                capture(self.args, self.root/"wrong", run=self.fake_adb)
        self.assertEqual([], self.calls)

    def test_requires_frozen_calibration_before_install(self):
        self.args.frozen = None
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaises(ValueError):
                capture(self.args, self.root/"no-frozen", run=self.fake_adb)
        self.assertFalse(any(c[0] in ("install", "uninstall") for c in self.calls))

    def test_baseline_apk_rebuild_invalidates_calibration(self):
        self.args.baseline_app.write_text("different APK")
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaises(ValueError):
                capture(self.args, self.root/"changed", run=self.fake_adb)
        self.assertFalse(any(c[0] in ("install", "uninstall") for c in self.calls))

    def test_warm_disk_requires_fresh_measured_csv(self):
        calibration = argparse.Namespace(**vars(self.args))
        calibration.mode = "aa"
        calibration.candidate_sha = calibration.candidate_app = calibration.candidate_test = None
        calibration.frozen = None
        calibration.cache = "warm-disk"
        self.calls.clear()
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            capture(calibration, self.root/"warm", run=self.fake_adb, sleep=lambda _: None)
        instruments = [i for i, call in enumerate(self.calls) if call[:3] == ["shell", "am", "instrument"]]
        clears = [i for i, call in enumerate(self.calls) if call == ["shell", "run-as", PACKAGE, "rm", "-f", "files/ui-frames.csv"]]
        self.assertEqual(20, len(instruments))
        self.assertEqual(10, len(clears))
        for i, clear in enumerate(clears):
            self.assertLess(instruments[2*i], clear)
            self.assertLess(clear, instruments[2*i+1])

    def test_replayed_frames_do_not_publish_completed_manifest(self):
        self.replay_frames = True
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaisesRegex(ValueError, "Reused raw capture content|Overlapping VSYNC"):
                capture(self.args, self.root/"replayed", run=self.fake_adb, sleep=lambda _: None)
        self.assertTrue((self.root/"replayed"/"manifest.pending.json").is_file())
        self.assertFalse((self.root/"replayed"/"manifest.json").exists())

    def test_calibration_replay_does_not_publish_completed_manifest(self):
        self.replay_calibration = True
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaisesRegex(ValueError, "samples must be independent|Overlapping VSYNC"):
                capture(self.args, self.root/"calibration-replay", run=self.fake_adb, sleep=lambda _: None)
        self.assertTrue((self.root/"calibration-replay"/"manifest.pending.json").is_file())
        self.assertFalse((self.root/"calibration-replay"/"manifest.json").exists())

    def test_reboot_before_ab_does_not_reset_packages(self):
        self.boot_id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaisesRegex(ValueError, "Frozen calibration does not match"):
                capture(self.args, self.root/"reboot", run=self.fake_adb, sleep=lambda _: None)
        self.assertFalse(any(c[0] in ("install", "uninstall") for c in self.calls))

    def test_unknown_boot_identity_does_not_reset_packages(self):
        self.boot_id = "Permission denied"
        self.boot_count = "null"
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaisesRegex(ValueError, "Cannot verify device boot identity"):
                capture(self.args, self.root/"unknown-boot", run=self.fake_adb, sleep=lambda _: None)
        self.assertFalse(any(c[0] in ("install", "uninstall") for c in self.calls))

    def test_reboot_during_cooldown_does_not_publish_manifest(self):
        def reboot(_):
            self.boot_id = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaisesRegex(ValueError, "Device configuration changed"):
                capture(self.args, self.root/"reboot-mid-run", run=self.fake_adb, sleep=reboot)
        self.assertFalse((self.root/"reboot-mid-run"/"manifest.json").exists())
        self.assertFalse(any(c[:3] == ["shell", "am", "instrument"] for c in self.calls))

    def test_failure_retains_log_but_not_completed_manifest(self):
        self.failed = True
        with patch("capture_ui_performance_ab.command", self.fake_aapt):
            with self.assertRaises(ValueError):
                capture(self.args, self.root/"failed", run=self.fake_adb, sleep=lambda _: None)
        self.assertTrue((self.root/"failed"/"pair-01-a"/"instrumentation.txt").is_file())
        self.assertFalse((self.root/"failed"/"manifest.json").exists())


class BootIdentityTest(unittest.TestCase):
    def test_uuid(self):
        shell = Mock(return_value="12345678-ABCD-1234-ABCD-123456789ABC")
        self.assertEqual("uuid:12345678-abcd-1234-abcd-123456789abc", boot_identity(shell))
        shell.assert_called_once_with("cat", "/proc/sys/kernel/random/boot_id")

    def test_fallback(self):
        for first in ("", "Permission denied", subprocess.CalledProcessError(1, "adb")):
            with self.subTest(first=first):
                shell = Mock(side_effect=[first, "0042"])
                self.assertEqual("count:42", boot_identity(shell))

    def test_unknown(self):
        for count in ("null", "", "-1", "12.0", "abc", "١٢"):
            with self.subTest(count=count):
                with self.assertRaisesRegex(ValueError, "Cannot verify"):
                    boot_identity(Mock(side_effect=["", count]))

    def test_timeout_not_hidden(self):
        with self.assertRaises(subprocess.TimeoutExpired):
            boot_identity(Mock(side_effect=subprocess.TimeoutExpired("adb", 1)))

    def test_changed_boot(self):
        shell = Mock(side_effect=["", "12", "", "13"])
        self.assertNotEqual(boot_identity(shell), boot_identity(shell))


if __name__ == "__main__":
    unittest.main()
