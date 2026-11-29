# MPV frame transport

The Output panel and MPV image defaults expose Automatic, Prefer Zero-Copy
(experimental), and Standard (Copy-back). The serialized MPV image options
carry the preference; existing profiles keep Automatic. It takes effect on
a new playback open. The actual decoder path is reported independently.

Automatic retains the previous routing. Prefer Zero-Copy enables the existing
MediaCodec/Vulkan RGB bridge for compatible processing, independent of SVP.
A native Vulkan Video decoder retains its existing device-resident path.
Explicit Prefer Zero-Copy or Copy-back overrides the effective SVP transport on GPU outputs; Auto preserves its independently stored legacy value. Explicit CPU SVP backend remains authoritative. Direct
native display output retains its existing route.

The bridge imports progressive SDR8 or compatible static HDR10/HLG 10-bit
4:2:0 frames up to 3840x2160 using GPU-only YCbCr conversion into RGBA8 or
RGBA16F. Reader mode 2 extends only the general reader limit; modes 0/1
and the actual interpolation policy keep their previous limits. UHD import
limits outstanding conversion jobs to two. The GPU limits, exact format,
protected content, fence/timestamp validation and existing native fallback
remain authoritative. Old native libraries retain the HD limit.

This is GPU-resident transport, not a promise of zero GPU-side writes or
allocations. The RGB bridge cannot supply independent YUV planes. A separate experimental native plane bridge handles eligible explicit NV12/P010 buffers. CPU filters and incompatible formats still use copy-back. Native Vulkan BWDIF and explicitly supported dynamic HDR have separate experimental routes.
Standard SVP and the experimental SVP-specific choice remain available under Auto. The SVP editor explains when Output overrides it.

Device validation (not a measured result): use exact new native libraries,
compare 1080p and 2160p SDR/HDR10/HLG at 24/30/60 fps, compare Auto/Prefer/
Copy-back using Stats for Nerds and logs, check source colors, crop, seek,
pause, subtitle selection, renderer switch, filter toggles and live streams.
Exercise unsupported YUV hooks, protected/interlaced/dynamic HDR, memory
pressure and older native libraries. Verify no black/green frames, fallback
at the same position for VOD, and no new A/V drift. Measure peak memory,
GPU load, CPU load, dropped frames, and power on representative devices.

## Follow-up integration

- MPV Prefer Zero-Copy uses the original SDR source-size spatial RGB denoise
  shader, with three strengths and HQDN3D fallback. It is not a temporal
  HQDN3D reimplementation. CPU denoise is retired before attaching the GPU
  hook, preventing double processing. Auto preserves existing HQDN3D.
- VLC exposes the same stored transport preference on builds with the AHB or
  SVP capability. Copy-back disables eligible general AHB imports; an existing
  verified HDR target route retains its color-safe configuration until the next
  playback open. The existing experimental/build/driver guards remain in force.
- Media3 displays its surface pipeline status. Its public player API does not
  expose a switch between decoder CPU copy-back and hardware-buffer transport.
  No unsupported option is presented as operational.
- Native Vulkan Video already supplies actual YUV planes and preserves supported
  dynamic HDR metadata. The separate raw MediaCodec interop supplies eligible NV12/P010 planes. Its HDR10+ and Dolby Vision P8.1 variants use exact-PTS metadata extracted before MediaCodec submission. Native Vulkan BWDIF supports compatible resident decoding; interlaced MediaCodec surfaces retain the established route.

## Physical test runner

