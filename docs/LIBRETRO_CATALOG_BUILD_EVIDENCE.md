# Public core catalog build evidence

The Full core catalog validation workflow is artifact-only. It builds every
supported core/ABI pair for Default (baseline) and Optimized, plus A57 for
ARM64. The expected inventory is derived independently from cores/cores.json;
the production planner and the evidence inventory are compared in the shared
core policy test suite.

At the current 60-core inventory the expected matrix is:

| ABI | Default | Optimized | A57 |
|---|---:|---:|---:|
| arm64-v8a | 60 | 60 | 60 |
| armeabi-v7a | 54 | 54 | 0 |
| x86_64 | 58 | 58 | 0 |
| x86 | 53 | 53 | 0 |
| Total | 225 | 225 | 60 |

The counts are not fixed in production; catalog additions and ABI restrictions
change the expected set automatically.

## Worker and aggregate contract

- Only full-catalog workers enable the optional catalog_validation input.
  Regular release, diagnostic and JIT builds keep their previous artifact
  contract.
- Each successful worker verifies the actual binary SHA-256, byte size, ELF
  class/machine/type and every PT_LOAD alignment against the build report and
  Android's 16 KiB requirement. The existing build policy independently checks
  the required Libretro exports, dependencies, linked source evidence and
  effective optimization flags.
- The small catalog-proof-ARTIFACT artifact contains proof.json: exact
  UTF-8 build report, its digest, binary identity, segment alignments, catalog
  digest, checked-out commit, NDK, workflow run ID and attempt. The aggregate
  job downloads these proofs, not hundreds of native libraries.
- The catalog-evidence job requires both the shared policy and every catalog
  build shard to succeed. It rejects missing, additional, malformed, wrongly
  identified, wrong-run or wrong-revision proofs. A successful selective rerun
  can reuse successful proofs from an earlier attempt of the same run and
  checkout, but never another commit or run.
- catalog-build-evidence.json records all build identities, binary/report
  hashes, segment alignments, profile counts and per-ABI profile counts.
  The artifact is retained for 14 days. The report is not a signed release
  manifest or an independent download of all binary artifacts.

## Validation and release boundary

Run scripts/check_core_policy.sh in a complete checkout to exercise the
planner and workflow integration contracts. The full catalog Actions workflow
must then succeed on the final combined revision. A synthetic report/ELF
fixture test proves the aggregation logic, not the actual Android builds.

The catalog report establishes build/link evidence, not gameplay, native
AArch64 differential results, GPU correctness, HDR, copy-free rendering,
performance or physical-device qualification. Those gates and the signed
incremental release/source-package verification remain separate. This report
does not publish anything, modify a production release ref or authorize a
merge.
