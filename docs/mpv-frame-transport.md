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
allocations. The RGB bridge cannot supply independent YUV planes, so YUV
shader hooks, explicit nonstandard chroma scaling, CPU filters, interlacing
and incompatible formats use copy-back. Dynamic HDR10+ and Dolby Vision
retain established routes; they are not newly supported by this bridge.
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
  dynamic HDR metadata. The general MediaCodec RGB import still cannot supply
  independent YUV planes or guarantee dynamic HDR metadata. Do not mark those
  capabilities as implemented for MediaCodec. CPU deinterlacing remains a CPU
  path. Further native implementation is required.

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
