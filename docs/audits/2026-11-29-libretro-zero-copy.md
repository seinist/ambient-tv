# Libretro frame transport audit — 2026-11-29

## Implemented scope

- Vulkan: skip the separate normalization image for matching supported bridge formats and extents. A padded bridge is allowed only for the GLES consumer with the native output surface inactive. Compatibility mode retains the existing exact RGBA8 fast path. The optimized bridge still performs one GPU image copy; it is not direct presentation of the core image.
- Software: opt-in GET_CURRENT_SOFTWARE_FRAMEBUFFER supplies CPU-mappable Android hardware buffers for RGB565 and XRGB8888, with bounded allocation, matching pointer/pitch/geometry, two independently owned slots and EGLImage sampling. Unsupported allocation, format, driver or core uses the ordinary upload. Requests are scoped to the current retro_run and current thread.
- Synchronization: no removal of required Vulkan ownership/fence contracts. Reused software slots wait for prior GPU consumption; an abandoned mapping is not published. Shared textures can feed the existing GLES shader pipeline and screenshot path.
- UI: persisted automatic/prefer direct/compatible choices. Experimental software sharing is explicit opt-in. The diagnostic reports the last accepted transport, not the preference. Bridge copy count excludes shader passes and compositor operations.
- Performance overlay: session-scoped telemetry shared with PR #565; overlay consumes the sampled status without an additional per-frame native poll. Both changes are necessary for the new overlay rows.

## Outstanding release gates

1. Direct native Vulkan processing of the original core VkImage is not implemented. Libretro v5 provides image/view metadata and a sync-index ownership protocol, not an unrestricted image lifetime. A sampling path needs validated usage, layout, subresource/extent, queue ownership, semaphore handoff, descriptor lifetime and correct return to the core.
2. Lazy GLES bridge allocation/copy is not implemented. Native presentation, paused frames, duplicate frames, captures and failure fallback currently depend on an owned source; the core image cannot be kept after releasing ownership. A capture/fallback materialization contract must precede removal.
3. Full direct Vulkan Slang/filter/upscaler coverage, HDR/format conversion and asynchronous software producer/consumer fences remain open. The existing normalized path is retained.
4. Device validation: EGL/AHB allocation and import, CPU cache visibility, stride and byte order, resize/format changes, duplicate frames, abandoned requests, screenshots, rewind/fast-forward, context loss and restart; test Shield, Android phones and TV drivers. Check both compatible and direct modes, and actual copy counts. Measure frame times and memory before claiming a performance improvement.

## Validation and limitations

Targeted patch-context reconstruction was performed for the software renderer, environment dispatch and color copy code; mismatched contexts were corrected. Isolated host policy checks under GCC and Clang sanitizers and Kotlin transport policy checks passed. These checks are not a complete native build or Android runtime test. Native regression fixtures were added for CI. Full local checkout/build was blocked by network/DNS access and the lack of Android NDK/GLES/Vulkan headers. CI on the final revision and device tests are required before marking the implementation complete.

The PR remains a draft; this audit is a code-level interim audit, not a final release approval.


## Follow-up audit

- Raw native WSI uses the original core subresource directly for exact, matching encoded-format copies. Unsupported format, scaling, geometry and layout retain the normalized path. The current bridge copy remains for paused-frame capture and fallback, so this is not end-to-end zero copy.
- Raw WSI and GLES both use the visible rectangle; padded transport is now permitted for raw WSI, while Slang still requires a tight source. Full-viewport raw presentation skips the redundant clear; letterboxed presentation orders the clear and subsequent transfer with a transfer-write barrier.
- Shared software AHB slots now fence their last GLES reads when retired. The next CPU map waits only for that slot (bounded 2 ms), falling back to regular upload on timeout. A conservative glFinish remains when fence creation is unavailable. Invalid mapped callbacks cancel publication.
- Native direct source telemetry is shown separately from bridge copy counts in the gaming panel and the paired performance OSD PR #565.
- Corrected the software patch include context after the prior geometry/cache patch. Checked all 38 hunk counts of patches 0290–0292 and reconstructed the Vulkan color-copy header/implementation by applying 34 relevant hunks against their pinned patch stack without a context mismatch. Extended Vulkan color and synchronization fixtures for exact native copies and full-viewport clear elision. The complete patch stack, native CI and Android runtime were **not** executed in this follow-up.
- Remaining: full direct core-image shader sampling needs a verified backing format, allocation extent and view/resource lifetime contract. A native-only path that does not maintain the latest bridge requires a safe owned snapshot or retained source lease for pause, duplicates, capture and immediate fallback. Do not remove the bridge until this contract is implemented and validated. Device-specific HDR/Slang and Android fence behavior remain unverified.

