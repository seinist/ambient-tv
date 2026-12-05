# Consolidated Libretro device qualification

The manual **Core device qualification (aggregate trusted runs)** workflow
collects the results of successful trusted Android device-validation runs into
one catalog-wide, exact-source coverage report. It does not execute emulators
on the hosted aggregation runner, publish cores, or grant release approval.

## Required coverage

The matrix is derived from the selected source commit's `cores/cores.json`,
including every core's ABI restrictions. For each eligible core:

| ABI | Required runtime page sizes | Required public profiles |
| --- | --- | --- |
| arm64-v8a | 4096, 16384 | baseline, optimized, optimized-a57 |
| armeabi-v7a | 4096 | baseline, optimized |
| x86_64 | 4096 | baseline, optimized |
| x86 | 4096 | baseline, optimized |

The current catalog has 60 core IDs and 225 core/ABI pairs, giving 285
core/ABI/page-size cells, 510 distinct binary profile combinations and 690
profile/page-size checks. The numbers are computed, not fixed limits. ARM64's
A57 binary is tested on both page sizes; this is not proof of speedup on a
Cortex-A57. Additional device models, 16 KiB on other ABIs where available,
GPU/renderer modes and app-process integration remain separate gates. The two
internal JIT candidate profiles do not count as extra public profiles.

## Operator procedure

1. Build the full catalog and the benchmark runner at the exact same trusted
   main commit using their manual artifact workflows. Retain the successful
   catalog and runner run IDs and the catalog-build-evidence artifact.
2. On trusted Android runners, dispatch **Core device validation (trusted Android
   runner)** with those same run IDs and the appropriate ABI and local legal
   fixtures. Set `page_size` explicitly: run ARM64 on both 4096 and 16384-byte
   devices; cover the remaining ABIs on 4096-byte devices. The workflow selects
   exactly one authorized ADB device matching the requested ABI and page size.
   If more than one device matches, configure `ANDROID_SERIAL` on the trusted
   runner to identify the intended target. Every shell benchmark and optional
   JIT app-process test uses that selected serial; measured page sizes must
   match the request. The default is 4096, so explicitly select 16384 for JIT
   publication evidence. A run may cover all cores for an ABI or a subset.
   Use multiple subset runs if fixture provisioning or runtime requires it.
3. Before the device-summary artifacts expire, dispatch **Core device
   qualification (aggregate trusted runs)** on main with the exact source SHA,
   catalog run ID, runner run ID, and comma-separated device run IDs. The source
   may be an ancestor of current main: the workflow reads that source's catalog
   as data and checks all run metadata against the selected commit. It never
   executes code from an arbitrary input commit.
4. Download the `core-device-qualification` artifact. The report lists each
   required missing cell, covered cells with their device run IDs, binary/build
   report SHA-256 identities, and state validation limitations. A missing cell
   makes the workflow fail, but its partial report remains available for planning
   the next subset run. Invalid provenance or contradictory evidence fails
   before a coverage report is accepted.

Device summaries must include `runner_run_id`, `device_run_attempt` and
`expected_page_size` in addition to `source_sha`, `catalog_run_id`, and
`device_run_id`. The aggregate workflow rejects stale summaries from earlier
attempts of a rerun and checks that every measured page size matches the
requested target. Earlier artifacts without these bindings cannot be combined. Generate new device summaries with the
updated trusted workflow rather than retroactively relabeling old evidence.

The workflow uses only read permissions and a GitHub-hosted runner. It checks
repository, workflow path, manual dispatch event, successful completion,
main branch, exact source SHA and artifact name/run identity before accepting
the summary. The consolidator also checks pinned upstream core commits, complete
public profile sets, at least three paired rounds, output hashes, performance
acceptance, timing structure and consistent binary/build-report/runner digests
across runs. Median and per-round regression limits, relative spread, and
frame-budget overruns are recomputed from paired timing summaries, including
any selected internal JIT candidates. It also downloads the trusted `catalog-build-evidence` artifact,
checks its exact run attempt and catalog byte digest, requires all 510 (current
catalog) public build proofs and matches every observed device binary and
build-report digest to that independent build evidence, including upstream pins,
NDK and 16 KiB ELF load alignment. It independently downloads the benchmark
runner artifact for each covered ABI and matches its SHA-256 against the
reported runner identity. It relies on the trusted device workflow for
the actual measurements and does not independently replay the underlying trace
files.

For a local, offline inspection of already downloaded summaries:

```bash
python3 scripts/core_device_qualification.py \
  --catalog cores/cores.json \
  --source-sha "$SOURCE_SHA" \
  --catalog-run-id "$CATALOG_RUN" \
  --runner-run-id "$RUNNER_RUN" \
  --catalog-run-attempt "$CATALOG_ATTEMPT" \
  --build-evidence downloaded/catalog-build-evidence.json \
  --runner-run-attempt "$RUNNER_ATTEMPT" \
  --runner-artifacts downloaded/runners \
  --output qualification.json \
  downloaded/device-runs/*/summary.json
```

Place each downloaded runner binary at `downloaded/runners/<ABI>/core-benchmark-runner`.
Use the catalog from the selected source. This local command does not query
GitHub and therefore does not independently establish run authenticity.


## Pre-execution artifact integrity

