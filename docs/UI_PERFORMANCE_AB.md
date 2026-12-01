# Paired UI FrameMetrics audit (partial U10 gate)

The runner exercises the existing production-layout Home/library instrumentation in the isolated
`com.ambient.tv.uiperfaudit` app. It is an executable **partial** gate for frame timing, not a
release benchmark, physical qualification, or evidence of GPU/CPU/RAM or input-to-present parity.
It uses the current debuggable audit variant because raw files are collected using `run-as`.
Do not substitute this for the full acceptance matrix in UI_PERFORMANCE_PROGRAMME.md.

## Preparation

- Use a dedicated test device, unlocked, with stable firmware, power, temperature, refresh rate,
  resolution, density and network conditions. Keep the same device boot from the first A/A
  capture through the last A/B capture; VSYNC timestamps use the device's monotonic clock.
  The automatic capture runner records the kernel boot UUID, falling back to Android's global
  boot counter if the UUID is unavailable. It refuses to run if neither value is readable/valid,
  or if the boot identity changes. Recalibrate after reboot or after upgrading from an automatic
  capture without this configuration field. The boot counter is not cryptographic attestation.
  Record the actual display refresh rate, not just its configured preference. Review
  thermal/display/battery dumps before accepting a run.
- Pin exact baseline and candidate commits and the **same** toolchain, ABI, audit scenario,
  instrumentation workload and fixture. Build from separate clean checkouts; do not rebuild the
  baseline APK after calibration. Preserve both app and instrumentation APKs and build logs.
  The existing scripts/test_ui_performance_device.sh uses
  `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PAPK_ABI=... -PAUDIT_APP_SUFFIX=.uiperfaudit`.
- Use Python 3, adb and Android SDK aapt. Identify the expected phase names from the pinned audit
  code and a baseline-only pilot; declare them in a JSON array, e.g. for a specific walk, include
  every direction and any rapid/held phases emitted by that workload. Never derive the expected
  phases from a candidate result. Every phase needs at least 20 frames. A phase with insufficient
  frames or dropped callbacks is invalid; improve the instrumentation/workload for both builds
  and recalibrate rather than silently exclude it.
- The capture script **uninstalls and reinstalls only the two isolated audit packages** each run
  with explicit `--confirm-reset-audit-app`. The real application is not reset. Existing isolated
  audit data is lost. No claim of cold first-content timing: UiPerformanceAudit has its own
  entrance/first-decode warm-up. Use separate startup and cold/warm artwork scenarios for those gates.

## Run order

`python3 scripts/benchmark_ui_matrix.py --help` is the canonical all-in-one worktree driver.
It checks exact clean baseline/candidate SHAs, builds both app and test APKs, archives them,
checks declared scenario coverage, runs baseline-only calibration and freezes the gate before
any candidate installation, then runs the paired comparison. It delegates to the same capture
and comparison functions as the staged commands below; there is no second regression policy.
Use `--allow-reset-isolated-audit`, explicit `--phases`, `--refresh-rate`, `--fixture` and
`--build-id`. Baseline defaults to the initial programme SHA; `--baseline-sha` permits a
new explicitly pinned baseline after integration. `--cache warm-disk` performs an independent
warmup, stops the app and removes its warmup CSV before each measured run. Both cache modes
still include the audit's internal warmup, so neither measures cold first-content latency.

The wrapper removes only the two expected generated APK outputs before each build (refusing
tracked files or symlink paths), uses `--rerun-tasks --no-build-cache`, requires both new nonempty
APKs and rechecks the clean pinned checkout after archiving. Use dedicated worktrees with no
concurrent writers; this prevents accidental reuse of stale ignored APKs but does not attest
all native/toolchain dependencies or replace a reproducible release build.

### Staged workflow (prebuilt APKs)

Use `python3 scripts/capture_ui_performance_ab.py --help` for the common arguments.
Supply the baseline app/test APK paths, full baseline SHA, device serial, aapt path if necessary,
scenario, profile, actual refresh rate, pinned fixture/build identity, expected phase JSON,
cooldown and an unused output directory. First run mode `aa` (baseline APKs only).

```sh
python3 scripts/ui_performance_ab.py freeze aa/manifest.json frozen.json
```

Archive the frozen JSON and baseline raw artifacts before collecting candidate samples.
Run capture mode `ab` with identical common arguments, the candidate SHA and candidate app/test
APK paths, `--frozen frozen.json` and a new output directory `ab`. The runner checks the baseline
APK hashes/configuration and binds the captured manifest to the exact frozen file hash.

```sh
python3 scripts/ui_performance_ab.py compare ab/manifest.json frozen.json comparison.json
python3 -m unittest discover -s scripts -p 'test*ui*ab.py' -v
python3 -m unittest discover -s scripts -p 'test_ui_benchmark_matrix.py' -v
```

Capture executes at least five independent pairs in alternating AB/BA order. It retains raw CSVs,
instrumentation output, before/after display/thermal/battery dumps, APK identities/hashes and
a manifest. The completed manifest is published only after validation; an invalid capture may
leave a manifest.pending.json and raw logs for investigation, not a completed manifest.
Failed/incomplete captures are not a pass. Review device dumps for actual mode,
thermal and power stability; the script checks static configuration and refresh settings, but
does not independently certify thermal equivalence or actual present cadence. Raw device dumps
can contain device-specific information; review/redact before publishing them.

## Comparison

For every declared phase and metric (total, layout, draw, main delay, sync, command issue,
swap p50/p95/p99 and over-budget fraction), freeze the full range of the independent A/A
measurements before A/B, plus the median baseline and frame budget. Schema 3 rejects unstable
calibration (over-budget spread > 3 percentage points; duration spread > max(0.5 ms, 15% of
baseline median)). Frame budgets differing by more than 5% within/across runs or from calibration
are invalid; baseline drift beyond frozen noise or excessive baseline spread is inconclusive.
Compare candidate minus baseline per pair, never average across unrelated phases.
Schema 3 also binds the positive intended/actual VSYNC timestamp intervals from the raw CSV to
the frozen calibration. Duplicate raw content, overlapping/out-of-order captures, and A/B
captures preceding or overlapping calibration are invalid. Schema-1/2 frozen files must be
recalibrated; do not convert them after seeing candidate data. Devices without valid VSYNC
timestamps cannot pass this partial gate.
Median degradation beyond frozen noise is a regression. Any individual degradation beyond
noise without a median regression is inconclusive; repeat with the same frozen bounds.
All metrics within noise but no demonstrated improvement is also inconclusive.
A partial pass requires a median improvement beyond noise in at least one metric and no
regression/inconclusive metric. Calibration and comparison raw samples must be independent.

Exit codes: 0 = freeze succeeded or **partial** pass, 1 = regression/inconclusive, 2 = invalid,
missing or unknown evidence. Output files are create-only to avoid accidental overwrite.
Retain all raw artifacts and their hashes; report exact commit/fixture/configuration. Manual
manifest import is supported for existing CSVs with VSYNC timestamps, but timestamps alone
cannot attest device boot identity, authenticity or APK provenance. The automatic runner checks
boot identity before package resets and around each measured run; manually imported manifests
still require independent evidence of the same boot. Use the paired capture runner for new data.

Remaining U10 gates: real release-like builds, physical device runs, actual input-to-present
via frame timeline/Perfetto, GPU/RenderThread, process CPU/PSS/RSS/Java/native/graphics memory,
allocation/GC, visual parity, full provider/renderer/device scenario matrix, integration and CI.
A partial pass in this tool does not authorize a merge.
