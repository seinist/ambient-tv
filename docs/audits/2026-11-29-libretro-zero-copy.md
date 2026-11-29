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