The benchmark-runner build uploads `runner-receipt.json` alongside the ABI
binary. The receipt binds the runner's exact SHA-256, byte length, ELF class,
machine and load alignment (validated against the requested ABI) to the
trusted source SHA, run ID and build attempt. A retained successful ABI job
from an earlier attempt of the same completed run may be used. Rebuild old
runner artifacts that lack the receipt.

Before any native test or core benchmark executes on the self-hosted Android
runner, the device workflow checks the exact trusted catalog and runner run
identities, then runs `core_device_preflight.py` against all selected downloads.
It requires the complete reconciled catalog evidence, validates each selected
public core's binary and build-report hashes, byte count, core/ABI/profile/pin
identity and ELF load alignment, and rejects missing or unexpected artifact
directories. Optional JIT candidates use their trusted JIT workflow provenance
and matching build report, not a public catalog build proof. Citra native test
executables also receive an ARM64 ELF preflight before ADB transfer. The
subsequent aggregation independently checks measured runner and core digests;
the receipt does not substitute for measured or independently reconciled
evidence. This is a fail-closed pre-execution check on a trusted runner, not an
atomic filesystem snapshot or a release authorization.

## Fixture and transfer integrity

The shell runner inventories regular content and BIOS files and all directories
(including empty ones) before staging. Each tree is limited to 100,000 entries,
64 levels and 256 GiB. Symlinks within the fixture, special files and ambiguous
control-character/backslash names are rejected. The ADB destination is checked
for the exact path/type inventory and matching file digests before execution.
The original fixture and device serial, build fingerprint and ABI list are
rechecked after the capture; the original build report bytes are retained.

Paired rounds and correctness replays include the directory inventory in their
identity, and the JIT app fixture digest binds it as well. The app replay uses
the same bounded inventory to stage its ZIP, including explicit UTF-8 filenames,
empty directories and historical timestamps (clamped to the ZIP date range).
Keep benchmark output and staging directories outside the source fixture trees.

These checks are for controlled local test fixtures on trusted runners. They
are not an atomic filesystem snapshot against arbitrary concurrent writers,
and the actual Android ADB/Toybox and app ZIP reader are part of the hardware acceptance matrix.

The optimized-candidate collection helper (`scripts/core_verified_candidates.py`)
reuses the same strict summary, catalog and runner validators. Before it imports
an ARM64 candidate, both 4096- and 16384-byte runtime proofs must come from the
same catalog and runner runs and match the exact binary and build-report hashes.
Other catalog ABIs require 4096-byte coverage. Its proof records each selected
device attempt and page size. `device_page_evidence` also retains the validated
workload, paired baseline/candidate measurements and state evidence for that
exact page. The aggregate `state_validation` is `verified` only when every
required page has verified state coverage; otherwise it is `limited`, with
page-specific reasons. Other legacy top-level run fields describe the newest
selected run, not all devices. Selection still prefers the newest passing
proof per page; it does not search older runs solely to improve state coverage.
This is a candidate-collection guard, not an automatic production-release or
JIT-promotion decision.

## Meaning of the report

- `shell_matrix_complete`: each required cell has a trusted passing
  paired shell-runner report for every public profile. It does not establish
  real app performance, renderer or gameplay parity.
- `full_state_coverage`: every required cell additionally has a passing
  bidirectional state-interchange and rewind proof. An explicit state limitation
  remains visible and does not count as full state coverage. A later successful
  verified run for the same cell may satisfy that missing evidence.
- `catalog_builds_bound`: all observed device binaries and build reports match
  the complete reconciled build evidence; the report records the exact catalog
  bytes and build-evidence SHA-256, catalog run ID and attempt. This does not
  certify the untested device cells.
- `runner_artifacts_bound`: each covered ABI's reported benchmark runner matches
  the independently downloaded artifact. `runner_sha256_by_abi`,
  `runner_run_attempt` and `device_run_attempts` retain the corresponding evidence.
- `binaries`: each unique public core/ABI/profile's binary SHA-256 and
  build-report SHA-256. Different hashes for the same combination cannot be
  silently combined.
- `coverage[].run_evidence`: every accepted run for the cell, sorted by run ID,
  retaining the run attempt, device fingerprint, renderer, core pin, runner/NDK,
  input/content/settings and fixture digests, measured window and paired rounds.
  Each selected profile retains its binary digest, round timing/overrun metrics,
  trace/thermal/build-report digests and output hashes. Verified state runs also
  retain rewind and forward/reverse state-interchange evidence; limited runs retain
  the explicit reason, never an unverified state proof. Different devices or
  legal fixtures remain individually identifiable. FPS is retained when present;
  its absence is not filled with a guessed value. The fingerprints are reported
  by the trusted runner, not an independent hardware-model attestation. The
  aggregate still does not replay the traces or demonstrate app/GPU performance.

The workflow's exit status tests shell matrix completeness; inspect
`full_state_coverage` and review any state limitations separately. A green
aggregation is not the final release decision. Real Android app-process validation,
Vulkan/HDR/zero-copy/lease and fallback behavior, controller and UI integration,
NAS/SAF I/O, firmware, install/rollback, Shield/A57 and other device-model
qualification, and the final full CI/deep audit remain required.

The existing trusted device runner is deliberately restricted to main. This
workflow does not bypass that restriction or authorize executing a PR branch
on a self-hosted Android runner. A draft PR cannot acquire main-only device
evidence for its unmerged head through this workflow. Coordinate a reviewed
trusted validation strategy before any release or merge gate requiring such
evidence; do not treat results from an older head as current qualification.
