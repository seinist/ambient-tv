"""Exercise the strict shader-only device runner with a controlled ADB substitute."""
import shlex
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


CASES = {
    "single-pass": ("media3SinglePassShaders", "SINGLE-PASS", [
        "PASS GLES2 single-pass binder", "PASS GLES3 single-pass binder",
        *[f"PASS GLES{version} {count} private LUTs" for version in (2, 3) for count in (1, 2, 4)],
    ]),
    "ssim": ("media3SsimShaders", "SSIM", [
        "PASS shared intermediate allocation, binding restoration and terminal release",
        *[f"PASS {label} compatible configure and terminal release lifecycle"
          for label in ("SSimDown", "SSimSuper Cubic", "SSimSuper Lanczos3")],
    ]),
    "anime4k": ("media3Anime4kShaders", "ANIME4K", [
        "PASS anime4k_m restored 2x real GLES", "PASS anime4k_m recreated 1.5x real GLES",
    ]),
    "fsrcnnx": ("media3FsrcnnxShaders", "FSRCNNX", [
        "PASS FSRCNNX 8 real GLES shader", "PASS FSRCNNX 16 real GLES shader",
        "PASS multipass framebuffer and viewport restoration",
    ]),
    "nnedi3": ("media3Nnedi3Shaders", "NNEDI3", [
        f"PASS NNEDI3 {label} real GLES shader" for label in ("16", "32", "64", "128", "256", "256 win8x6")
    ]),
    "lut": ("media3LutResources", "LUT", [
        "PASS LUT GL resources: 32 exact plane readbacks",
        "PASS kernel anti-ringing: 432 exact RGBA8 output comparisons",
        "PASS scaler targets: 24 exact viewport comparisons, 12 RAVU rebind comparisons",
    ]),
    "neural-compute": ("media3NeuralComputeShaders", "NEURAL COMPUTE", [
        "PASS neural compute FP16 storage-only image binding", "PASS neural luma sampled RGBA parity: R16F",
        *[f"PASS {key} terminal release and successor isolation"
          for key in ("artcnn16", "artcnn32", "cunny_faster_soft_q")],
    ]),
}

def fake_adb_source():
    # Keep the mock cheap: the real runner launches many short ADB subprocesses.
    cases = "\n".join(
        f"{argument}) name={shlex.quote(name)}; title={shlex.quote(title)}; "
        f"markers=({' '.join(map(shlex.quote, markers))});;"
        for name, (argument, title, markers) in CASES.items()
    )
    return r'''#!/usr/bin/env bash
set -eu
[[ "$1" == -s && "$2" == test-device ]]
shift 2
printf '%s\t' "$@" >> "$MOCK_CALLS"
printf '\n' >> "$MOCK_CALLS"
case "$*" in
    get-state)
        [[ "$MOCK_SCENARIO" != disconnected ]]
        echo device;;
    'shell pm path '*)
        [[ "$MOCK_SCENARIO" != missing-test || "$4" != *.test ]]
        echo package:/data/app/audit/base.apk;;
    'shell getprop') echo '[ro.product.model]: [fixture]';;
    'shell am force-stop '*)
        [[ "$4" == com.ambient.tv.renderaudit && "$MOCK_SCENARIO" != force-stop-failure ]];;
    'shell am instrument -w '*)
        [[ "${@: -1}" == com.ambient.tv.renderaudit.test/com.ambient.tv.ui.player.PlaybackAuditInstrumentation ]]
        [[ "$5" == -e && "$7" == true ]]
        case "$6" in
''' + cases + '''
        *) exit 99;;
        esac
        case "$name" in
            nnedi3) [[ "$#" == 11 && "$8 $9 ${10}" == '-e nnediFull true' ]];;
            neural-compute) [[ "$#" == 11 && "$8 $9 ${10}" == '-e computeFull true' ]];;
            *) [[ "$#" == 8 ]];;
        esac
        code=-1
        completion=true
        if [[ "$name" == lut ]]; then
            case "$MOCK_SCENARIO" in
                transport-failure) exit 1;;
                skip) echo 'SKIP kernel anti-ringing parity: fragment highp unavailable';;
                failure-and-skip) echo 'SKIP kernel anti-ringing parity'; echo 'FAIL: bad output';;
                missing-evidence) unset 'markers[2]';;
                missing-completion) completion=false;;
                bad-code) code=0;;
            esac
        fi
        for marker in "${markers[@]}"; do echo "INSTRUMENTATION_STATUS: stream=$marker"; done
        if [[ "$completion" == true ]]; then echo "INSTRUMENTATION_RESULT: stream=MEDIA3 $title GPU AUDIT FINISHED"; fi
        echo "INSTRUMENTATION_CODE: $code";;
    *) exit 99;;
esac
'''