Install matching debug application and instrumentation APKs built with
`-PAUDIT_APP_SUFFIX=.renderaudit` on an explicitly selected physical device.
Run `bash scripts/test_frame_transport_device.sh SERIAL FIXTURE_DIRECTORY RESULTS_DIRECTORY`.
The fixture directory must contain sdr24.mp4, hdr10.mp4 and hlg.mp4 (each
3840x2160 progressive, moving picture with audio, at least 30 seconds).
Set TEST_NATIVE_VULKAN=1 on a suitable device to include hdr10plus.mp4 and
dovi.mp4. The latter are established Vulkan Video routes, not evidence of
MediaCodec dynamic HDR support. The strict cases fail when the requested
actual decoder, source geometry, sustained playback or frame-drop limits
are not met. The runner captures instrumentation logs and process memory;
physical HDMI HDR, optical color comparison and power need external equipment.
No device results have been collected as part of this source-only change.

## Native NV12/P010 plane import (experimental)

The new explicit MPV interop `mediacodec-planes-vulkan` uses the AHB's
native, explicitly identified 8-bit 4:2:0 or P010 format. A Vulkan
RGB_IDENTITY/full-range sampler exposes Cr/Y/Cb codewords without
range expansion. A single compute dispatch writes full-resolution Y and
half-resolution interleaved CbCr into MPV-owned R8/RG8 or R16/RG16 images.
P010 codewords are rounded to 10 bits then stored in the upper ten bits of
the 16-bit UNORM plane. This is GPU-resident extraction, not a CPU copy or
an alias of the decoder's allocation. The original source color properties
are retained. The source and both destination timelines are synchronized in
one queue submit; both views and the frame are retained through retirement.

This path requires matching source/allocator chroma siting, even crop,
explicit format, enabled extended storage-image features, distinct image
and timeline handles, valid timestamp and normal unprotected input. Unknown
vendor formats fail closed. The feature marker requires both patched MPV
and the new native submission ABI. The old RGB route remains separately
selectable by the planner. YUV-dependent shader choices at playback open
select the raw path; live incompatible filters can still fall back.

The separate HDR10+ and Dolby Vision P8.1 paths require PQ P010.
The HEVC packet bridge extracts ST2094-40 SEI or CRC-validated Dolby RPU
before MediaCodec input, removes the corresponding dynamic metadata from
the submitted bitstream, and associates parsed FFmpeg side data with the
exact output PTS. Dolby uses ordinary HEVC decoding rather than vendor
Dolby decoding. Duplicate, missing, ambiguous or stale metadata fails
closed. Seek/flush clears the bounded pending queue. Unrelated SEI messages
are retained. Dolby profiles other than single-layer P8.1 and residual
enhancement layers retain established fallback routes.

The shared HDR10+ spatial renderer accepts eligible P010 Y/UV textures and
validated one-to-three-window metadata, including supported ellipse masks,
overlap processing, tone curves and peak grids. Unsupported geometry,
mixed overlap configurations or target characteristics retain the existing
safe renderer/fallback. Spatial mapping yields RGB; subsequent processing
is not guaranteed to retain access to the original YUV planes. This is
not a claim of full standards conformance or device color accuracy.

GPU deinterlacing uses FFmpeg's native bwdif_vulkan filter for eligible
native Vulkan Video frames. Automatic, BWDIF and BWDIF 2x preserve their
field cadence. Runtime feature checks, incompatible CPU filters and
decoder changes gate the GPU route. Other algorithms and interlaced
MediaCodec AHB frames still use their established paths.

The pinned-parser host tests exercise RPU removal, reordered exact PTS,
duplicate/missing metadata, flush, CRC and enhancement-layer rejection,
and HDR10+ two-window SEI preservation. Kotlin policy tests exercise
native capability gating and BWDIF cadence. These are added tests, not
recorded successful runs. Validate physical P8.1 versus software reference,
HDR10+ moving multi-window patterns and BWDIF field order/cadence on actual
hardware before treating these routes as verified.

Set TEST_MEDIACODEC_PLANES=1 for strict native frame-format assertions in
the device matrix (NV12 for SDR, P010 for HDR). At native 4K scale an upscaler
may not actually execute; separate lower-resolution sources on a 4K output
are required to verify its visual effect. No linked Android build, hardware
AHB sampling, or reference-color result is claimed by this commit.
