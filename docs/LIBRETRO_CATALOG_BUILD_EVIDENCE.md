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
  Android's 16 KiB requirement, using one regular-file descriptor for the hash,
  byte count and ELF headers. Reports and binaries are checked again for
  observable filesystem changes before proof publication. The existing build policy independently checks
  the required Libretro exports, dependencies, linked source evidence and
  effective optimization flags.
- The small catalog-proof-ARTIFACT artifact contains proof.json: exact
  UTF-8 build report, its digest, binary identity, segment alignments, catalog
  digest, checked-out commit, NDK, workflow run ID and attempt, plus the
  actual binary upload's artifact ID and ZIP SHA-256 from upload-artifact.
  The aggregate job downloads these proofs, not hundreds of native libraries.
- Before download the aggregate validates the complete paginated same-run
  Actions REST inventory. It requires exactly one live binary artifact and
  one live proof artifact per planned build (1,020 required artifacts at the
  present 510-build inventory), rejects duplicate IDs, missing pages,
  unexpected build/proof names, expired artifacts and invalid server digests.
  The proof download uses those immutable artifact IDs rather than a name glob.
  The catalog step alone uses download-artifact v8.0.2 with skip-decompress
  and digest-mismatch:error; it retains raw ZIPs and independently checks the
  compressed byte size and SHA-256 against the earlier REST snapshot on one
  open descriptor. Only one regular, unencrypted, stored/deflated proof.json
  member is accepted, with 128 MiB limits on both archive and expanded JSON.
  No ZIP pathname is extracted. The final CLI report is staged and replaced
  only after rechecking the observed input paths; interrupted publication
  does not overwrite an existing report or remove a replacement stage.
- The catalog-evidence job requires both the shared policy and every catalog
  build shard to succeed. It rejects missing, additional, malformed, wrongly
  identified, wrong-run or wrong-revision proofs. A successful selective rerun
  can reuse successful proofs from an earlier attempt of the same run and
  checkout, but never another commit or run. Catalog-only binary, proof and
  diagnostic uploads can replace their previous names on a rerun; an earlier
  proof cannot authorize a replacement binary upload, even if its name or
  uncompressed binary hash stays unchanged.
- catalog-build-evidence.json records all build identities, binary/report
  hashes, segment alignments, profile counts and per-ABI profile counts,
  binary/proof artifact IDs, server ZIP digests/sizes and the SHA-256 of the
  REST inventory snapshot. The artifact is retained for 14 days. The report
  is not a signed release manifest or an independent download of all binary
  artifacts. The server ZIP digest is metadata compared to the upload output;
  the aggregate independently rehashes every raw proof ZIP and sets
  proof_zip_digests_verified=true only after all such checks. It does not
  download or independently hash the raw native-library ZIPs. The filesystem
  identity checks reject observable changes, not all adversarial races after
  validation. Consumers still need to verify actual binary
  and build-report hashes before execution or promotion.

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
