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
        "PASS GLES2 Deband neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES2 Deblock neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES2 Film Grain neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES2 Unsharp neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES2 CAS neutral gamma: 12 exact full-frame comparisons",
        "PASS GLES2 RCAS neutral gamma: 12 exact full-frame comparisons",
        "PASS GLES2 Denoise neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES3 Deband neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES3 Deblock neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES3 Film Grain neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES3 Unsharp neutral gamma: 36 exact full-frame comparisons",
        "PASS GLES3 CAS neutral gamma: 12 exact full-frame comparisons",
        "PASS GLES3 RCAS neutral gamma: 12 exact full-frame comparisons",
        "PASS GLES3 Denoise neutral gamma: 36 exact full-frame comparisons",
    ]),
    "ssim": ("media3SsimShaders", "SSIM", [
        "PASS shared intermediate allocation, binding restoration and terminal release",
        *[f"PASS {label} compatible configure and terminal release lifecycle"
          for label in ("SSimDown", "SSimSuper Cubic", "SSimSuper Lanczos3")],
        "PASS SSimDown specialized resize: 24 exact full-frame comparisons",
        "PASS SSimSuper Cubic specialized resize: 24 exact full-frame comparisons",
        "PASS SSimSuper Lanczos3 specialized resize: 24 exact full-frame comparisons",
        "PASS SSimSuper Cubic RG16F variance: 24 exact full-frame comparisons",
        "PASS SSimSuper Lanczos3 RG16F variance: 24 exact full-frame comparisons",
    ]),
    "anime4k": ("media3Anime4kShaders", "ANIME4K", [
        *[f"PASS {key} {phase} real GLES"
          for key in ("anime4k", "anime4k_denoise", "anime4k_m", "anime4k_denoise_m")
          for phase in ("2x", "reconfigured", "restored 2x", "recreated 1.5x")],
    ]),
    "fsrcnnx": ("media3FsrcnnxShaders", "FSRCNNX", [
        *[f"PASS {key} real GLES shader" for key in (
            "FSRCNNX 8", "FSRCNNX 16", "Mitchell separable", "Mitchell downscale",
            "EWA Lanczos polar", "Oversample direct", "RAVU Lite active", "RAVU Lite direct",
        )],
        "PASS graph binder 48 legacy-vs-retained/delta full-frame comparisons",
        "PASS fsrcnnx8 full-frame prediction format parity R16F",
        "PASS fsrcnnx16 full-frame prediction format parity R16F",
        "PASS multipass framebuffer and viewport restoration",
        *[f"PASS fsrcnnx{model} {layer} MRT parity: {size}"
          for model in (8, 16) for layer in ("feature", "mapping", "residual") for size in ("17 to 31", "16 to 32")],
        *[f"PASS fsrcnnx{model} transactional same-model fallback {stage}"
          for model in (8, 16) for stage in ("PROGRAM", "TARGET", "DRAW")],
        *[f"PASS fsrcnnx{model} transactional resize fallback" for model in (8, 16)],
        "PASS fsrcnnx8 whole-graph MRT parity: 160x90 to 240x135",
        "PASS fsrcnnx8 whole-graph MRT timing: 160x90 to 240x135",
        "PASS fsrcnnx8 whole-graph MRT parity: 640x360 to 1280x720",
        "PASS fsrcnnx8 whole-graph MRT timing: 640x360 to 1280x720",
        "PASS fsrcnnx8 whole-graph MRT material gain",
        "PASS fsrcnnx16 whole-graph MRT parity: 160x90 to 240x135",
        "PASS fsrcnnx16 whole-graph MRT timing: 160x90 to 240x135",
        "PASS fsrcnnx16 whole-graph MRT parity: 480x270 to 960x540",
        "PASS fsrcnnx16 whole-graph MRT timing: 480x270 to 960x540",
        "PASS fsrcnnx16 whole-graph MRT material gain",
    ]),
    "nnedi3": ("media3Nnedi3Shaders", "NNEDI3", [
        *[f"PASS NNEDI3 {label} real GLES shader" for label in ("16", "32", "64", "128", "256", "256 win8x6")],
        *[f"PASS nnedi3_nns{model} full-frame intermediate format parity R16F x4"
          for model in ("16", "32", "64", "128", "256", "256_win8x6")],
    ]),
    "lut": ("media3LutResources", "LUT", [
        "PASS LUT GL resources: 32 exact plane readbacks",
        "PASS kernel anti-ringing: 432 exact RGBA8 output comparisons",
        "PASS scaler targets: 24 exact viewport comparisons, 12 RAVU rebind comparisons; independent read framebuffer checked=true",
        "PASS NIS packed LUT: 120 exact RGBA8 output comparisons",
        "PASS ravu_lite_r2 luma R16F parity: 3 exact full-frame comparisons",
        "PASS ravu_lite_r3 luma R16F parity: 3 exact full-frame comparisons",
        "PASS ravu_lite_r4 luma R16F parity: 3 exact full-frame comparisons",
        "PASS ewa_robidoux full-frame polar anti-ringing candidate parity",
        "PASS ewa_robidouxsharp full-frame polar anti-ringing candidate parity",
        "PASS small polar anti-ringing candidate: 72 exact RGBA8 output comparisons",
        "PASS ewa_lanczos full-frame pruned polar support parity",
        "PASS ewa_lanczossharp full-frame pruned polar support parity",
        "PASS ewa_lanczossoft full-frame pruned polar support parity",
        "PASS wide polar support: 162 exact RGBA8 output comparisons",
    ]),
    "neural-compute": ("media3NeuralComputeShaders", "NEURAL COMPUTE", [
        "PASS neural compute FP16 storage-only image binding", "PASS neural luma sampled RGBA parity: R16F",
        *[f"PASS {key} real GLES shader" for key in (
            "ArtCNN C4F16", "CuNNy Veryfast SOFT", "artcnn32", "artcnn16_ds", "artcnn16_dn",
            "artcnn32_ds", "artcnn32_dn", "cunny_fast_ds", "cunny_faster_ds", "cunny_fast_soft",
            "cunny_faster_soft", "cunny_fast_soft_q", "cunny_faster_soft_q", "cunny_veryfast_soft_q",
        )],
        *[f"PASS {key} full-frame repeated configure/resize parity"
          for key in ("artcnn16", "artcnn32", "cunny_faster_soft_q")],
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
        case "$MOCK_SCENARIO:$name" in
            missing-anime4k:anime4k) unset 'markers[5]';;
            missing-graph:fsrcnnx) unset 'markers[8]';;
            missing-mrt-*:fsrcnnx) index=${MOCK_SCENARIO##*-}; unset "markers[$index]";;
            mrt-skip:fsrcnnx) markers[12]='SKIP FSRCNNX feature MRT: needs GLES3';;
            missing-fsrcnnx8:fsrcnnx) unset 'markers[9]';;
            missing-fsrcnnx16:fsrcnnx) unset 'markers[10]';;
            fsrcnnx-fallback:fsrcnnx) markers[9]='SKIP fsrcnnx8 R16F prediction qualification: reference=RGBA16F candidate=RGBA16F';;
            missing-nnedi3-*:nnedi3) index=${MOCK_SCENARIO##*-}; unset "markers[$index]";;
            nnedi3-fallback:nnedi3) markers[6]='SKIP nnedi3_nns16 R16F intermediate qualification: reference=[RGBA16F, RGBA16F, RGBA16F, RGBA16F] candidate=[R16F, R16F, R16F, RGBA16F]';;
            missing-nis:lut) unset 'markers[3]';;
            negated-evidence:lut) markers[3]="NOT ${markers[3]}";;
            suffixed-evidence:lut) markers[3]="${markers[3]} incomplete";;
            wrong-format-evidence:neural-compute) markers[1]="${markers[1]}0";;
            wrong-detail-evidence:lut) markers[0]="${markers[0]}, filters, release, 7 failure/recovery cycles";;
            real-detail-evidence:lut)
                markers[0]="${markers[0]}, filters, release, 8 failure/recovery cycles"
                markers[1]="${markers[1]} (FP16 intermediate when supported)";;
            real-detail-evidence:single-pass)
                markers[0]="${markers[0]}, 5 full-frame comparisons"
                markers[2]="${markers[2]}, 5 full-frame comparisons";;
            real-detail-evidence:anime4k)
                markers[0]="${markers[0]} 16x16 to 32x32, 5 consecutive frames, max RGB error 0/255";;
            real-detail-evidence:fsrcnnx) markers[0]="${markers[0]}, 16 to 32";;
            missing-new-marker-*:single-pass|missing-new-marker-*:ssim|missing-new-marker-*:lut)
                if [[ "$MOCK_SCENARIO" == "missing-new-marker-$name-"* ]]; then
                    index=${MOCK_SCENARIO##*-}; unset "markers[$index]"
                fi;;
            gamma-fallback:single-pass) markers[8]='SKIP GLES2 Deband neutral gamma qualification: compile fallback';;
            ssim-resize-fallback:ssim) markers[4]='SKIP SSimDown specialized resize qualification: compile fallback';;
            ssim-variance-fallback:ssim) markers[7]='SKIP SSimSuper Cubic RG16F variance qualification: RGBA16F fallback';;
            ravu-fallback:lut) markers[4]='SKIP ravu_lite_r2 R16F luma qualification: reference=RGBA16F candidate=RGBA16F';;
            missing-neural-model:neural-compute) unset 'markers[15]';;
            missing-neural-lifecycle:neural-compute) unset 'markers[16]';;
            wrong-read-binding:lut) markers[2]='PASS scaler targets: 24 exact viewport comparisons, 12 RAVU rebind comparisons; independent read framebuffer checked=false';;
            luma-fallback:neural-compute) markers[1]='PASS neural luma sampled RGBA parity: RGBA16F fallback';;
        esac
        for marker in "${markers[@]}"; do echo "INSTRUMENTATION_STATUS: stream=$marker"; done
        if [[ "$completion" == true ]]; then
            marker="MEDIA3 $title GPU AUDIT FINISHED"
            case "$MOCK_SCENARIO:$name" in
                negated-completion:lut) echo "INSTRUMENTATION_RESULT: stream=NOT $marker";;
                suffixed-completion:lut) echo "INSTRUMENTATION_RESULT: stream=$marker incomplete";;
                duplicate-completion:lut) echo "INSTRUMENTATION_RESULT: stream=$marker"; echo "$marker";;
                status-completion:lut) echo "INSTRUMENTATION_STATUS: stream=$marker";;
                bare-completion:lut) echo "$marker";;
                crlf-completion:lut) printf '%s\\r\\n' "INSTRUMENTATION_RESULT: stream=$marker";;
                *) echo "INSTRUMENTATION_RESULT: stream=$marker";;
            esac
        fi
        if [[ "$name" == lut ]]; then
            case "$MOCK_SCENARIO" in
                duplicate-code) echo 'INSTRUMENTATION_CODE: -1';;
                conflicting-code) echo 'INSTRUMENTATION_CODE: 0';;
            esac
        fi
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
        for scenario in ("failure-and-skip", "missing-evidence", "missing-completion", "bad-code",
                         "duplicate-code", "conflicting-code", "transport-failure"):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["lut"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assertEqual(statuses["neural-compute"], "PASS")
                self.assert_all_dispatched(trace)

    def test_shader_completion_requires_one_complete_result_line(self):
        for scenario in ("negated-completion", "suffixed-completion", "duplicate-completion",
                         "status-completion"):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["lut"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assertEqual(statuses["neural-compute"], "PASS")
                self.assert_all_dispatched(trace)
        for scenario in ("bare-completion", "crlf-completion"):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertEqual(statuses, dict.fromkeys([*CASES, "suite"], "PASS"))
                self.assert_all_dispatched(trace)

    def test_required_evidence_is_an_assertion_not_a_substring(self):
        for scenario, case in (("negated-evidence", "lut"), ("suffixed-evidence", "lut"),
                               ("wrong-format-evidence", "neural-compute"),
                               ("wrong-detail-evidence", "lut")):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses[case], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assert_all_dispatched(trace)
        run, statuses, trace = self.run_suite("real-detail-evidence")
        self.assertEqual(run.returncode, 0, run.stderr)
        self.assertEqual(statuses, dict.fromkeys([*CASES, "suite"], "PASS"))
        self.assert_all_dispatched(trace)

    def test_full_catalog_and_es3_evidence_are_required(self):
        for scenario, case in (("missing-anime4k", "anime4k"), ("missing-graph", "fsrcnnx"),
                               ("missing-neural-model", "neural-compute"),
                               ("missing-neural-lifecycle", "neural-compute"), ("wrong-read-binding", "lut"),
                               ("missing-nis", "lut"), ("missing-fsrcnnx8", "fsrcnnx"),
                               ("missing-fsrcnnx16", "fsrcnnx")):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses[case], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assert_all_dispatched(trace)

    def test_luma_fallback_does_not_qualify_r16f(self):
        run, statuses, trace = self.run_suite("luma-fallback")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(statuses["neural-compute"], "BLOCKED")
        self.assertEqual(statuses["suite"], "BLOCKED")
        self.assert_all_dispatched(trace)

    def test_fsrcnnx_fallback_does_not_qualify_r16f(self):
        run, statuses, trace = self.run_suite("fsrcnnx-fallback")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(statuses["fsrcnnx"], "BLOCKED")
        self.assertEqual(statuses["suite"], "BLOCKED")
        self.assertEqual(statuses["nnedi3"], "PASS")
        self.assert_all_dispatched(trace)

    def test_fsrcnnx_all_mrt_layers_and_geometries_are_required(self):
        # Whole-graph markers have their own test below; this one covers the per-layer stages.
        indices = [index for index, marker in enumerate(CASES["fsrcnnx"][2])
                   if " MRT parity:" in marker and " whole-graph " not in marker]
        self.assertEqual(len(indices), 12)
        for index in indices:
            with self.subTest(index=index):
                run, statuses, trace = self.run_suite(f"missing-mrt-{index}")
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["fsrcnnx"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assert_all_dispatched(trace)
        run, statuses, trace = self.run_suite("mrt-skip")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(statuses["fsrcnnx"], "BLOCKED")
        self.assertEqual(statuses["suite"], "BLOCKED")
        self.assertEqual(statuses["nnedi3"], "PASS")
        self.assert_all_dispatched(trace)

    def test_fsrcnnx_requires_transactional_same_model_fallbacks(self):
        indices = [index for index, marker in enumerate(CASES["fsrcnnx"][2])
                   if " transactional " in marker]
        self.assertEqual(len(indices), 8)
        for index in indices:
            with self.subTest(index=index):
                run, statuses, trace = self.run_suite(f"missing-mrt-{index}")
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["fsrcnnx"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assert_all_dispatched(trace)

    def test_fsrcnnx_requires_whole_graph_timing_and_parity(self):
        indices = [index for index, marker in enumerate(CASES["fsrcnnx"][2])
                   if " whole-graph MRT " in marker]
        self.assertEqual(len(indices), 10)
        for index in indices:
            with self.subTest(index=index):
                run, statuses, trace = self.run_suite(f"missing-mrt-{index}")
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["fsrcnnx"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assert_all_dispatched(trace)

    def test_nnedi3_all_six_models_require_four_r16f_targets(self):
        for index in range(6, 12):
            with self.subTest(index=index):
                run, statuses, trace = self.run_suite(f"missing-nnedi3-{index}")
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses["nnedi3"], "FAIL")
                self.assertEqual(statuses["suite"], "FAIL")
                self.assert_all_dispatched(trace)
        run, statuses, trace = self.run_suite("nnedi3-fallback")
        self.assertNotEqual(run.returncode, 0)
        self.assertEqual(statuses["nnedi3"], "BLOCKED")
        self.assertEqual(statuses["suite"], "BLOCKED")
        self.assertEqual(statuses["neural-compute"], "PASS")
        self.assert_all_dispatched(trace)

    def test_new_filter_optimizations_require_all_evidence(self):
        for case, first_new in (("single-pass", 8), ("ssim", 4), ("lut", 4)):
            for index in range(first_new, len(CASES[case][2])):
                with self.subTest(case=case, index=index):
                    run, statuses, trace = self.run_suite(f"missing-new-marker-{case}-{index}")
                    self.assertNotEqual(run.returncode, 0)
                    self.assertEqual(statuses[case], "FAIL")
                    self.assertEqual(statuses["suite"], "FAIL")
                    self.assert_all_dispatched(trace)

    def test_new_filter_fallbacks_are_blocked(self):
        for scenario, case in (("gamma-fallback", "single-pass"), ("ssim-resize-fallback", "ssim"),
                               ("ssim-variance-fallback", "ssim"), ("ravu-fallback", "lut")):
            with self.subTest(scenario=scenario):
                run, statuses, trace = self.run_suite(scenario)
                self.assertNotEqual(run.returncode, 0)
                self.assertEqual(statuses[case], "BLOCKED")
                self.assertEqual(statuses["suite"], "BLOCKED")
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
