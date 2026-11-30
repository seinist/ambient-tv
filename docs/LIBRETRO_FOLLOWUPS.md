# Libretro capability audit – follow-ups after PR #406

RomM is its own system (DOCUMENTATION 4.12). This document tracks **implemented code**, **real-device acceptance still needed**
and **unimplemented features**. A core appearing in the catalog does **not** establish that it runs.

## Core expansion and rendering evidence (#594)

This section supersedes earlier catalog counts and renderer bring-up statements below
where the stacked #583/#594 development branches implement newer behavior. The older
sections describe historical stages, not the current release status. The authoritative
build inventory and ABI restrictions are in [cores.json](../cores/cores.json).
At reviewed snapshot `bdc71d97`, 57 core IDs are pinned and all 57 have a compiler
evidence rule. This is a static inventory comparison, not a passed build matrix.
Subsequent catalog additions must carry equivalent evidence.

| Core | Source-level optimization at reviewed snapshot | Software-frame path | Native core Vulkan image / lease |
|---|---|---|---|
| PrBoom (Doom) | Mouse button callback snapshot | Existing direct framebuffer hardened for exact dimensions, read/write access, pixel alignment, pitch and bounds | Not established |
| TyrQuake (Quake) | Unrolled palette conversion | Existing direct RGB565 framebuffer path hardened with write-access, alignment, stride and size checks; fallback retained | Not established |
| vitaQuake II | Contiguous audio ring-buffer copies | Direct RGB565 path with transient loan recovery, same-geometry frame duplication, padded-row fallback and invalidated heap guard; host presentation regression passed | Not established |
| PokeMini (Pokémon Mini) | Counted mono-to-stereo upmix | Frame-local shared framebuffer for normal LCD output; legacy buffer for screen rumble or failed negotiation | Not established |
| FreeIntv (Intellivision) | Unrolled audio accumulation | Frame-local XRGB8888 multi-screen compositor with padded stride and heap fallback; persistent STIC/OSD frame retained | Not established |
| Virtual Jaguar | Reduced analog input callbacks | Persistent software output preserves pixels in partially updated modes; no temporary direct lease claimed | Not established |
| Opera (3DO) | Digital input snapshot; ARM NEON fixed-CLUT scanlines for 0RGB1555/RGB565/XRGB8888 with scalar fallback | Persistent software output; dynamic scanline width and VRAM layout preclude a simple temporary direct lease | Not established |

These are source findings only; **no Android gameplay, measured speedup, physical HDR
signal or full zero-copy qualification is asserted**. The first five compiler checks
identify frontend translation units, and Jaguar/Opera their input translation units.
Compiling a translation unit is not proof of SIMD codegen, correct pixels, performance
or use of a direct path at runtime. Patch anchors and optimized-profile selection
are separate source/build contracts.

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

| Area | Implemented | What still needs validation |
|---|---|---|
| Input | RetroPad 1–4, analog sticks, triggers, game menu, controller hotkeys | Controller detection and remaps per device |
| Touch | On phones the virtual RetroPad offers D-pad, ABXY, Start/Select, L/R/L2/R2 and one or two analog sticks; per-system toggle/layout and input union with physical controllers. DS/3DS/Wii pointer touches still reach the core and default to no virtual controls. A persistent touch menu target opens the existing game OSD. | Test simultaneous multi-touch (including a physical pad), phone portrait/landscape, screen-reader accessibility, touch-to-core pointer calibration and real game compatibility |
| Files | Direct seekable single-file disc access and Dreamcast GDI via SAF/USB/SMB/NFS/WebDAV/SFTP; explicit local-copy fallback | Cores that bypass libretro VFS, network reconnection and latency |
| Save states | Runtime serialize-size check, 64 MiB cap, SRAM/state on exit, screenshots, manual and auto states | Some cores cannot serialize, or produce states bigger than the limit |
| Rewind and speed | 20-second / 64 MiB rewind, 2× fast-forward and configurable hotkeys | ROM/core/CPU performance and audio |
| Cores | 50 registered core IDs at this historical stage, 26 originally pinned; external buildbot fallback, page checks | Pin reproducible new cores only after ABI/license checks |
| Core updates | One preceding binary/metadata version kept; user rollback and failed-load recovery | Confirm updating/recovery on Android 14+, active-core reload edge cases |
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
