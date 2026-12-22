# Libretro capability audit – follow-ups after PR #406

RomM is its own system (DOCUMENTATION 4.12). This document tracks **implemented code**, **device acceptance criteria**
and **unimplemented features**. A core appearing in the catalog does **not** establish that it runs.

## Core expansion and rendering evidence (#594)

This section supersedes earlier catalog counts and renderer bring-up statements below
where the stacked #583/#594 development branches implement newer behavior. The older
sections describe historical stages, not the current release status. The authoritative
build inventory and ABI restrictions are in [cores.json](../cores/cores.json).
At reviewed snapshot `a87c703e`, 60 core IDs are pinned and all 60 have a compiler
evidence rule. This is a static inventory comparison, not a passed build matrix.
Subsequent catalog additions must carry equivalent evidence.

| Core | Source-level optimization at reviewed snapshot | Software-frame path | Native core Vulkan image / lease |
|---|---|---|---|
| PrBoom (Doom) | Mouse button callback snapshot | Existing direct framebuffer hardened for exact dimensions, read/write access, pixel alignment, pitch and bounds | Not established |
| TyrQuake (Quake) | Unrolled palette conversion | Existing direct RGB565 framebuffer path hardened with write-access, alignment, stride and size checks; fallback retained | Not established |
| vitaQuake II | Contiguous audio ring-buffer copies | Direct RGB565 path with transient loan recovery, same-geometry frame duplication, padded-row fallback and invalidated heap guard; host presentation regression passed. Hardware rendering uses the OpenGL ES backend `scripts/native_core_candidates/vitaquake2_gles.c` (batched ref_gl) | Not established |
| PokeMini (Pokémon Mini) | Counted mono-to-stereo upmix | Frame-local shared framebuffer for normal LCD output; legacy buffer for screen rumble or failed negotiation | Not established |
| FreeIntv (Intellivision) | Unrolled audio accumulation | Frame-local XRGB8888 multi-screen compositor with padded stride and heap fallback; persistent STIC/OSD frame retained | Not established |
| Virtual Jaguar | Reduced analog input callbacks | Persistent software output preserves pixels in partially updated modes; no temporary direct lease claimed | Not established |
| Opera (3DO) | Digital input snapshot; ARM NEON fixed-CLUT scanlines for 0RGB1555/RGB565/XRGB8888 with scalar fallback | Persistent software output; dynamic scanline width and VRAM layout preclude a simple temporary direct lease | Not established |
| vecx (Vectrex) | Two joypad bitmask snapshots, scalar/analog fallback | GLES hardware source; native Vulkan not established | Not established |
| o2em (Odyssey²/Videopac) | NEON frame-mix arithmetic, scalar tail | Software frame; direct loan requires separate audit | Not established |
| Gearcoleco (ColecoVision) | TMS9918A/F18A palette, tile and sprite fast paths; bounded ROM/media reads | Optimized/A57: frame-local RGB565 output after geometry negotiation, validated padded stride and heap fallback; persistent core-owned storage retained for screenshots, pause and key mapping | Not established |

The Gearcoleco row reflects the later source changes in `25da3602` and subsequent follow-ups, including the current `ambient_gearcoleco_frame_target` implementation and `scripts/test_core_gearcoleco_loan.py`. The production loan checks geometry, RGB565 format, write access, pointer alignment, bounded stride and address arithmetic. It is not retained across frames; the native core screenshot pointer stays heap-owned. Local host-stub regression evidence is not an Android or GPU test. Acceptance requires the complete pinned core build and device execution.

These are source findings only; **no Android gameplay, measured speedup, physical HDR
signal or full zero-copy qualification is asserted**. The first five compiler checks
identify frontend translation units, and Jaguar/Opera their input translation units.
Compiling a translation unit is not proof of SIMD codegen, correct pixels, performance
or use of a direct path at runtime. Patch anchors and optimized-profile selection
are separate source/build contracts.

### Three public core profiles (repository owner requirement, 2026-11-30)

Exactly three public Ambient TV binary types are the target for every supported
core and ABI. Keep the existing internal profile keys stable for migration and
incremental builds:

| Public name | Internal key | Scope |
|---|---|---|
| Ambient TV Default | baseline | Stable, compatibility-qualified optimizations; all supported ABIs |
| Optimized | optimized | Additional correctness- and performance-qualified optimizations; all supported ABIs |
| A57 | optimized-a57 | ARM64 Cortex-A57 tuning; fall back to Optimized, then Default, when unavailable |

JIT, PGO, LTO, architecture experiments and renderer candidates remain internal
build/test mechanisms, not extra public binary types. Promote proven changes into
one or more of these three profiles. A source/import origin (including Buildbot)
is not an Ambient TV performance profile. Preserve explicit trust/consent for
unsigned sources; never relabel an unsigned binary as a signed Ambient TV release.

Migration must retain existing binaries, SRAM, saves and state compatibility
checks, normalize old public choices without selecting an incompatible ABI, and
avoid separate save namespaces solely due to the selected performance profile.
The release workflow, signed channel/index/manifest, updater, resolver, UI,
backup/sync, Full/Modular packaging and rollback paths must all agree. Build only
changed core/ABI/profile combinations after the initial complete release.

The three-profile publication allowlist, app source migration and automatic
resolver are implemented in the stacked branch. All nine retired preference
keys map to Optimized (or A57 for tune-a57); legacy installed binaries keep
separate, unchanged origin/rollback slots. AUTO and Buildbot are policy/origin,
not extra Ambient TV types. Global and game-specific selectors use the same
public list, and storage accounting includes independently installed Buildbot
files. Acceptance covers Android UI, backup/restore, CI and device qualification.

Authenticated channel indices now retain a persistent high-water mark in the
app's private no-backup directory, separately for each repository/pinned-key
identity and each of the three public profiles. The ledger records the current
tag, canonical UTC creation time, manifest SHA-256 and up to 4096 previously
accepted tags per profile. It is loaded before allowing missing-index history
fallback and atomically replaced before a newer verified index is returned.
An exact current revision is idempotent; stale timestamps, rewritten current
tags, historical tag reuse, corrupt ledgers and failed checkpoint writes are
integrity errors, not an automatic downgrade to Buildbot. Existing installed
offline binaries and explicit local binary rollback are separate from this
remote index guard.

The local ledger has a bounded binary format and an accidental-corruption
checksum, not a second signature or a hardware-protected monotonic counter.
A stable per-profile file lock now serializes the complete load/compare/save
transaction across cooperating processes. Cached positive and missing-index
results are rechecked against the current ledger; the legacy-history return
path also rechecks absence. A live guard rejects a deleted or regressed ledger
rather than replacing it with a new checkpoint. The cross-process protocol was
exercised with real concurrent JVM processes and file locks; Android process
and filesystem qualification remains pending. It does not protect against
deletion/restoration of all app data, deliberate local tampering,
trust-key/repository changes, or guarantee power-loss durability of directory
metadata. A later update can still race with a lookup after its final check.
The first lookup on a device with no ledger still uses the existing signed
history fallback if the channel has no index. Atomic file replacement and
file force are implemented; power-loss durability of directory metadata and
Android filesystem/DI integration remain device/Gradle qualification gates.

### Recoverable local core installation

