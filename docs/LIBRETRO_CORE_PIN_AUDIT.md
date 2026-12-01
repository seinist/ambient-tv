# Pinned core source audit

The core updater distinguishes a moving upstream branch from a source audit
of the current catalog. Neither source operation compiles or publishes cores.

```sh
./build.sh cores-check
./build.sh cores-update
./build.sh cores-audit
./build.sh cores-audit melondsds,citra2018,yabause
```

- **cores-check** reports potential upstream updates.
- **cores-update** changes only compatible catalog pins after source preflight.
- **cores-audit** checks the exact pinned revisions, including unchanged pins,
  without resolving moving branch heads or writing the catalog. An unsuccessful
  source audit returns a nonzero exit status. Other selected sources are still
  checked. Selecting a variant sharing a repository and branch includes its
  sibling variants; melonDS additionally checks its pinned wrapper/engine pair.

## Source preparation

The audit and update paths reuse fetched source bytes and prepare independent
snapshots for Default (baseline), Optimized and A57 (ARM64 only). They check
the reviewed source anchors and required Android build entrypoints. The NDK
path checks flag preparation, including SameBoy generated-source retention;
the ARMSX2 path requires its Android dependency script but does not execute it.
Citra and Yabause additionally apply their JIT candidate recipe in a clean
disposable Git checkout, resetting tracked and generated files between profiles.
A rejected candidate retains the old pin. The melonDS candidate-specific paired
source check remains separate from public-profile source preparation.

The manually dispatched **Pinned core source audit** Actions workflow provides
the same read-only check on a selected checkout, with a retained text log and a
failing status when any source fails. It is not automatically triggered for every
PR commit and requires no signing secrets.

## Limits

This is not a complete checkout/build of every upstream project. Sparse source
preflight checks reviewed files; it does not resolve every transitive build
dependency or inspect all compiler flags from the eventual linked binary.
JIT preparation checks patch applicability but does not compile or execute
upstream code. A passed source audit is not proof of a successful Android
build, a native ARM/GPU test, device compatibility or release eligibility.

Full catalog build/link evidence, native differential tests, signed release
verification and device qualification are separate requirements. See
[Catalog build evidence](LIBRETRO_CATALOG_BUILD_EVIDENCE.md) and
[Device qualification](LIBRETRO_DEVICE_QUALIFICATION.md).