The draft remains open. Do not treat the direct native output bit as a claim of zero copies across the entire render pipeline.


## Direct native Slang input — follow-up

- Added optional private frame descriptor (version 1, command 0x24154). The caller attests the backing format, allocation extent, single mip/layer, sample count and sampled/transfer-source usage of the exact image and view passed via set_image. The frontend consumes the proof once, checks it against the current image/view/geometry, and resets it at the next run or set_image. Unknown, contradictory, sRGB, swizzled, layered, MSAA, HDR and foreign-queue sources continue using the existing owned normalized texture.
- The pinned PPSSPP presentation allocation now emits this descriptor after set_image. The build recipe checks all relevant allocation statements and the callback anchor against the pin and includes the changed source in linked-core evidence. Existing/unmodified cores and other frontends remain compatible.
- Optional librashader frame ABI extension borrows the core-owned VkImageView. It never registers the borrowed view for destruction. The legacy ABI continues to create/retire its own input views. The direct path retains the existing single-history-chain fence and core sync-index protocol; shader history copies, where required, still use the verified base-zero image. The backend transitions the borrowed source to shader-read and restores its expected layout before releasing ownership. The native-source bit describes a successful actual source path, not a requested mode.
- Exact borrowed Slang inputs permit the existing single-copy padded bridge optimization when the optional runtime is available. The retained bridge remains the authoritative source for pause, duplicate frames, captures and immediate GLES fallback. This does not claim end-to-end zero copy.
- Added real-runtime tests for borrowed views destroyed by their caller after GPU completion, followed by another shader frame, and native backend fault-fixture tests for matching/contradictory/consumed proof and unavailable runtime. Added PPSSPP recipe and linked-source tests.
- Static checks in this follow-up: reconstructed the relevant pinned librashader files through the preceding patch stack (17 hunks, no context mismatches), checked the 16 frontend and 4 Rust patch hunk counts, and verified all eight PPSSPP allocation markers and its set_image anchor against the pinned source. A full checkout failed DNS resolution in the local environment, and Android NDK/Vulkan and Rust tooling were unavailable. New CI, core build and device validation have not completed.

### Remaining gates

The original core texture is now usable directly by native Slang for the explicitly described compatible SDR path. More cores require source-contract integration or an equivalent trustworthy allocation/extent mechanism. HDR/FP16/packed and arbitrary mip/layer/color mappings still require the normalized color path. A lazy bridge with zero continuous transport copies remains unimplemented: releasing the original core image while keeping a correct latest raw frame for pause, screenshots, duplicate frames and immediate fallback requires an additional source-retention/release protocol or another owned snapshot. Removing the bridge without that contract would regress those features. Complete CI, Android and PPSSPP device testing and final deep audit remain release gates. Keep the PR in draft.


## Retained source and native PQ follow-up

- Beetle PSX scanout publishes an optional separate immutable lifetime lease. The pinned cache will not recycle a referenced image. The frontend keeps at most one lease and can omit the bridge write for a confirmed fullscreen borrowed Slang frame when the bridge format is identical, the secondary output/rewind are inactive and the single-slot path is selected. Other paths stay eager. The AHB is allocated in advance; this optimization elides its per-frame write, not its allocation. Actual GLES draw/capture or failed WSI presentation materializes the source synchronously. Reset/restore and teardown retire the lease before core mutation/destruction. A new accepted frame replaces the previous lease; telemetry records zero bridge copies until materialized.
- Direct PQ sharp-bilinear uses ST2084 decode/interpolation/encode and requires a negotiated PQ source and matching HDR10 swapchain; other shaders and transfers remain GLES. FP16 PQ is distinct from linear scRGB. New code and core build need CI and Android device validation.

