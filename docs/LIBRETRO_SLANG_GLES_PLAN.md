# Plan for a RetroArch Slang pilot on GLES

## Goal

Run one compatible Slang preset from Ambient TV's signed game shader pack on GLES 3 in SDR. This would let players keep that effect when the game presents through GLES, including after a fallback from native Vulkan presentation. The pilot should demonstrate a visible effect that the current GLES fallback cannot reproduce, with acceptable frame pacing on Android TV.

The prerequisite is the separate LibretroDroid update to `ed9bbb614328c6b60c8ea6163b7f7c89ea808140` with Ambient TV's renderer patches and the RetroArch pipeline integration. In the local comparison from release 1.0.619 to 1.0.620, the ARM64 `liblibretrodroid.so` grew by 4,354,368 bytes and the ARMv7 copy by 3,220,788 bytes. The added compiler should earn that size through usable presets.

## Implementation

- [ ] Pick one existing signed SDR graph with a visible multipass effect worth retaining on GLES. Confirm its passes, formats, texture inputs and sampling semantics fit the LibretroDroid pipeline. Record the chosen graph and why its current fallback differs.
- [ ] Reuse the [signed shader-pack format](OPTIONAL_RETROARCH_UPSCALERS.md) and its existing hash and resource validation. Resolve the graph for the selected pack revision, prepare the vertex and fragment sources, decode required lookup textures, and map scales, formats, sampling, aliases and parameters to LibretroDroid's shader configuration.
- [ ] Compile passes off the main and render threads. Cache validated artifacts by source and graph revision, compiler version and GLSL ES target. Deduplicate concurrent compilation and discard a completed result if the game, selection, pack revision or rendering mode changed before activation.
- [ ] Route native Vulkan through the existing librashader path. On a compatible GLES 3 SDR session, activate the compiled chain after it is ready. Keep the existing GLSL filter active during preparation and after validation, compilation or activation failure. Surface the effective filter in the existing game settings status. Keep the existing HDR path for HDR sessions.

## Acceptance

- [ ] Verify cold compile, warm cache reuse, cache invalidation after a pack update, and fallback on malformed data or compiler failure. Verify that a stale compile cannot overwrite a newer selection.
- [ ] On Android TV, compare the same SDR scene through native Vulkan and GLES. Check pass order, scaling, sampling, texture bindings and colour. Exercise a software core and a hardware core, a switch to GLES, fast filter changes, and pause/resume.
- [ ] Record first usable frame time with a cold and warm cache, steady-state frame times and memory use, and ARM64/ARMv7 APK size. Compare against the current GLES fallback and record the hardware and driver tested.
- [ ] Decide from the device results whether to enable the path for the first preset and add more compatible presets, or keep the compiler behind a build option.

General-purpose `.slangp` imports, HDR support for the GLES Slang path, and video-player shaders are outside the pilot.