The active binary, previous binary and their two origin metadata files now
share a recoverable per-core, per-origin slot transaction. Installation,
rollback and legacy Buildbot destination migration prepare snapshots before
touching live paths. A single directory rename publishes the pending journal;
another rename commits it. An interrupted pending transaction restores all
four original paths before the manager returns installed binaries, metadata,
rollback availability or performs another mutation. A committed journal is
only cleaned, never rolled back. Hard links normally retain immutable binaries
without another full copy; filesystems without link support use file copies.
Existing profile directories and save namespaces remain unchanged.

Host regression tests cover every initial slot-presence combination, failures
at each cooperative checkpoint, interrupted migration, hardlink aliases,
obstructed metadata and incomplete journals. Separate JVMs were actually
halted during the operations and reopened for recovery. The manager-level
Robolectric regression is present but still requires the Gradle integration
run. The journal assumes the app's single serialized core manager and private
filesystem. It is not a cross-process locking protocol or a power-loss
durability guarantee; recovery can remain blocked by storage errors until the
filesystem permits restoring the original slots. The existing remote index
rollback protection is independent.

### App-side signed metadata validation

The Android channel now shares one exact-byte ECDSA verification and strict
UTF-8/JSON boundary for indexed and historical manifests. The index envelope
and release-discovery responses use the same grammar validator. Duplicate keys
are rejected at every object depth after decoding JSON escapes; malformed
strings, nonstandard constants, ambiguous field types and missing required
trust fields fail closed before deserialization. Index manifests require
explicit version 1, tag, creation timestamp, profile and core array; historical
manifests retain the old optional version/profile/created defaults but must
explicitly contain a tag and core array. Every core record requires a typed
identity, archive digest and integer size. Existing signature, manifest
identity, ABI and revision checks still apply before release selection.
The complete authenticated index is validated and indexed by canonical asset
name before advancing the persistent revision guard; subsequent core lookups
use that index rather than scanning the manifest again. Both indexed and legacy
manifests reject compressed archive sizes outside 1 byte through 128 MiB (the existing
installer limit). This does not change profile fallback or signature policy.

Validation is bounded to 8 MiB, 64 levels of nesting, 16384 keys per object and
1024 UTF-16 code units per key. Unknown fields remain forward-compatible within
those grammar and resource limits. The validator avoids building a second full
JSON tree and checks cancellation during scanning. Host tests exercised real
JCA ECDSA P-256 signatures and Python-generated JSON, including OpenSSL-signed
synthetic manifests with 225/225/60 entries and escaped duplicate keys. Android
serialization, HTTP, Gradle and final combined-head device qualification remain
separate acceptance gates.

The Android installer consumes the complete physical compressed ZIP stream,
including the unread central-directory/comment/trailer suffix, within the
compressed limit. Signed downloads additionally recheck the manifest's exact
size and SHA-256 on the bytes actually consumed during extraction, before ELF
validation or any active/previous slot rotation. This is a local streaming
check, not a second network download. The unsigned Buildbot/manual ZIP path
retains its local-entry selection behavior (it is not a full central-directory
structural validator), but its compressed budget also applies through physical
EOF. Synthetic host ZIP/ELF/slot tests exercise all four ABIs and 4/16 KiB
page-size contracts; Android/Robolectric and actual device loading are still
separate gates.

### Signed release snapshot and recovery

All public profile releases now independently reconcile the final signed snapshot
against the full catalog planner, exact disjoint build/reuse identities and
verified build evidence. New ZIPs are checked against the independently verified
inner binary digest; the staged ZIPs, deduplicated source archives, evidence,
manifest and signature have an exact SHA-256/size inventory. Historical source
archives are referenced rather than uploaded again. A new draft is made visible
only after its paginated REST asset inventory matches every expected uploaded
asset, including server SHA-256, size and uploaded state. The same check and
recipe freshness gate run again before the app channel ref advances. Missing
server digests for newly uploaded assets fail closed after bounded retries.
This is not an atomic transaction across GitHub release, asset and Git ref APIs.
New and reused core ZIPs must also satisfy the Android installer's 128 MiB
compressed and expanded limits. The release gate checks the single canonical
local entry against the central directory, CRC, exact compressed extent and
actual bounded decompression; stored and raw-deflated seekable ZIPs from the
production zip -q -X command are supported. Noncanonical historical ZIPs may
require repackaging or rebuilding rather than bypassing this gate. Reuse adds
a local verification pass, not an unconditional native rebuild. Host tests
compared the Python gate with the real Kotlin/JDK archive extractor at the
128 MiB expanded boundary and one byte beyond; Android execution remains
unverified.

Signed history uses the same strict UTF-8/unique-key JSON decoding as the index
publisher and validates all signed core identities, including entries outside the
requested subset. A valid new ECDSA signature over the exact same manifest does
not cause repeated index repair; a distinct signature is authenticated with the
pinned key before it is treated as equivalent. Repair of an absent index still
requires a complete unchanged signed snapshot and revalidates referenced assets.
Index-only repair now also validates the actual installable ZIP layout and
binary size before restoring the channel ref. Historical assets whose signed
compressed size is already over the installer limit become individual rebuild
requirements during planning; other unchanged core/ABI entries remain reusable.

The release snapshot gate and ref publisher now share the app-facing admission
contract: version/profile/tag/UTC creation time, canonical core/ABI/asset
identity, digest and archive size, duplicate detection, optional typed commit
and repo fields, 16384 core entries, Unicode and JSON structure limits. The
8 MiB limit includes base64 expansion and the exact envelope framing, checked
before encoding or draft creation. The admitted signature bytes are also bound
to the final staged inventory. The no-change index comparison checks admission
even for identical authenticated digests; non-admissible historical snapshots
cannot silently pass index repair. An authenticated predecessor still supplies
the monotonic timestamp barrier even if its old core entries are not admissible.
An invalid historical snapshot may require a new release or manual repair.

Release and reuse verification now bind the signed outer ZIP digest, inner
binary digest and ZIP metadata to the same regular no-follow file descriptor.
The complete staged inventory is rechecked against observed device/inode,
mode, size, mtime and ctime before returning; already verified ZIP and metadata
bytes are not hashed a second time. Only source packages need an additional
full read in that final inventory phase. Manifest/signature reads retain the
8 MiB limit, build-evidence JSON is bounded to 128 MiB. The central-directory
footer and exact single-entry extent are checked before ZipFile parsing, with
ZIP64/multidisk/extra-directory layouts rejected. Production seekable zip -q -X
archives and ordinary ZIP comments remain supported; noncanonical historical
archives may need repackaging. Reuse and index recovery also recheck the
observed staging directory, reject symlink/special-file inputs and check file
identity before descriptor-relative cleanup. These are observed-change checks,
not atomic filesystem transactions or a guarantee against arbitrary concurrent
writes after the final check. The new host regressions are discovered by the
shared test_core_*.py policy gate.

The local roundtrip exercised all three public profiles with 260 synthetic
core/ABI jobs each, null/delta/full selection, historical source reuse and actual
Git/OpenSSL promotion. The snapshot tests used real fixture ZIPs and files,
including a 264-asset inventory and paginated REST responses; the workflow's
draft/publication gate was executed in Bash with external GitHub calls modeled.
These are host integration regressions, not actual GitHub release publication,
Android binary/ELF builds, device execution or final combined-head CI. Those
acceptance gates remain outstanding.

### Shared direct ROM mount resources