class Media3ShaderQualificationTest(unittest.TestCase):
    def run_suite(self, scenario, *, conflict=False):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fake_bin = root / "bin"
            fake_bin.mkdir()
            adb = fake_bin / "adb"
            adb.write_text(fake_adb_source())
            adb.chmod(0o755)
            results = root / "results"
            results.mkdir()
            summary = results / "media3-shader-qualification.tsv"
            summary.write_text("suite\tPASS\nSTALE\n")
            for name in CASES:
                (results / f"media3-shader-{name}.txt").write_text("STALE PASS\n")
            (results / "media3-shader-device-properties.txt").write_text("STALE\n")
            # Unrelated AHB evidence must not be modified by the shader-only mode.
            unrelated = results / "h264.qualification-candidate.json"
            unrelated.write_text("untouched")
            calls = root / "calls.jsonl"
            env = dict(os.environ, PATH=str(fake_bin) + os.pathsep + os.environ["PATH"],
                       TEST_MEDIA3_SHADER_QUALIFICATION_ONLY="1",
                       TEST_AHB_FIELD_QUALIFICATION_ONLY="1" if conflict else "0",
                       MOCK_SCENARIO=scenario, MOCK_CALLS=str(calls))
            runner = Path(__file__).resolve().parents[1] / "test_frame_transport_device.sh"
            run = subprocess.run(["bash", str(runner), "test-device", "-", str(results)],
                                 env=env, capture_output=True, text=True, timeout=30)
            self.assertEqual(unrelated.read_text(), "untouched")
            lines = summary.read_text().splitlines()
            self.assertEqual(lines[0], "case\tstatus")
            statuses = dict(line.split("\t") for line in lines[1:])
            for file in results.glob("media3-shader-*.txt"):
                self.assertNotIn("STALE", file.read_text())
            trace = [line.rstrip("\t").split("\t") for line in calls.read_text().splitlines()] if calls.exists() else []
            return run, statuses, trace

    def assert_all_dispatched(self, trace):
        actual = [call[5] for call in trace if call[:4] == ["shell", "am", "instrument", "-w"]]
        self.assertEqual(actual, [case[0] for case in CASES.values()])

    def test_all_seven_audits_must_pass(self):
        run, statuses, trace = self.run_suite("success")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(statuses, dict.fromkeys([*CASES, "suite"], "PASS"))
        self.assert_all_dispatched(trace)

    def test_capability_skip_is_blocked_not_passed(self):
        run, statuses, trace = self.run_suite("skip")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(statuses["lut"], "BLOCKED")
        self.assertEqual(statuses["suite"], "BLOCKED")
        self.assertEqual(statuses["neural-compute"], "PASS")
        self.assert_all_dispatched(trace)

    def test_failure_overrides_skip_and_later_audits_still_run(self):
        for scenario in ("failure-and-skip", "missing-evidence", "missing-completion", "bad-code", "transport-failure"):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["lut"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assertEqual(statuses["neural-compute"], "PASS")
                self.assert_all_dispatched(trace)

    def test_preflight_invalidates_stale_pass_without_dispatch(self):
        for scenario in ("disconnected", "missing-test"):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses, {"suite": "FAIL"})
                self.assertFalse(any(call[:3] == ["shell", "am", "instrument"] for call in trace))
        run, statuses, trace = self.run_suite("success", conflict=True)
        self.assertEqual(run.returncode, 2)
        self.assertEqual(statuses, {"suite": "FAIL"})
        self.assertEqual(trace, [])

    def test_force_stop_failure_never_uses_old_evidence(self):
        run, statuses, trace = self.run_suite("force-stop-failure")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(statuses, dict.fromkeys([*CASES, "suite"], "FAIL"))
        self.assertFalse(any(call[:3] == ["shell", "am", "instrument"] for call in trace))


if __name__ == "__main__":
    unittest.main()