- Follow-up: retained bridge ownership carries its exact slot and image identity. Raw WSI can use a verified source directly for scaling without the bridge; both slot routes remain synchronous while a lease is outstanding. Materialization reinitializes the appropriate normalizer and checks its allocation identity. Added explicit mock bridge-write counting and offscreen FP16 PQ shader inputs. These are new CI fixtures, not completed GPU/device tests.

- Genuine duplicate callbacks preserve the confirmed native image while its immutable lease is held. A surface/preset generation change still invalidates it. The native fixture now covers raw/Slang, single/dual slots, source replacement, duplicate, capture and state mutation.

- ParaLLEl N64 now advertises a lifetime lease on its ref-counted scanout. The pinned VI pool excludes externally referenced images (see upstream tools/test_vi_image_pool.c). Lease callbacks use the same reference operations as its existing frontend handoff. Lazy materialization now also supports the normalizer's non-identical bridge formats, including packed PQ into FP16; actual copy telemetry reflects the materialization path. This does not yet defer the bridge allocation itself. Native/core builds remain required.

- Native transfer-aware variants: Sharp Bilinear and Color Boost in PQ, HLG and extended linear scRGB. HLG uses its own inverse/OETF, preserving scene-linear interpolation without adding the display OOTF; the librashader ABI has no HLG uniform and the known HLG variants do not consume HDRMode. scRGB preserves signed FP16 values and highlights above 1.0; offscreen only pending Android source/surface and GLES fallback contracts. HLG WSI remains gated on a separately verified HLG source (currently no known core). All new presets have asset verification and real GPU fixtures; remaining SDR-specific effects are intentionally not silently promoted.

- Optional second AHB allocation can be deferred while the native fullscreen surface is eligible; core sync mask remains stable and primary bridge remains the conservative transport. A one-shot spare allocation is attempted on the first frame that needs the GLES path, secondary output or rewind. The primary bridge is still eagerly allocated. Added ingress regression fixture.

- SwanStation pinned presentation recipe adds two stable, lazily allocated scanout slots, with the original single-slot behavior when the frontend does not take a lease. A pinned slot is never selected for rendering or resize; frontend retirement before core context destruction remains required. Source provenance includes the new header dependency. Core build and device validation pending.

- Flycast uses one optional alternate presentation attachment, swapped with a pinned sync-index attachment only when required. Token addresses are stable heap objects; framebuffer and image are swapped together and extra resources retire before the allocator. The established frontend teardown contract remains mandatory. No extra frame copy is introduced. Core compile/device validation pending.

- PPSSPP: negotiated extra backbuffers are part of the presentation image list that VulkanRenderManager uses to construct every dependent framebuffer. Each sync index has a separate alternate; only unpinned images are acquired. Intrusive atomic ownership keeps the exported view/image/memory alive across normal generation recreation after engine views are retired. Extra allocations are capped at 64 MiB, and a failed optional allocation retries the original image count. Stock frontends do not allocate extras. Still requires pinned core build and threaded resize/device tests.

- Built-in CRT Light/Geometry/Aperture/Glow and NTSC variants for PQ, HLG and linear scRGB. Sampling explicitly interpolates decoded light, masks/scanlines apply in light, glow uses a linear FP16 intermediate. scRGB variants remain offscreen until Android source/display/fallback contracts exist. Upstream edge classifiers, palette quantization and third-party packs are not falsely advertised as HDR-safe. The source asset budget is 256 KiB (still bounded); per-preset budget unchanged.

- Native scRGB WSI backend groundwork: accepts explicit transfer code 3 only with matching independent source evidence, a non-clamping FP16 bridge and R16G16B16A16_SFLOAT/EXTENDED_SRGB_LINEAR surface. Source is restricted to exact FP16; shader presets and successful presentation status distinguish linear scRGB from PQ/HLG. Tests cover mismatched source, format, color space and RGBA8 bridge rejection. Public scRGB source negotiation and the unclamped fallback/capture contract are deliberately not enabled yet; no real Android presentation is asserted.