Remote direct-ROM mounts (single-file discs or the GDI descriptor plus at most
eight tracks) now share one proxy callback worker and one four-block LRU cache.
The default retained data budget is 1 MiB plus one lazy 256 KiB short-read
scratch buffer per mount, rather than per file. Cache identity includes the
individual file owner; failed or interrupted fills cannot publish recycled
bytes belonging to another track. Closing a file discards its cache entries.
Local SAF mounts continue to use original seekable provider descriptors and
do not start a proxy worker.

Mount construction is all-or-nothing: a failed open, size mismatch, total
size overflow or cancellation closes all acquired descriptors. Each remote
descriptor owns a close-once lease until its release callback, including
after native FD detachment. The worker is stopped only after the builder and
all descriptor leases are released. A failing remote close does not stop
callbacks for other tracks.

Host regressions covered nine-file cache sharing, short reads, offsets beyond
5 GiB, interrupted reads and concurrent lease release. The complete mount
class was also exercised with modeled Android FD callbacks. Real Android
FUSE/SAF and NAS behavior, including release timing, throughput, latency,
cache hit rate and core-specific direct VFS compatibility, must still be
measured on devices. Sharing a worker serializes track I/O, so this is a
bounded resource improvement, not a measured throughput improvement.

### Whole-catalog performance audit

Do not limit optimization to the new systems. The following inventory covers the
50 existing core IDs and the ten additions registered as of the 60-core snapshot.
Each group lists *work to evaluate*, not a claim that the improvements are missing
or universally beneficial. Reuse existing optimized paths; verify each one
individually and record why a proposed optimization is unsafe or slower.

| Core IDs | Priority audit targets |
|---|---|
| mupen64plus_next_gles3, parallel_n64 | RSP/RDP, asynchronous GPU submission, Vulkan scanout leases and frame pacing |
| melondsds, noods | CPU execution, 2D/3D, VRAM and capture, direct framebuffers; validate the melonDS GPU candidate |
| citra2018, panda3ds | ARM64 Dynarmic/FastMem, shader JIT/cache, texture upload and GPU synchronization |
| dolphin, cemu, ppsspp, flycast, armsx2 | CPU/JIT, texture/pipeline cache, async submission and source image lifetime where the core supports Vulkan |
| mednafen_saturn, yabasanshiro, yabause, ymir | SH2 execution, VDP1/VDP2, audio DSP, SIMD, memory bandwidth and frame timing |
| pcsx_rearmed, swanstation, mednafen_psx_hw | CPU recompiler, GPU command batching, CD I/O, Vulkan image ownership where applicable |
| snes9x, snes9x2010, bsnes | PPU/DSP, NEON, thread scheduling, software target stride and rewind |
| genesis_plus_gx, picodrive | VDP/audio, CPU/SH2, palette expansion and direct output |
| nestopia, fceumm, mesen, gambatte, sameboy, mgba, gpsp | CPU/PPU hotpaths, low-overhead audio/input and direct software frames |
| mednafen_pce_fast, mednafen_supergrafx, mednafen_ngp, mednafen_wswan, mednafen_vb, mednafen_lynx, handy, race, stella2014, prosystem, a5200 | CPU/video/audio loops, SIMD where beneficial, low-copy presentation and latency |
| vice_x64sc, vice_x64, vice_xscpu64, vice_x128, vice_xvic, vice_xplus4, vice_xpet, vice_xcbm2, vice_xcbm5x0 | Per-machine CPU/video/audio hotpaths, state/I/O and framebuffer ownership |
| prboom, tyrquake, vitaquake2, pokemini, freeintv, virtualjaguar, opera, vecx, o2em, gearcoleco | Per-core input, scanline/palette/audio optimizations, verified direct output; native Vulkan only where technically justified |

#### Per-core completion decisions (static recipe evidence)

Reviewed repository snapshot: `4117ef8c1f66edd1f90c82a9bf6f22f80291c456`. All 60 catalog IDs are present in
the compiler-evidence registry; 52 have literal source-patch entries and eight
use the dedicated source-patch helpers. The table records the **existing
source-level implementation and decision**, not a claim that the pinned source
has been built or executed on the final combined head. Source paths are
representative anchors, not the complete linker dependency graph; the
authoritative per-ABI/profile contracts are
[`patched_sources()`](../scripts/core_hotpath_patches.py),
[`requirements()`](../scripts/core_acceleration_audit.py) and the
[pinned catalog](../cores/cores.json). Actual patch application and link evidence
remain mandatory.

**Profile key:** O = Optimized, A = A57 (ARM64 only), D safety = the
Default compatibility subset is explicitly registered for this core, not the
whole optimized patch set. F = a separate frontend-frame contract is listed in
`core_vulkan_frame_contract.py`; that flag alone does not establish a native
GPU image or zero-copy. All 60 cores retain Default for supported ABIs.
Compiler/JIT options remain subject to the actual recipe and candidate gates.
For every row below the decision is to retain the implemented path and
qualify it, not to start another source rewrite without a reproduced
abnahme-relevant defect or measured bottleneck. A missing Android/device
result is a qualification gap, not evidence that an implementation is missing.

| Core | Representative source anchors | Recipe scope | Implemented optimization and decision |
|---|---|---|---|
| `nestopia` | `libretro/libretro.cpp`; `source/core/NstVideoRenderer.cpp`; `source/core/NstState.cpp` | O/A; D safety | Audio/video option ordering, frame geometry, output buffers, state and renderer hotpaths. Retain renderer/state semantics; require the integrated option-transition and gameplay tests. |
| `snes9x` | `libretro/libretro.cpp` | O/A | NEON RGB565 high-resolution blending with scalar tail; CPU/DSP compiler evidence. Retain exact blend arithmetic; qualify frame output and DSP timing before changing the PPU. |
| `gambatte` | `libgambatte/libretro/libretro.cpp` | O/A; D safety | Packed-pixel ghosting blend; RGB565/resampler build evidence; audio compatibility subset. Retain history and resampler semantics; compare temporal output and audio. |
| `mgba` | `src/platform/libretro/libretro.c`; `src/platform/libretro/libretro-audio.c` | O/A; F | RGB565 temporal blending, guarded color-LUT path, audio conversion and software frame loan. Keep LUT path scalar where gathers are unsuitable; qualify frame and audio paths. |
| `genesis_plus_gx` | `core/sound/sound.c` | O/A | Unity-gain FM mixing fast path; RGB565 and ARM32 assembly recipe. Preserve fixed-point rounding and audio output; require game-level comparison. |
| `mednafen_pce_fast` | `libretro.c`; `mednafen/pce_fast/vdc.c` | O/A | Digital input, VDC sprite blend and SAT DMA. Keep priority and timing rules; qualify output rather than introducing a new renderer. |
| `mednafen_ngp` | `mednafen/state.c`; `mednafen/ngp/gfx.c` | O/A | Fixed-capacity serialization, AV transition and NEON scanline conversion. Preserve savestate format and palette/geometry transitions. |
| `mednafen_wswan` | `mednafen/state.c`; `mednafen/wswan/tcache.c`; `mednafen/wswan/gfx.c` | O/A | Fixed-capacity serialization, tiled rotation, compact bitplane and color tile composition. Preserve state layout and display orientation/priority. |
| `handy` | `libretro/libretro.cpp` | O/A; D safety | Packed-pixel temporal blend; CRC loader and Blip/stereo audio compiler evidence. Preserve exact packed rounding and state/media behavior. |
| `stella2014` | `libretro.cxx` | O/A | Palette/ghosting packed-pixel SIMD and scalar fallback; 6502/TIA build evidence. Preserve decay arithmetic and frame history. |
| `mednafen_vb` | `mednafen/state.c`; `mednafen/vb/vip.c` | O/A | Fixed-capacity serialization and VIP brightness/LUT/prescale path. Retain existing display modes; no native Vulkan claim. |
| `mupen64plus_next_gles3` | `custom/mupen64plus-core/plugin/emulate_game_controller_via_libretro.c` | O/A; F | Idle-stick/deadzone fast path; per-ABI dynarec, ARM ParaLLEl RSP/RDP and frame-contract path. Preserve controller response and the ABI-specific GLES/RDP fallbacks. |
| `pcsx_rearmed` | `frontend/libretro.c`; `frontend/cspace.c` | O/A; D safety | Peripheral input dispatch, BGR555/BGR888 conversions, wrapped-row tails; async GPU/CD and per-ABI dynarec evidence. Preserve lightgun/mouse and VRAM wrapping; do not replace the proven renderer without measurements. |
| `fceumm` | `src/drivers/libretro/libretro.c` | O/A; F | Digital turbo input mask, NEON audio processing and direct software output contract. Retain scalar fallback and exact NTSC/audio behavior. |
| `mesen` | `Libretro/libretro.cpp`; `Core/DefaultVideoFilter.cpp` | O/A | Tail-only state zeroing and per-frame 512-entry scanline palette. Preserve state bytes and current-frame palette; qualify software output. |
| `snes9x2010` | `libretro/libretro.c` | O/A | In-place high-resolution blend with safe direction/tail; threaded PPU build contract for optimized profiles. Require timing/audio/state parity for threaded PPU; retain baseline fallback. |
| `bsnes` | `bsnes/target-libretro/libretro.cpp`; `bsnes/target-libretro/program.cpp`; `libco/arm.c` | O/A | Per-poll joypad snapshots and ARM32 libco switch changes. Keep ARM32-only coroutine change and other ABI/device fallbacks. |
| `sameboy` | `libretro/libretro.c` | O/A; D safety | Bounded audio-buffer growth/upload and multidevice frame row copying. Retain backpressure and multidevice layout; avoid changes to emulated timing. |
| `gpsp` | `libretro/libretro.c` | O/A | NEON packed-pixel temporal mixing; scalar LUT where gather is unavailable; dynarec evidence. Keep exact scalar color correction and verify JIT/geometry on each ABI. |
| `picodrive` | `cpu/sh2/compiler.c`; `pico/sound/mix.c` | O/A | SH2 block hash and stereo mixing; ABI/profile-specific SH2 dynarec compiler evidence. Keep interpreter where the recipe does not enable SH2 JIT; qualify timing/state before promotion. |
| `mednafen_supergrafx` | `libretro.cpp`; `mednafen/pce_fast/vdc.cpp`; `mednafen/pce_fast/vpc_mix_inner.inc` | O/A | Digital input, VDC tile/sprite/SAT DMA and VPC priority mixer. Preserve dual-VDC priority/overlap semantics and linked inner-mixer evidence. |
| `race` | `libretro/libretro.c`; `graphics.c` | O/A; D safety | Clipped 2-bit sprite-row/palette fast path; software graphics. Retain clipped row and priority rules; check persistent scanline lifetime before any frame-loan change. |
| `mednafen_lynx` | `mednafen/state.cpp`; `mednafen/lynx/mikie.cpp`; `mednafen/lynx/susie.cpp` | O/A | Fixed-capacity serialization, per-scanline palette and Suzy collision read-modify-write. Preserve state and collision behavior; qualify both pixel modes. |
| `parallel_n64` | `mupen64plus-core/src/plugin/emulate_game_controller_via_libretro.c` | O/A; F | Squared-radius deadzone and ParaLLEl RSP/RDP frame contract. Preserve RSP/RDP and ABI-specific dynarec behavior; validate native-image lifetime. |
| `swanstation` | `src/libretro/libretro_host_interface.cpp`; `src/core/gpu_sw.cpp` | O/A; D safety; F | RGB24 wrapped VRAM scanout and native Vulkan frame contract; per-ABI recompiler/FastMem evidence. Retain exact crop/odd-byte semantics and non-recompiler fallback. |
| `mednafen_psx_hw` | `libretro.c`; `mednafen/psx/gpu.c` | O/A; D safety; F | VRAM copy/readback avoidance and native Vulkan frame contract; threaded Lightrec evidence. Preserve overlap/wrap ordering and software readback when required. |
| `melondsds` | `src/libretro/render/software.cpp` | O/A; F | Software compositor RGB inversion/clear avoidance, direct frame contract; JIT/FastMem build rules. OpenGL ES 3.2 renderer by default, software selectable and used without GLES 3.2; native Vulkan remains a separate unqualified candidate. |
| `noods` | `src/libretro/libretro.cpp`; `src/memfile.h`; `src/libretro/savestate.cpp` | O/A; D safety; F | NEON software pixel expansion, bounded direct state serialization/load and software frame contract. Keep state format and scalar fallback; qualify DS screen geometry and audio. |
| `citra2018` | `src/audio_core/libretro_sink.cpp`; `src/video_core/renderer_opengl/gl_shader_util.cpp`; `src/video_core/renderer_opengl/gl_shader_util.h` | O/A | Small audio stack buffers, bounded shader source cache; separate ARM64 Dynarmic candidate. Keep public recipe distinct from internal JIT candidate; no promotion without native proof. |
| `panda3ds` | `src/libretro_core.cpp`; `include/PICA/dynapica/shader_rec.hpp`; `src/core/PICA/dynapica/shader_rec.cpp` | O/A | Bounded ARM64 shader-emitter cache, frontend input; Dynarmic and shader JIT compiler rules. Qualify eviction and executable-memory use; avoid broader JIT changes without measurements. |
| `dolphin` | `Source/Core/DolphinLibretro/Input.cpp`; `Source/Core/VideoCommon/VideoConfig.cpp`; `Source/Core/VideoCommon/AsyncShaderCompiler.cpp` | O/A | Per-port input snapshots, async shader-worker wake/queue and Vulkan texture packing. Preserve renderer lifecycle and PowerPC JIT selection; verify GameCube/Wii input. |
| `cemu` | `src/libretro/CemuLibretro.cpp`; `src/Cafe/HW/Latte/Renderer/Vulkan/VulkanPipelineStableCache.cpp` | O/A | Bounded async Vulkan pipeline compilation and frontend scheduling; PowerPC backend compiler rules. Preserve emulation/presentation headroom and backend selection. |
| `ppsspp` | `libretro/libretro.cpp`; `Common/Thread/ThreadManager.cpp`; `Common/Thread/ThreadManager.h` | O/A | Audio handoff and cpuset-aware worker dispatch; IR/native JIT and Vulkan presentation sources. Preserve stable worker indices and image lifetime; qualify scheduling on real devices. |
| `flycast` | `shell/libretro/audiostream.cpp`; `core/rend/texconv.cpp` | O/A; F | Bounded AICA SPSC audio, texture conversions and native Vulkan frame contract. Preserve audio order/overflow semantics and exact texture decoding; qualify lease synchronization. |
| `mednafen_saturn` | `mednafen/ss/vdp2_render.c`; `jni/Android.mk` | O/A | ARM64 VDP2 mask SIMD; optimized ARM64 DSP-JIT recipe. Preserve VDP priority and DSP timing; keep non-ARM64 fallback. |
| `yabasanshiro` | `yabause/src/libretro/libretro.c` | O/A | Unsigned input-bitmask snapshot fix; ARM SH2 DevMiyax dynarec build rule. Retain upstream SH2 backend and input mapping; qualify gameplay timing. |
| `yabause` | `yabause/src/libretro/libretro.c`; `yabause/src/sh2int.c` | O/A | Input snapshot and separation of SH1 CD DMA accounting from SH2 execution; internal ARM64 block-JIT candidate. Keep internal JIT gated and preserve SH1/SH2 timing; no public promotion. |
| `ymir` | `apps/ymir-libretro/src/libretro.cpp`; `libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp`; `libs/ymir-core/include/ymir/hw/scsp/scsp.hpp` | O/A | Input masks, SIMD software VDP and batched SCSP audio path. Preserve lane arithmetic and SCSP synchronization; qualify software presentation. |
| `armsx2` | `pcsx2-libretro/Main.cpp`; `pcsx2/GS/Renderers/Vulkan/GSTextureVK.cpp` | O/A | Input snapshots and bounded Vulkan texture/block-row upload; ARM64 EE/VIF/SPU2 compiler evidence. Preserve compressed-format geometry and scalar/copy fallback behavior. |
| `vice_x64sc` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=x64sc. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_x64` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=x64. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_xscpu64` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=xscpu64. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_x128` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=x128. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_xvic` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=xvic. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_xplus4` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=xplus4. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_xpet` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=xpet. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_xcbm2` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=xcbm2. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `vice_xcbm5x0` | `libretro/libretro-mapper.c`; `libretro/libretro-core.c`; `retrodep/snapshot_stream.c` | O/A | Mapped hotkey snapshot and little-endian bulk snapshot I/O; machine identity bound by CORE_NAME=xcbm5x0. Keep this machine's timing/video/state format; verify the distinct ABI builds rather than infer coverage from another VICE variant. |
| `prosystem` | `core/libretro.c` | O/A; D safety; F | TIA/POKEY audio mix/resampling and direct framebuffer contract. Preserve interpolation endpoints and frame pitch; qualify BupChip audio. |
| `a5200` | `libretro/libretro.c` | O/A | Packed ghosting and low-pass audio arithmetic; ANTIC/GTIA/POKEY build evidence. Preserve signed arithmetic and temporal output. |
| `prboom` | `libretro/libretro.c` | O/A; F | Mouse-button snapshot and direct software framebuffer bounds. Keep software engine output and WAD/DEH staging; a native Vulkan rewrite is not required. |
| `tyrquake` | `common/libretro.c` | O/A; F | Unrolled RGB565 palette conversion and bounded direct frame loan. Keep exact palette and Quake content layout; no blanket GPU-port requirement. |
| `vitaquake2` | `libretro/libretro.c`, `ref_gl/ambient_gles.c` | O/A; F | Contiguous audio-ring copies, direct RGB565 frame contract and OpenGL ES rendering for Android (no desktop OpenGL there). Keep ring ordering, padding and duplicate-frame fallback; qualify Quake II content and audio. |
| `pokemini` | `libretro/libretro.c` | O/A; D safety; F | Counted mono upmix, fixed audio buffers, bounded screen shift and LCD frame loan. Keep rumble and 60/72 Hz fallback; qualify timing and audio. |
| `freeintv` | `src/libretro.c` | O/A; D safety; F | Unrolled PSG accumulation and bounded multiframe software compositor loan. Retain persistent STIC/OSD frame and keypad/disc semantics. |
| `virtualjaguar` | `libretro.c` | O/A | Only sample mapped analog axes; persistent partially updated frame. Keep core-owned persistent pixels; transient frame loan is not established. |
| `opera` | `lr_input.c`; `libopera/opera_vdlp.c` | O/A | Per-port digital snapshot and fixed-CLUT NEON scanline conversion. Keep persistent output and dynamic scanline width/VRAM semantics; no transient-loan claim. |
| `vecx` | `libretro.c` | O/A; D safety | Two-pad bitmask snapshots; GLES/cartridge/state/mesh improvements in the patch registry. Keep GLES source and safe frontend bridge; native Vulkan is not established. |
| `o2em` | `libretro.c` | O/A; D safety | NEON frame mix, virtual keyboard/media and audio fixes with scalar fallback. Keep existing software output; direct loan is not established and not required without measured benefit. |
| `gearcoleco` | `src/TMS9918A.cpp`; `src/F18A.cpp` | O/A; D safety | TMS9918A/F18A palette/tile/sprite fast paths; bounded loader and RGB565 frame loan. Keep core-owned persistent storage and padded-stride fallback. |

**Completion boundary:** these decisions account for all 60 IDs individually.
The ten additional engines/consoles remain the agreed scope. No additional
core cohort or universal Vulkan port is required. Native Vulkan melonDS
remains a candidate; Vectrex remains a GLES source; O2EM direct software loan
is not established; persistent Jaguar/Opera and RACE scanline behavior
must not be treated as transient GPU leases. The concrete remaining work is
combined-head patch/build/link validation, renderer and application integration,
and representative hardware acceptance checks. If an actual integration defect
is found, correct that specific defect and repeat its affected validation.

Acceptance per core/ABI/profile: compile and link the actual selected hotpaths,
differential correctness, representative gameplay, frame-time percentiles,
sustained speed, audio underruns, memory, input latency, measured copy/lease
behavior, compatibility and update/rollback. An optimized profile must not trade
correctness for speed, and Cortex-A57 tuning must be evaluated on A57 hardware.
Use the same content and settings for paired measurements. A faster native
Vulkan renderer is not automatically preferable to direct software presentation
on a lightweight 8-/16-bit core. No aggregate speedup is claimed without evidence.

### Existing-core follow-up: mGBA

- Optimized/A57: RGB565 simple and smart temporal mixing use ARM NEON where
  available, with exact packed-colour rounding, history and scalar/LUT fallback.
- All three profiles: the five completed RGB565 postprocessing modes can write
  into a validated frame-local frontend buffer using its actual stride. Emulator
  render storage and history remain core-owned; the non-postprocessed and skipped
  frame paths are unchanged. This is not a native Vulkan emulator renderer.
- Local x86_64 host evidence: the exact committed differential test passed
  scalar and portable vector-model runs (24,672 comparisons including padding
  and history). Clang AArch64 generation of NEON mixing/comparison instructions
  passed. The separate software-target test passed 200 presentations over both
  baseline and optimized source recipes; actual Mix/SmartMix functions and
  stride fixtures for the other three modes. No physical ARM/AHB or Android
  gameplay performance is asserted.
- The full pinned source was statically checked before and after the hotpath
  patch: all five output signatures and their five/six destination increments
  transformed, without changing input/history strides. CI and device tests
  remain necessary.

### Existing-core follow-up: mGBA audio

Optimized/A57 use grouped 2:1/4:1 signed stereo downsampling with constant
divisors on all ABIs and NEON on supported ARM builds. The 2x interpolation
also has a NEON path, preserving first/last samples and signed division toward
zero. Partial groups and unsupported vector targets retain scalar processing.
No changes to emulation clocks, configured rates, audio quality or save format.

The exact committed source replacements were exercised by
`scripts/test_core_mgba_audio.py`: scalar and portable lane-model comparisons
on x86_64, native NEON selected on an ARM64 runner, and real AArch64/ARMv7
cross-codegen checks. On the local x86_64 host (GCC 14.2, AMD EPYC 9V74),
five paired microbenchmark runs of the extracted downsample converter,
100,000 calls of 1,024 stereo frames per run, yielded median ratios of
5.53x (2:1) and 1.48x (4:1). These are isolated scalar-host measurements,
not Android core, ARM-device or FPS benchmarks. Native ARM execution and
actual game performance remain release gates.

### Existing-core follow-up: ProSystem (Atari 7800)

All three public profiles now present complete palette-converted RGB565 or
XRGB8888 frames directly into a compatible frame-local software target.
The indexed Maria surface remains core-owned; the original heap path remains
available. Output uses the negotiated pitch, with dimension, format, alignment,
write-access and overflow checks. This is not a native Vulkan emulator renderer.

All three profiles also use the BupChip resampler's bounded final-frame index
and exact positive-index conversion in place of separate floor/ceil calls.
The existing NEON POKEY mixing and stereo conversion remain Optimized/A57
hotpaths. The resampler retains the original interpolation and saturation
semantics, except that an out-of-range final sample is now clamped.

Local isolated x86_64 tests: 352 presentations across both output formats,
four widths, four heights and eleven loan/fallback modes, plus resampler
lengths 0 through 2048; ASan/UBSan passed. A reduced CLI harness with the
actual compatibility dispatch also passed, verifying Default does not require
the unrelated NEON anchors. The exact test blobs and production patch pairs
were checked against the shared branch. In five paired local -O3 microbenchmark
runs of 30,000 calls at each regular 524/624 stereo-frame length, the isolated
resampler was 1.41x/1.43x faster in the median than the independently
bounds-corrected floor/ceil reference. Not an Android/ARM/gameplay benchmark.
Full core builds and physical frontend buffer/latency tests remain required.

### Existing-core follow-up: FCEUmm and Nestopia (NES)

FCEUmm's existing direct software presentation now validates the complete
framebuffer contract (actual geometry, negotiated format, write access,
alignment, minimum and bounded stride). Negotiation state is reset at content
load/unload. All three profiles can also render uncropped NTSC output directly
to a frontend buffer: the actual width is 602 pixels, not the internally
aligned 604-pixel heap stride. Cropped NTSC uses the unchanged full-frame
heap route. The existing NTSC algorithm and burst phase remain unchanged.

Local isolated C99 ASan/UBSan tests passed 96 presentation cases across both
pixel depths, normal/NTSC, cropped/uncropped and twelve loan/fallback modes,
plus lifecycle and atomic patch-drift checks. The test uses an NTSC blit stub
to verify output routing and stride, not the full upstream NTSC algorithm.
All six anchors were checked against the pinned source; the existing hotpath
and frame recipes apply together.

Nestopia's Zapper crosshair is now clipped to the actual output geometry in
all three profiles, including the last pixel of a row and frame. Invalid
coordinates are rejected before NTSC scaling. The local C++11 ASan/UBSan
test passed every 256x240 input position in normal and NTSC geometry
(122,880 cases), plus invalid extremes and the isolated compatibility
patch selection. Runtime render/audio option updates now precede emulation
in every profile, so a frame is never submitted with the next frame's
NTSC width or crop. The existing output object is reused.

Optimized and A57 additionally request a frame-local XRGB8888 software
framebuffer for uncropped gameplay at 256x240 or 602x240. The active
renderer state, dimensions, format, write access, pointer alignment and
signed-long/size_t stride bounds are checked before using it. Padded
rows are supported by the upstream normal and NTSC blitters and the
Zapper crosshair; NSF and cropped frames keep the persistent heap.
The output object is restored before presentation and a failed execution
does not publish its partly written frame. Default keeps its ordinary
heap rendering route and receives the geometry and crosshair fixes.

All profiles now retain the last valid overscan value for malformed or
out-of-range input (0..24 vertical, 0..16 horizontal). They check active
render state before and after emulation, avoid submission of incomplete
frames and suppress invalid audio after a failed execution. The renderer
also checks whether its filter survived deferred regeneration. NSF
bypasses the gameplay filter requirement and retains its persistent screen.

The current isolated C++11 Clang ASan/UBSan routing harness passed
68 default and 68 optimized frame cases, plus consecutive NSF persistence
checks (generated test translation units FNV-1a 18c2da73 and bba42bdb).
Separate locally executed sanitizer harnesses passed 420,504 overscan
parser assertions, 78 render-state/execute cases and 16 filter
regeneration cases, with production snippet hashes verified. The
emulator, renderer and environment callbacks are stubs; these results
prove routing, padding, option ordering and rejection behavior rather
than full upstream NES/NTSC rendering. Full Android, GPU import and
physical device validation remain required for both cores.

Nestopia load rollback now releases partially acquired resources on rejected
ROM/BIOS loads, validates allocation and FDS BIOS status, clears stale path
state, and frees the FDS API wrapper independently of the already unloaded
machine type. Audio output is reused when runtime options change. The
isolated C++98 Clang ASan/UBSan ownership harness passed 100 repetitions
of five injected failure stages and successful/repeated unloads; it models
resource ownership rather than a full emulator or Android load.

Optimized/A57 state restoration uses a bounded read-only stream over the
declared NST payload instead of constructing a string and a second owning
stream buffer. The original state footer and format are unchanged. Invalid
null/pre-load state calls are rejected in every profile. GCC and Clang
C++98 ASan/UBSan each passed 258,000 differential stream operations,
including seeks, reads, EOF, extreme offsets and unchanged input memory.
The helper matches the committed FNV-1a 77d8e6c1; real ROM state playback
and rewind are subject to full emulator/device qualification.
All 28 compatibility and 37 full-profile anchors were applied to the
pinned source and synthetic replacement fixtures.

Optimized/A57 also serialize directly into the caller's bounded state
buffer. Nested chunk lengths are backpatched in place; the existing
input footer, padding and state format are preserved. If the caller
provides insufficient storage, excess bytes are discarded while the
upstream chunk writer completes normally; serialization then returns
false (the caller must discard that output). No out-of-bounds writes
or early chunk-unwind on capacity failure. The default profile keeps
its owning stream route. Actual GCC and Clang C++98 ASan/UBSan each
passed 263,168 writer comparisons including nested chunks, exact/short
capacities, random writes/seeks, guard bytes and extreme offsets,
plus 16,962 full serialization wrapper/footer cases with a machine
stub. Helper FNV-1a dacc3d7d, stream harness b302c6e and patched wrapper
fd8de823 match the locally executed code.
Isolated x86 microbenchmarks (64 synthetic chunks, median of seven
runs, 2,000 iterations per run) showed 1.51–1.58x at 32 KiB,
10.33–11.09x at 128 KiB and 28.24–29.10x at 512 KiB versus an
owning stream plus readback; these are stream-only timings, not
emulator or Android rewind benchmarks.

Optimized/A57 avoid unnecessary auxiliary frontend input queries by
checking the actual connected paddle/Zapper devices, then sampling only
their configured physical input sources. Shared sources are sampled
once and unused snapshot values are cleared; ordinary gamepad gameplay
omits all eleven auxiliary queries per frame. The two pad layouts and
turbo precedence are preserved using direct bit mapping instead of
the ten-entry scan on every controller strobe. All profiles reject
out-of-range gamepad callback ports. GCC and Clang C++98 ASan/UBSan
each passed 262,144 exhaustive mapping comparisons and 24,000
auxiliary configuration transitions (frontend callback stub).
Production helper FNV-1a 038a643c/e68638c8 and fixture 91e7ea77
match the local test. No physical input latency claim.

All profiles also reject truncated nested state chunk headers before
reading them, and validate child payload length using subtraction
rather than a potentially wrapping 32-bit header-plus-length sum.
GCC and Clang C++98 ASan/UBSan each passed 65,692 isolated loader
cases including the unsigned 32-bit limits (stream/chunk-vector
stubs; production helper FNV-1a 3e9c693e and fixture f6490f97).
The three affected source files participate in the pinned core
build; 31 Default and 45 full-profile anchors apply uniquely to
the pinned sources and synthetic replacement fixtures. Full
emulator, Android and device regression tests remain outstanding.

All three profiles now parse Nestopia external WAV samples using the
declared RIFF extent, validated chunk sizes and PCM format metadata.
Mono 8/16-bit samples at the upstream-supported 8–96 kHz rates use
the actual sample rate, and unrelated RIFF chunks are skipped.
Malformed/truncated data, invalid block alignment, duplicate format/data
chunks and unsupported stereo are rejected. Stereo is deliberately
not enabled because the pinned upstream stereo converter has an
incompatible length/initialization contract. GCC and Clang C++98
ASan/UBSan each passed 1,817,871 isolated WAV parser cases including
every truncation of the generated layouts (helper FNV-1a 98a57341,
test translation unit 0206e408 with helper include).
The custom palette loader also completes partial reads until all 192
required bytes are available; on missing, short or invalid reads the
entire palette is reset to the built-in palette. GCC and Clang each
passed 112,326 isolated VFS-stub read cases with guard bytes (helper
617c78ea, test translation unit 5db1698b with helper include).
All 34 Default and 48 full-profile anchors apply uniquely to the
pinned sources and synthetic replacement fixtures. Full emulator
sample playback, Android VFS and device qualification remain open.


### Distinct rendering guarantees

- **Frontend Vulkan:** the independent #583 presenter can process software/GLES
  sources through Vulkan filters and the display pipeline where supported. Ordinary
  CPU uploads or GLES bridges may require copies.
- **Direct software frame:** the core writes into a frontend-provided writable buffer
  only when its format, dimensions, stride, access and frame lifetime are compatible.
  This can avoid an intermediate CPU copy, not necessarily every GPU transfer.
- **Native Vulkan core source:** the emulator itself must produce a Vulkan image.
  Direct presentation requires compatible image/view metadata, synchronization and
  retained image ownership until the frontend releases its lease; without that
  contract a safe copy or fallback is necessary.
- **HDR:** actual source format/transfer, intermediate precision and display
  presentation must be verified separately. HDR display support or Vulkan alone
  does not establish HDR source provenance.

The host-side differential tests in `scripts/test_core_expansion_evidence.py` compile
actual hotpath replacement snippets with UBSan and compare their output or callback
semantics against reference expectations. They do not execute an Android core or
establish frame-time improvements. See the latest CI result for execution status.

The vitaQuake II presentation harness in `scripts/test_core_frame_transition_evidence.py`
executes the real patched validation and presentation functions. On host x86_64,
its scenarios passed with GCC warnings-as-errors and UBSan: first skipped frame,
direct frame, same-size duplication, resize, heap recovery, padded row copies,
malformed loans and invalidated heap. This does not execute the entire core or
verify Android AHB ownership. The separate Opera scanline regression checks
scalar equivalence and AArch64 code generation; cross-compilation is not execution
of NEON on an ARM device. Device performance and pixel parity remain release gates.

### Acceptance for each new core and supported ABI

1. Confirm upstream pin, reviewed patch anchors, compiler-evidence rules and a
   successful release-profile Android build; validate signed artifact installation,
   license/BIOS requirements and rollback.
2. Run representative legal/homebrew content, compare frame/audio correctness
   against baseline and measure sustained FPS, frame-time percentiles, CPU/GPU
   load, memory and input latency (especially Shield/Cortex-A57 and low-end TVs).
   Record device, ABI, renderer, profile, settings and commit.
3. Exercise real negotiated buffer/image paths, fallback, stride/format changes,
   context loss, pause, screenshot, save/load when supported, and filter/OSD parity.
   Record actual copies and lease lifetime; do not infer them from renderer labels.
4. Verify local and remote ROM/engine content, metadata, touch/companion controller
   mapping, firmware prompts and lifecycle. Test unsupported capabilities are not
   advertised as available.
5. Revalidate the combined final #583/#594 head. Candidate GPU builds are not
   equivalent to published release cores; do not publish or merge on source checks alone.

## Implemented in the existing game player and follow-up branches (historical stages)

| Area | Implemented | Acceptance criteria |
|---|---|---|
| Input | RetroPad 1–4, analog sticks, triggers, game menu, controller hotkeys | Controller detection and remaps per device |
| Touch | On phones the virtual RetroPad offers D-pad, ABXY, Start/Select, L/R/L2/R2 and one or two analog sticks; per-system toggle/layout and input union with physical controllers. DS/3DS/Wii pointer touches still reach the core and default to no virtual controls. A persistent touch menu target opens the existing game OSD. | Test simultaneous multi-touch (including a physical pad), phone portrait/landscape, screen-reader accessibility, touch-to-core pointer calibration and real game compatibility |
| Files | Direct seekable single-file disc access and Dreamcast GDI via SAF/USB/SMB/NFS/WebDAV/SFTP; explicit local-copy fallback | Cores that bypass libretro VFS, network reconnection and latency |
| Save states | Runtime serialize-size check, 64 MiB cap, SRAM/state on exit, screenshots, manual and auto states | Some cores cannot serialize, or produce states bigger than the limit |
| Rewind and speed | 20-second / 64 MiB rewind, 2× fast-forward and configurable hotkeys | ROM/core/CPU performance and audio |
| Cores | 50 registered core IDs at this historical stage, 26 originally pinned; external buildbot fallback, page checks | Pin reproducible new cores only after ABI/license checks |
| Core updates | Four-slot recoverable journal for install, user rollback and legacy migration; one prior compatible version retained | Confirm Android filesystem/Gradle integration, active-core reload, storage failure and power-loss behavior |
| Achievements | Extended console ID lookup for DS, PSP, GC/Wii, Saturn, Dreamcast, Commodore, etc. | Hashing, per-core achievement capability and server verification; direct-ROM achievements need incremental reader |
| Cheat database | Extended known system-folder name candidates | Catalog and core cheat format differences |
| Picture / OSD | Per-system aspect presets (core, 1:1, 8:7, 4:3, 3:2, 16:10, 16:9), integer scaling, existing GLES shaders plus CUT2, 16-tap bicubic and 5-tap adaptive sharpening; accurate paused/running indicator tied to the actual emulation state | Measure shader cost and GLES fallback on Shield/Philips/phone, test real SNES aspect/pause rendering and TV focus for the picture/controls panels |
| Vulkan HDR → SDR (experimental) | Explicit PQ/HLG→SDR shader and optional Vulkan→GLES FP16 AHardwareBuffer transport; runtime format capability check, allocation and GLES-import fallback to RGBA8. Disabled for SDR; selecting HDR restarts the core | Core must really output encoded PQ/HLG; FP16 availability, high-quality highlights and correct colors require physical-device tests |

The virtual controller settings are stored in the existing `gameSettings` preference map, which participates in backup and companion settings synchronization. Most picture shaders still run on GLES. PR #434 additionally has nine original
built-in Slang presets on an **experimental native Vulkan SDR** WSI chain via
pinned librashader; this is not FSR or evidence of native HDR. The game still pauses when its interactive OSD is deliberately opened; the label no longer claims a paused state when the core is actually running.


See [game shaders and footprint policy](LIBRETRO_GAME_SHADERS.md) for the compact GLES
catalog, HDR prefix, device-acceptance checklist and deferred optional-pack support.


## Deep audit hardening (2026-11-21, PR #433)

Expanded engine and console systems share the same local/companion touch presentation. PrBoom exposes Doom, Heretic and Hexen modern/classic layouts; TyrQuake exposes modern/classic/classic-alt; vitaQuake II uses dual sticks and inventory D-pad actions. PokeMini includes Shake/C/Power, and FreeIntv includes a disc, keypad and action controls. The core's runtime descriptors select the automatic variant. The manual overlay variant is visual only, while the core device selection controls the actual emulated device. Catalog tests reject systems with no explicit touch presentation; geometry tests cover screen sizes, orientations and scaling. Physical gameplay and sensor testing remains required.

The TV-side Companion receiver now retains observed digital stick vectors (N64 C-buttons and keypad directions) for the same 35 ms minimum press and 17 ms neutral-gap policy used for button taps. The existing transport hint alone cannot create a direction: it must match an unambiguous full-travel component of the actual analog sample. Both sticks have separate bounded queues; changes within one stick replay as vectors, not independently stretched directional chords. The receiver uses one earliest-deadline timer for button and stick transitions, and clears both on pause, claim change, teardown or queue overflow. Unmarked analog components pass through unless temporarily covered by a retained digital component. Old peers without direction hints keep the original analog behavior. These are host-tested timing and ordering contracts, not proof that every native core polls during every pulse.

The Games hardening branch introduces stable controller port assignments across hotplug,
a non-removable long-Back emergency menu path, forced rumble release, SHA-256 core
identities (including legacy state migration), strict state compatibility before
native unserialization and Android AtomicFile saves. Netplay now requires a host
approval before transferring state, uses a bounded frame window and send queue and
times out stalled connections. Archive unpacking counts actual emitted bytes, rejects
flattened name collisions and respects the 4-GiB aggregate ROM cache budget.
Core ZIP/binary limits and firmware checksum verification are mandatory. The
signed core-release workflow must observe a fully successful build matrix with
all artifacts present.

These are source-level fixes, not evidence of successful gameplay on hardware.
Netplay runs on a local network without end-to-end cryptographic peer identity;
do not expose the discovery service directly to the internet. The emergency
Back press is deliberately longer than the ordinary Back action. A core appearing
in the catalog does not imply the platform's hardware is supported. The native
Vulkan/HDR, specialized devices (Wii motion/IR, DS second screen, Wii U GamePad,
keyboard/mouse/lightgun), device EOTF and renderer parity gates below remain required.

## Outstanding features (not represented as completed)

1. **Full Libretro input abstractions:** `RETRO_DEVICE_KEYBOARD` (raw held physical keys,
   keyboard callback/text), mouse wheel/extra buttons and advanced per-core device negotiation.
   PR #441 adds up to four pointer contacts, relative mouse and lightgun polling to the pinned
   LibretroDroid frontend; their compatibility must still be tested on actual cores.
2. **System-specific controls:** PR #441 adds a separate phone touchscreen/stylus pad with
   user-selectable top/bottom/left/right/full-frame calibration (DS/3DS/Wii U default lower),
   Wii-style pointer/IR aiming via the touch surface, mouse/lightgun modes and opt-in phone
   accelerometer/gyroscope readings routed per Libretro player port. **The core must actually
   consume these Libretro input/sensor devices.** This does not emulate every proprietary
   Wiimote/Nunchuk/IR extension, camera/light-sensor, or stream Wii U GamePad/DS video to the
   handset. Real two-screen and motion compatibility requires per-core/device testing.
3. **Frame advance and Run-Ahead:** Single-frame stepping needs an explicit paused-core call;
   Run-Ahead needs measured core state serialization and extra emulation steps and must be
   off on expensive GPU cores and netplay/hardcore.
4. **Advanced graphics:** See [the native Vulkan/HDR contract](LIBRETRO_VULKAN_HDR.md) for
   the exact source-format negotiation, display swapchain and librashader release gates.
   The fork's existing multi-pass GLSL compositor can run over
   Vulkan core frames. Opt-in PQ/HLG-to-SDR conversion uses an **FP16 AHardwareBuffer** for
   Vulkan→GLES transport when the driver supports FP16 blit, allocation and GLES texture
   import. The native patch `0004-fp16-vulkan-bridge.patch` detects unsupported formats and
   falls back to RGBA8 automatically on allocation, Vulkan image or GLES import failures.
   Patch `0005-vulkan-frame-status.patch` reports the actual bridge mode to the player. SDR
   is unchanged and does not allocate FP16. Changing HDR input restarts the game so the
   buffer precision is configured before the core renders.
   
   **Still not native Vulkan HDR presentation:** the Argosy fork renders its final picture via
   GLES/Android SDR surfaces; there is no HDR-capable Vulkan swapchain, source metadata/format
   negotiation or color-space signaling. HDR cannot be detected automatically and a core may
   have clipped or quantized data before the bridge. The chosen transfer function must match
   the actual core output. Proper 10-bit/FP16 **core output** negotiation, HDR output
   metadata and color-space-aware swapchains are separate from the new experimental
   SDR-only Slang path. Vulkan hardware acceleration alone is not HDR output.
5. **Audio and timing:** Choose audio latency/resampling and video refresh matching per core,
   without interfering with Media3/VLC/MPV playback.
6. **Patch and special data types:** IPS/BPS/UPS import or overlay, libretro subsystem content,
   reliable multi-file virtual ISO/CUE/M3U sidecars, sensor/camera/microphone/MIDI permission
   management and feature selection.
7. **Large-file edge cases:** Core-specific VFS bypass, multiple open file descriptors and
   network failure; never silently copy huge ROMs to internal storage, or load multi-gigabyte
   ROM bytes to the JVM/native heap.
8. **Cross-device library:** RomM games keep firmware, in-game saves, states and the files cores write themselves
   (memory cards, NAND, PSP SAVEDATA) on the server (DOCUMENTATION 4.12). Local games still have no cross-device sync.

## Acceptance before a release

- Real Android TV hardware and phones with 4-KiB and 16-KiB page sizes.
- Gameplay from local SAF, USB and each NAS protocol including seek-heavy ISO/CHD/GDI.
- Correct state after core update, rollback, app-background, unplugged source and controller removal.
- Confirm each core's permitted features and BIOS/assets; no misleading Vulkan/rewind buttons.
- Test Vulkan FP16↔RGBA8 failover, HDR→SDR color ramps/highlights and PQ/HLG choice on
  Shield, Philips TV and phones (with unsupported drivers); watch GPU memory at 4K.
- On low-end hardware verify total app memory: proxy windows are bounded, but **emulator RAM,
  GPU textures and native allocations are not**.

Reference: https://docs.libretro.com/development/input-api/
