# MPV frame transport

The Output panel and MPV image defaults expose the setting as “Frame handoff” with
Automatic, Prefer direct (experimental; zero-copy) and Copy (standard; copy-back).
Below, “Prefer Zero-Copy” and “Copy-back” name these two choices. The serialized MPV image options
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

Device acceptance procedure (not a measurement): use exact new native libraries,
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
  dynamic HDR metadata. The separate raw MediaCodec interop supplies eligible NV12/P010 planes. Its HDR10+ and Dolby Vision profile variants use exact-PTS metadata extracted before MediaCodec submission. Native Vulkan BWDIF supports compatible native Vulkan Video decoding. Imported MediaCodec surfaces are not yet eligible.

## Queue lock scope (Vulkan AHB import)

MPV's Vulkan zero-copy import shares libplacebo's queue. The importer used to run
under FFmpeg's `lock_queue` for the whole import (AHB import and cache, command
recording, submit, SYNC_FD export), so libplacebo's own submit and present waited
for it. A Mali-G57 log showed about 12 ms per frame under the lock and 10–14 ms
waiting for it. Newer AmbientSVP libraries export
`ambient_svp_ahb_importer_set_queue_lock`; the MPV adapter registers the same FFmpeg
lock there and the importer then holds it only around `vkQueueSubmit`. Lock order
(frame lock, then queue lock) is unchanged. Without the symbol the adapter keeps the
previous whole-import lock. The `Ambient AHB timing` log line reports
`scope=submit` or `scope=import`. No device measurement is recorded for this change.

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
are retained. The raw MediaCodec route accepts validated P5, P8.1, P8.2, P8.4 and residual-free P7 MEL. Validated residual-bearing P7 FEL may use the independent AHB BL/EL import described below. Unsupported sources use native FFmpeg decoding rather than ordinary MediaCodec copy-back.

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
decoder changes gate the GPU route. Raw MediaCodec AHB NV12/P010 frames do not currently prove complete woven frames with matching chroma siting and field order; they retain the established CPU path. Repeated/single fields, dynamic HDR and other algorithms retain established paths.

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

## Extended profile and field support

- The raw HEVC RPU contract now accepts P5 full-range codewords, compatible P8.1/P8.2/P8.4 base signals, and P7 MEL only after the actual RPU proves residual reconstruction is unnecessary. The decoder sees ordinary HEVC without RPU or wrapped MEL NALs. Exact PTS matching, format/range checks and fallback remain mandatory. P5/P8.2/P8.4 and MEL are experimental pending device comparison against the native FFmpeg/libplacebo reference.
- When the raw dynamic HDR import fails, the MPV plan reopens on native Vulkan Video (or FFmpeg software if unavailable). It excludes ordinary MediaCodec-copy from that fallback list so RPU and enhancement-layer information are not silently discarded. P7 FEL uses the pinned MPV demux/EL decoder and libplacebo enhancement-layer path; separate MediaCodec AHB surfaces and raw AV1 P10 RPU extraction are implemented experimentally as described below. Missing or invalid BL/EL timestamps cannot form a pair. This is not a guarantee of FEL reconstruction on every device or source.
- Native Vulkan Video BWDIF remains available. `TEST_NATIVE_VULKAN_DEINTERLACE=1` requires an interlaced1080i50.mp4 fixture (1920x1080, 25 pictures/s, 50 fields/s), checks the actual decoder and native BWDIF filter and measured 25/50 fps cadence. MediaCodec does not expose a verified woven-field contract, so its GPU deinterlacing remains disabled. No physical test results are recorded yet.
- The spatial HDR10+ renderer now accepts three independent 10-bit Y/U/V 4:2:0 textures in addition to two-plane P010 and packed inputs. CPU-reference GPU tests compare split planes, limited/full range, shifts and flipping. Equal inner/outer ellipse radii are treated as hard selectors. The normative ST 2094-40:2020 section 6.7.1 requires the same overlap option for overlapping elliptical selectors; mixed modes on disjoint selected pixels remain supported, and conflicting overlapping modes remain rejected. See https://pub.smpte.org/pub/st2094-40/st2094-40-2020.pdf (p. 8). Do not invent a standards-defined transform for malformed inputs.

## Dual MediaCodec FEL and AV1 P10 experimental extension

The explicit Dolby Vulkan interop allocates an independent MediaCodec device, AImageReader, surface, frame pool and importer for each decoder. The dependent EL role is explicitly passed from MPV's enhancement pair filter; no decoder ordering or global FIFO heuristic is used. Wrapped EL NALs are stripped from the BL after validated RPU extraction and the existing pinned demux splitter supplies the EL decoder. Residual-bearing P7 with linear deadzone NLQ and compatible 10-bit EL now enters the experimental path; a residual-requiring BL must have a PTS-matched resident EL with compatible dimensions before presentation. The renderer logs actual EL texture acquisition; inability to acquire a compatible EL is not counted as FEL success. Explicitly grouped separate P7 HEVC BL/EL tracks with compatible configuration records can supply their RPU on either track. The pairing filter requires one RPU and an exact PTS match, transfers the original and mapped RPU from EL to BL, and restores the EL residual codeword representation. Unsupported mappings, missing P010 layout/chroma information, vendor instance limits and unsupported hardware fall back to the existing native route. Neither simultaneous MediaCodec resource availability nor color accuracy is assumed.

P10 (AV1) accepts supported single-layer Dolby configuration records with compatibility IDs 0/1/2/4. The pinned FFmpeg CBS parser validates OBUs and the Dolby T.35/EMDF parser checks CRC. The original metadata OBU is removed before ordinary AV1 MediaCodec submission; unrelated units are copied byte-for-byte, and metadata is associated by exact PTS. Reference-only pictures may carry RPUs: these advance the per-layer parser state without creating output metadata entries. Explicit show-existing operations require their own matching prefix RPU. Up to eight explicitly delimited temporal units can be submitted separately when their constant display interval is declared by the bitstream and exactly matches packet timing. Spatial candidates use separate RPU parser state and must have distinct, exact coded/render dimensions; the single actual MediaCodec output selects metadata by PTS and geometry. Ambiguous dimensions, duplicate outputs, missing timing, mismatched layer IDs and unexamined configuration updates are rejected. Hidden-only packets may have their Dolby OBUs stripped; an unexpected hardware output still fails the exact-PTS contract. Unsupported AV1 packet patterns use the native decoder fallback. A host test embeds an actual libaom-generated 32x32 ten-bit AV1 keyframe and generates Dolby T.35 RPU metadata with pinned FFmpeg. The base fixture itself was decoded with a local FFmpeg; the pinned bridge test and linked Android build still require CI results.

### Native build and physical validation

The PR-linked distribution workflow builds Android FFmpeg, MPV Vulkan, JNI and the matching AHB/SVP engine for ARM64, ARMv7, x86 and x86_64. It checks ELF ABI and required exported symbols and publishes the matching libraries with SHA-256 manifests. Successful workflow results are required before treating those distributions as verified. Run `TEST_MEDIACODEC_DOVI=1 bash scripts/test_frame_transport_device.sh SERIAL FIXTURE_DIRECTORY RESULTS_DIRECTORY` on an isolated renderaudit installation with independently verified 4K `dovi-p7-fel.mp4` and `dovi-p10-av1.mp4` fixtures, plus the base SDR/HDR fixture set. It verifies active decoder/format, frame progression, dropped-frame delta, memory evidence and the native EL-acquisition/P10-RPU markers. It restores the prior MPV log level. Physical color validation additionally needs independently captured calibrated display output or raw pre-render GPU reference samples; ordinary Android screenshots are not sufficient to certify Dolby Vision color or HDR output. No physical device results or successful linked build are claimed here.

### Final integration audit follow-up

Secondary renderer fallback preserves the native FFmpeg metadata path after a
raw Dolby/HDR10+ import fails. Native HDR presentation does not silently
fall back to an SDR OpenGL surface under the metadata-preservation contract.
Mid-stream codec configuration side data and partial input submission are
rejected for the strict raw decoder paths. The original source is reopened
through the compatible decoder rather than reusing an incomplete picture.
A static check of all 53 literal MPV staging edits against the pinned source
found unique anchors. This does not substitute for the native linker,
physical device or standards-reference color tests.

### Audit hardening

MediaCodec AHB BWDIF is gated off until per-picture field order, repeat flags and woven layout can be proven; native Vulkan BWDIF remains available. The runtime checks for missing video and clock stalls after startup, retires filters before fallback, rejects failed native property changes, and retains dynamic HDR metadata on explicit Copy-back. Native feature markers distinguish HEVC Dolby, AV1 Dolby and EL capability (not device-level guarantees). The renderer logs actual submitted AHB formats and spatial HDR10+ fallback decisions. The playback panel describes observed GPU-resident frames, not a guarantee of end-to-end zero CPU transfers. Device tests can demand observed transport and a named GPU render pass; calibrated color and actual FEL correctness remain physical acceptance criteria. Build staging preserves old generated edits in a diff when migrating. Normal build.sh packaging checks APK-native ELF architecture and build identity against its source libraries.

Explicit GPU transport also preserves dynamic metadata when the experimental importer is unavailable at startup or HDR is discovered only after opening the stream. Native Vulkan decoding is used where available; otherwise FFmpeg software decoding remains the safe fallback.


### Additional field, window and layer audit

The AHB importer now also rejects known interlaced codec field order, repeated fields and top-field flags that do not prove woven output. MediaCodec does not expose a portable per-picture woven-layout guarantee. Direct AHB BWDIF is therefore still gated off; native Vulkan Video BWDIF is unchanged. A validated device-specific layout contract is required before enabling the AHB filter path.

Mixed HDR10+ overlap options are validated using the authored ellipse geometry in double precision (including exact cardinal rotations). Regression cases cover disjoint near-tangent and intersecting tangent selectors. This does not relax rejection of overlapping selectors with different modes or establish calibrated color correctness.

The raw HDR/EL AHB importer checks a lossless MediaCodec microsecond timestamp and exact AImage nanosecond timestamp. Independent FEL roles, Vulkan format, valid dimensions, non-interlaced sources and absence of nested EL are checked before pairing. Separate tracks require exactly one RPU across the pair; interleaved streams retain the BL-only RPU contract. SVP source scheduling retains the exact imported pair timestamp contract; native software pairing keeps its existing tolerance. Unsupported residual mappings and device-specific resource failures remain fallback cases. The pinned FFmpeg/libplacebo reconstruction supports linear deadzone NLQ; extended inverse mapping and unimplemented NLQ methods are not enabled.

The new AV1 regression fixtures include a real 10-bit libaom packet containing four hidden reference pictures and one displayed picture, followed by a show-existing header. The original source was decoded locally using FFmpeg; the test inserts generated Dolby RPU metadata and checks exact per-display side data, byte preservation and reorder handling in the pinned parser. Temporal-layer and ambiguous multi-display fixtures are also included. Acceptance evidence consists of the pinned parser test, linked Android builds and physical hardware results; this entry records source changes rather than those results.

### Additional acceptance criteria

`TEST_MEDIACODEC_DOVI_SPLIT=1` enables the physical separate-track case with `dovi-p7-fel-split.mp4`, requiring independently verified P7 stream grouping and EL-only RPU, plus both native RPU-transfer and resident EL-acquisition evidence. Host regression coverage includes hidden-picture RPUs, timed aggregates, spatial output selection, duplicate/ambiguous geometry and optional per-track RPU association. Acceptance criteria for these additions include successful CI and hardware results; source coverage alone does not establish either. Direct MediaCodec AHB BWDIF remains disabled because neither coded field flags nor a surface timestamp certify the actual woven field layout.


### Woven-field verification and FEL residual bounds

Production MediaCodec AHB BWDIF stays disabled. The isolated `.renderaudit` app now has an executable diagnostic route for SDR 8-bit NV12 frames: a software decode generates an exact SHA-256 reference of the visible Y/UV codewords for every interlaced picture, with lossless microsecond PTS and field order. The AHB import compares the actual Vulkan frame against this reference, rejects mismatches, and marks only verified frames as interlaced with the verified parity. The original Vulkan frame (not the CPU reference) enters `bwdif_vulkan`. Diagnostic readback is a deliberate CPU transfer and must not be reported as zero-copy. The route is not an allowlist or proof for unrelated streams, hardware, formats or firmware.

Run `TEST_MEDIACODEC_AHB_FIELDS=1 bash scripts/test_frame_transport_device.sh SERIAL FIXTURE_DIRECTORY RESULTS_DIRECTORY` with the tagged zero-start SDR `interlaced1080i50.mp4` fixture (25 coded pictures/50 fields per second, 8-bit 4:2:0, no repeated fields, exact PTS, compatible AHB chroma siting). Both 25 and 50 fps BWDIF paths must show the actual MediaCodec decoder, NV12 AHB import and field-reference evidence. Physical qualification is outstanding; no production device has been approved.

MPV's pinned libplacebo staging propagates each RPU component's `vdr_in_max` into the GPU composition and clips the signed residual before addition. The composed normalized signal is bounded before color conversion. This extends the existing LINEAR_DZ implementation according to ETSI GS CCM 001 V1.1.1, sections 5.4.3.2 and 5.4.3.3 (https://www.etsi.org/deliver/etsi_gs/CCM/001_099/001/01.01.01_60/gs_ccm001v010101p.pdf); it is not a claim of bit-exact fixed-point reconstruction. Polynomial and MMR BL mappings remain the existing libplacebo paths. The pinned FFmpeg parser explicitly lacks syntax for NLQ_MU_LAW and linear-interpolation inverse mapping; no undocumented mapping is substituted. Unsupported residual/mapping syntax remains a native-decoder fallback or playback rejection. Physical color and linked native builds are still required.


### Qualified no-readback AHB BWDIF and endpoint inverse mapping

The ordinary MPV Vulkan path now contains a separate production contract for frame-coded, interlaced MPEG-2 SDR 8-bit 4:2:0. The installed native libraries advertise the capability only for an explicitly reviewed firmware fingerprint. FFmpeg verifies the **actual** selected MediaCodec component and output geometry; the packet parser requires exactly one picture coding extension and a complete frame picture without repeated fields, and matches the coded field order to the decoded output's exact PTS. The AHB import requires NV12-compatible raw planes, unchanged geometry, field-aligned crop and exact surface timestamps. BWDIF uses the GPU-resident Vulkan planes directly; no diagnostic pixel readback is performed. This does not eliminate the GPU plane-conversion dispatch. Unsupported or ambiguous input fails back to the established decoder/filter route.

The qualification table in `native/ambientmpv/ambient_mc_woven_contract.h` is intentionally empty. Before adding an entry, record the exact firmware/codec name and geometry, run the independent reference test with authored MPEG-2 TFF and BFF fixtures (both 25 and 50 output fps), verify actual NV12 GPU pixels and cadence and repeat across seeks, flush, and decoder recreation. A firmware or decoder change must not reuse the previous qualification. No physical device is qualified by this change; the isolated reference path remains available to collect evidence. Other codecs and separately coded fields are outside this first contract.

The pinned FFmpeg RPU parser now accepts fully contiguous normalized endpoint-coded linear inverse mapping curves, with unsigned differential fixed-point or finite floating-point values, according to US10701399B2 Annex A 2.4.2 (https://patents.justia.com/patent/10701399). Endpoints are converted to bounded first-order fixed-point polynomial coefficients for existing GPU consumers; libplacebo uses a 64-bit shift for the coefficient scale. Mixed curves, unnormalized syntax, invalid pivots and overflowing or nonfinite deltas are rejected. The helper regression test verifies numeric bounds and exact PTS association; an actual RPU fixture and calibrated output comparison are still required. NLQ_MU_LAW and extended type-3 inverse mappings remain unsupported rather than being approximated with an incompatible transform. The local portable tests compile and run with undefined-behavior checks, including 25 TFF and 25 BFF frames generated by FFmpeg; this is not Android hardware validation.

### Frame-coded AVC and HEVC extension

The qualified route also accepts a narrow single-slice AVC/HEVC Annex-B access unit after the MediaCodec bitstream filter. The independent pinned parser must prove an explicit two-field Picture Timing SEI, frame rather than separately coded field structure, SDR 8-bit 4:2:0 and unchanged dimensions. HEVC retains raw pic_struct 3/4 for this private parser only; progressive, duplicate, repeated, ambiguous and non-base-layer cases remain fallback. Exact PTS matching, parser recreation on flush and the empty production firmware/codec allowlist are unchanged. Multi-slice pictures and field-coded AVC/HEVC remain outside this contract pending further validation.

The normalized floating-point endpoint variant now permits signed differences when every reconstructed endpoint remains in the specified normalized range (US10701399B2 Annex A 2.4.2). Fixed-point endpoint differences remain unsigned. The host-generated RPU fixture includes an ascending and descending curve and tests every BL codeword against independently calculated interpolation; µ-law and extension mapping modes still lack an interoperable syntax/reconstruction contract. These tests are not physical color validation.

The linked host CI additionally encodes single-slice AVC TFF/BFF and HEVC frame-coded woven pictures. The HEVC fixture writer changes only the test-only picture timing source-scan bit; the unmodified progressive-signaled picture is a negative test. This verifies coded syntax and parser integration, not Android decoder layout.

The linked host regression also downloads the external dovi_tool test RPU corpus (revision 41dae646193c12de152333ff5dbc33579cb9ef4a, each Git blob verified), parses profile 5, profile 8 and profile 7 FEL with strict CRC checks, and compares directly parsed polynomial, MMR and residual metadata with exact-PTS metadata delivered by the mocked MediaCodec route. Actual calibrated reconstruction and physical decoder validation remain separate acceptance criteria. No downloaded RPU is distributed in Ambient TV.

Device qualification keys now include the coded codec ID in addition to the selected component name, fingerprint and dimensions; a generic decoder component cannot transfer its MPEG-2 qualification to AVC or HEVC. The allowlist remains empty.

Multi-slice AVC/HEVC access units now require one first slice and bounded continuation slices, with all VCL headers parsed by pinned FFmpeg CBS. AVC verifies frame number, PPS, reference status, IDR and POC syntax and increasing macroblock addresses; HEVC verifies picture identity, segment addresses, layer/temporal identity and POC for independent slices. FMO/ASO, repeated first slices, unsupported NALs and invalid headers remain fallback. This does not claim physical decoder validation.

Separate coded-field input now has an explicit per-device contract for full woven output and whether its MediaCodec timestamp belongs to the first or second field. MPEG-2 uses picture structure and temporal reference; AVC requires consecutive complementary fields with matching frame number/PPS/reference class and adjacent POC, no MMCO5; HEVC requires explicit 11→10 or 12→9 pairing and consecutive POC. Pair metadata is published only after both AUs, reserves both PTS, rejects unmatched outputs and incomplete drain, and resets on flush. Device entries remain empty. Independently emitted half-height surfaces still require a distinct GPU weaving implementation; they are rejected rather than mislabeled as frames.

EP 4399874 B1 Table 6 explicitly defines extended identity and legacy fallback modes. The raw MPV bridge now converts ext_mapping_idc=1 (no residual) to identity coefficients on the frame-owned metadata snapshot, preserves DM and parser prediction state, and accepts 2-4/6-31 using the signaled legacy curves. Type 5 requires a paired Type-3 RPU and remains outside this production route; reserved high bits remain rejected. Strict FFmpeg parsing rejects unrecognized RPU types rather than silently reusing stale Type-2 metadata. Generated type-2 fixtures exercise all low-five-bit mapping IDs. See https://data.epo.org/publication-server/rest/v1.2/publication-dates/2025-07-09/patents/EP4399874NWB1/document.pdf (Table 6, p. 18).

The independent native reference `ambient_dovi_tpb_reference.h` implements the bounded isolated Type-3 payload syntax in EP 4399874 B1 Table 8, including partitions, sparse coefficient masks, shared bases, clipping and preferred L0 metadata. It preserves 10/12/14/16-bit coefficient encodings; only binary16 is evaluated, since the nonstandard formats' bias and special-value semantics need independent confirmation. The degree 1–3 uniform B-spline tensor reference and US9066070B2 Eq. 6 mu-law inversion use explicit parameters. UBSan host tests check malformed/truncated payloads, basis partition of unity over all 10-bit codewords, clipping, nonfinite coefficients and mu-law round trips. These references do not yet enable production playback: Type-3 container association/CRC, nonstandard float formats, predefined coefficient tables, GPU integration and real-world reference samples remain outstanding; the RPU bit encoding of mu-law parameters is not established.

### Explicit Vulkan half-field weaving

The pinned FFmpeg `interlace_vulkan` filter gains `ambient_half_fields=1` for already paired half-height NV12/P010 GPU field textures. Use `interlace_vulkan=ambient_half_fields=1:scan=tff:lowpass=off,bwdif_vulkan=mode=send_field:parity=auto:deint=all` (or `scan=bff`). It allocates full-height Vulkan planes and selects the exact source row `y/2` by parity, with no CPU pixel readback. The ordinary full-height interlace mode remains unchanged. This filter expects explicitly ordered input fields and is not yet automatically selected by the MediaCodec route, which still rejects independently emitted surfaces. Physical field layout and frame timing must be established before enabling an automatic route.

### HEVC Type-3 companion transport

The MPV raw HEVC bridge now recognizes one immediately adjacent Type-2/Type-3 NAL pair for a single base-layer picture and rejects duplicates, non-adjacent companions, unexpected Type-3, and missing companions for ext_mapping_idc=5. Before stripping both NALs it verifies the strict common RPU CRC envelope (MPEG-2 polynomial, prefix and terminator) and continues using the explicitly permitted Type-2 legacy reconstruction. The AV1 and FEL paths remain unchanged. The CRC test uses an independently generated synthetic envelope, not real Type-3 media; the exact Type-3 payload offset and vendor-specific framing variants are not established. No custom TPB reconstruction is enabled by this transport change.

### Experimental Type-3 Vulkan reconstruction primitive

`ambient_dovi_tpb_gpu.h` dispatches the tensor-product prediction directly on a normalized, full-resolution GPU Y/Cb/Cr codeword texture before color conversion. It uploads only validated per-partition binary16 coefficient metadata, visits at most 4×4×4 basis terms per component and writes GPU output. The host Vulkan test compares 6,144 synthetic input vectors across sparse coefficients, mixed basis degrees and clipping with the double-precision CPU reference. The test readback is diagnostic only. This is a linked GPU primitive and not yet the automatically selected MPV RPU renderer: the exact Type-3 header/payload boundaries and normalized planar input/partition mapping still need verified samples. The production route continues to use the documented Type-2 fallback.

The reference now extracts every documented compact TPB float layout (E3M6, E4M7, E5M8, E5M10) and can decode an explicitly supplied exponent/zero/special-value policy. Exhaustive codeword tests verify a conventional IEEE-like policy as a mathematical hypothesis only. No Dolby compact policy is selected implicitly. WO2017079132A1 Table A-1-8 supplies the shared NLQ prefix (`nlq_offset`, `vdr_in_max`) with fixed Exp-Golomb/fraction and binary32 forms; the new reference parses those fields with exact bounds and consumed bit count. The actual mu-law-specific parameter coding is still undocumented, so neither the compact policies nor mu-law are enabled in production. No guessed mu or Lmax values are used.


### Physical woven-field qualification matrix

Run the isolated, matching renderaudit APK against a real device with `TEST_AHB_FIELD_QUALIFICATION_ONLY=1 AHB_QUAL_CODEC=h264 bash scripts/test_frame_transport_device.sh SERIAL FIXTURES RESULTS` (repeat with `mpeg2video` and `hevc`). Each codec needs independently verified, zero-start 25-picture/s TFF and BFF SDR 8-bit 4:2:0 files named `<codec>-T.mp4` and `<codec>-B.mp4`, at least 375 decoded pictures each. Both 25 and 50 fps BWDIF must pass on the actual MediaCodec NV12 Vulkan route. The verifier requires at least 250 contiguous, individually verified field-layout references per case, a consistent firmware/component/codec/geometry tuple and source SHA-256. A successful matrix creates a review-only JSON candidate; it never edits the production qualification table. Lifecycle tests (seek, flush, decoder recreation) and independent-field output PTS semantics still require device evidence. No physical device has been qualified here.

The canonical TPB reference additionally generates normalized Y/Cb/Cr 17³ or 33³ lookup tables as an independent comparison oracle. The mu-law reference uses the explicit-parameter inverse from US9066070B2 Eq. 6 and can generate a per-codeword 8–16 bit EL LUT, optionally compensating by half a quantization step as described in the patent. These operations only consume metadata/parameters and do not read pixels. They are test/reference utilities, not implicit NLQ bitstream interpretation. Neither a real Type-3 custom mapping renderer route nor an undocumented mu-law RPU parameter syntax is certified by these tests.

Independent-field qualification mode 3 now tags each exact decoder output with a pair PTS and phase, imports each half-height AHB on GPU, and automatically passes it through a private interlace_vulkan half-field graph before MPV's normal BWDIF path. The first field is consumed without publishing a video image. Pair identity, parity and timebase are checked; seek/reset destroys the graph. The original first-field PTS is retained and output duration derives from both field timestamps. The qualification table is still empty: mode 3 requires physical evidence for that exact firmware, component and geometry, not a frame-coded qualification.

The experimental Type-3 common-envelope parser uses a single explicit 6+11-bit RPU header (US20180278963A1 Table A-1-3), followed by the EP4399874B1 Table 8 payload, zero alignment, common CRC and RBSP terminator. It requires the Type-2 format and partitions, never scans for an offset, and appends a bounded frame-owned Binary16 coefficient snapshot to exact-PTS AVDOVIMetadata only when `ambient_tpb_experimental=1`. This envelope composition is an experimental inference, not a confirmed commercial stream layout. Only one partition, no preferred L0 override or residual, and at most eight basis functions per axis are admitted; all other cases retain legacy reconstruction. The synthetic regression verifies the inferred framing and malformed CRC/format rejection.

The pinned MPV/libplacebo build maps the validated experimental Type-3 snapshot into its frame-owned Dolby metadata and dispatches a sparse tensor-product GPU reshape before the ordinary Dolby color conversion. It uses the decoded normalized signal, not post-conversion RGB, and returns before legacy polynomial/MMR reshape to avoid a double transform. The ordinary legacy curves remain intact for unsupported snapshots. The experimental decoder option is off by default; the current code does not establish a proprietary envelope from actual samples or enable automatic production use. All linked builds and color comparisons still need CI/device evidence.

### Isolated separate-surface hardware qualification

Run `AHB_QUAL_MODE=separate TEST_AHB_FIELD_QUALIFICATION_ONLY=1 AHB_QUAL_CODEC=h264 bash scripts/test_frame_transport_device.sh SERIAL FIXTURES RESULTS` with separately coded `<codec>-separate-T.mp4` and `-B.mp4` fixtures (not generated frame-coded substitutes). The isolated `.renderaudit` app selects mode 2, which allows the exact independent-field contract solely with a full-height reference manifest and actual decoder identity. Each pair is imported as half-height surfaces, woven on Vulkan and compared by diagnostic full-frame NV12 SHA-256 before BWDIF. The verifier requires half-height import evidence, matching PTS/parity, both cadence modes and both field orders. A review-only mode-3 candidate records coded and output geometry separately; no hardware is automatically allowlisted. No actual device was accessible for this change.

### Authentic external Dolby sample inventory

`python3 scripts/audit_dovi_reference.py INPUT.mp4 --report report.json --require-type3` demuxes a bounded clear HEVC sample without reencoding, independently checks MPEG-2 CRC, counts actual RPU types and records adjacent candidate Type-2/Type-3 SHA-256 pairs. It fails if no Type-3 candidate exists, instead of treating P5/P8 transport as Type-3 validation. Reports contain digests only. Dolby's public browser test kit (https://ott.dolby.com/browser_test_kit/help_files/topics/r_test_signals_all.html) documents P5/8.1/8.4 streams, not a confirmed Type-3 corpus. Chromium's pinned test assets `glass-blowing2-dolby-vision-profile-5-frag.mp4` and `glass-blowing2-dolby-vision-profile-8-1-frag.mp4` are remuxes of original Dolby test samples (https://chromium.googlesource.com/chromium/src/media/+/38080e4fd47e9af0bb9c72c57206ff52d7ccd33c/test/data/README.md). Their inventory is a discovery/negative-control test, not a claim of Type-3 conformance. The explicit `--require-type3` path remains mandatory for an actual candidate. No public Type-3 vector was confirmed.

The native-adapters CI now downloads both Chromium remuxes at pinned revision `ccdefdd2081e825ac441e2a802ad24928aa6416e` and verifies their exact Git blob IDs (`70e53b60d17e74ae68d18819d15dfeaaacc93ad5`, `129881c2d1b599c03b759ac47a0320919adca8f1`) before running the independent RPU inventory. No media is committed or uploaded as artifacts. The two samples are controls, not guaranteed Type-3 sources. Local network restrictions prevented downloading the binary files in this session.

`verify_dovi_external_rules.py SAMPLE ORACLE.json ORIGINAL_REFERENCE_REPORT --report CANDIDATE.json` is a separate, fail-closed evidence comparator. It requires the exact source SHA-256, external decoder name/version, original report SHA-256, RPU digests and bit offsets. Compact-float evidence must include both signs, exponent zero/one and upper exponent boundaries; a candidate is accepted only if exactly one bias/implicit-one/subnormal/reserved-exponent policy fits all supplied values. For NLQ it requires an independently identified method-1 field, nonoverlapping bit ranges for explicit parameters, exact coefficient comparison and independent residual values with sign/zero coverage. The JSON is a transcription/export of external results, not an authenticated signature; it requires manual source review and never enables a production mapping. Synthetic test values only check the comparator, not Dolby's rules. The official Dolby verification toolkit is referenced at https://professionalsupport.dolby.com/s/article/Dolby-Vision-QC ; no license or manufacturer export was available in this environment.

### Reproducible, independently computed patent examples

The checked-in `dovi_patent_vectors.h` is generated by a standalone JavaScript bit writer and generic degree-zero-to-degree-N B-spline recurrence (not the C/GPU piecewise implementation). It covers six Type-3 example payloads and inferred common-header CRC envelopes, 528 normalized signal vectors for binary16 with sparse/shared bases, mixed degrees and clipping, raw compact coefficient codewords, malformed CRC/truncation, and 65 explicitly parameterized mu-law outputs. CI regenerates the corpus byte-for-byte, then checks the C parser and reconstruction under UBSan. No proprietary bias is assumed for the compact codewords. These are self-authored examples of the published syntax (EP4399874B1 Table 8), not authentic Dolby-authored bitstreams or independent manufacturer decoder output; the external qualification gate remains unchanged.

The required `MPV Type-3 integrated Vulkan reference` job builds the exact pinned MPV libplacebo, stages its Type-3 reshape, decodes the checked-in candidate RPU envelopes and compares all 528 independent patent-example signal vectors against the actual integrated shader. It also checks alpha preservation and invalid-coefficient identity fallback. Unlike the older VLC-libplacebo smoke test, absence of the patched metadata API is a compile error. Validation layers remain enabled. This is GPU conformance to the synthetic model, not an authentic Dolby or physical MediaCodec qualification.

### Direct manufacturer original corpus

`dolby_manufacturer_manifest.json` pins all six original Netflix Sol Levante Dolby Vision test files published by Dolby Laboratories at revision `957c53ac160e11ae581aa1f4fe811a8ad6cf27df` to the manufacturer's Git LFS SHA-256 object IDs and byte lengths. The `Dolby manufacturer reference inventory` workflow downloads the original three HD files automatically; optional dispatch audits the UHD originals as well. Each sample is hashed before analysis, independently probed with upstream ffprobe for HEVC geometry, Dolby profile/compatibility and decoded Dolby side data, and scanned for actual CRC-valid Type-2/Type-3 pairs. Only JSON inventory reports are retained. The discovery job requires every selected source to succeed, reports absence of Type-3 explicitly and can require a real companion on manual dispatch. The source bytes are manufacturer originals, but these locally generated inventory outputs are not Dolby decoder color references. The public repository documents P5/8.1/8.4, not a confirmed Type-3 vector; the experimental production gate is unchanged. No local download was possible due to DNS restrictions.

The official manufacturer corpus workflow now also builds Dolby Laboratories' published `dlb_mp4demux` at `fd5ddf9bab4c54c4abe10e3b508ce04346362f67` and requires the Dolby and FFmpeg demuxers to agree on the complete ordered, length-delimited RPU byte digest, picture count, types, CRC status and Type-3 associations. Only normalized RPU bytes are compared; differences in Annex B framing are irrelevant. This deprecated reference demuxer is isolated to official test files in CI and is not shipped with the app. It is not the Dolby Vision professional color decoder SIDK: the public `dolby_vision_professional_decoder_plugin` repository contains examples requiring that separate SDK. No proprietary decoder output or Type-3 conformance is claimed from the demux result.

### Final public-source assessment of proprietary numeric encoding

EP4399874B1 paragraph 0082 (page 21) explicitly defines the sign/exponent/mantissa widths for TPB types 0 through 3, but does not state the exponent bias, implicit leading significand bit, zero/subnormal or maximum-exponent rules. Its mention of half floats motivates the experimental IEEE binary16 interpretation of type 3; it does not explicitly mandate IEEE 754. Two otherwise identical E3M6 decoders with biases 3 and 4 map codeword 0x00c0 to 1 and 1/2 respectively, and the same ambiguity exists for E4M7, E5M8 and E5M10. Therefore all four types require authentic numeric evidence for manufacturer qualification, not only the three compact formats. An independent standard-library binary16 oracle checks all 65,536 codewords against the candidate model, but cannot establish Dolby wire semantics.

US20190373290A1 Appendix A-1-3 defines `nlq_method_idc` as three bits, and the enhancement-layer inverse quantization section assigns value 1 to `NLQ_MU_LAW`. Appendix A-1-8 defines the common parameter prefix but not the additional mu-law serialization. US9066070B2 claim 10 defines the forward transfer curve, whose inverse can be checked with numerical bisection. The actual field order, widths, representations and decoder rounding/clipping remain unverified. FFmpeg 8.1 documents this same limitation in its public DOVI parser. The external comparator reports candidate matches within its tested model family, never manufacturer conformance. The experimental option remains opt-in; no production enablement or qualification claim is made.

Sources: https://data.epo.org/publication-server/rest/v1.2/publication-dates/2025-07-09/patents/EP4399874NWB1/document.pdf ; https://patents.justia.com/patent/20190373290 ; https://patents.justia.com/patent/9066070 ; https://www.ffmpeg.org/doxygen/8.1/dovi__rpu_8h.html .

Audit hardening: the isolated field qualification runner invalidates both prior candidates and all selected-codec matrix evidence before any ADB command. Failed device discovery/installation checks cannot leave old logs usable as a fresh qualification. Candidate JSON publication is atomic. The MediaCodec Vulkan bridge rejects missing or asymmetric decoder-authored field-pair metadata and invalid half-height audit geometry before AImage consumption; failed weave input clears pending GPU filter state. These changes do not qualify any firmware or physical decoder.

Lifecycle audit: a separately coded field graph is cleared on decoder guard/reopen, GPU pool replacement, and transition back to whole-frame pictures. A pool change between the two fields fails instead of mixing generations. MPV now detects a pending half-frame at actual decoder EOF and requests fallback rather than silently accepting a truncated field pair. Intentional seek/flush still clears the graph normally. No change to firmware qualification or experimental opt-in status.

Audit: HEVC slice qualification now applies the implicit `pic_output_flag=1` when the active PPS does not signal that field. The pinned CBS syntax template reads the member only if `output_flag_present_flag` is set; an unconditionally zero member was incorrectly rejecting otherwise valid HEVC pictures. Explicit non-output pictures remain rejected, and explicit output flags remain checked across independent slices. The existing actual x265 progressive-negative and interlaced-positive fixtures remain required. Chromium remux inventory now falls back to the official Gitiles endpoint on mirror errors or a blob mismatch; the original pinned Git blob hash remains mandatory for both endpoints. The prior pinned MPV integrated Vulkan job successfully rendered all 528 synthetic patent-example vectors with validation enabled (run 46283189330, job 141409818390).

The positive frame-coded HEVC fixture now sets the VPS and SPS profile-tier-level progressive/interlaced source flags consistently with its Picture Timing SEI. The pinned CBS parser correctly rejects the former contradictory fixture; its validation has not been weakened. Local FFmpeg trace_headers confirmed the flags for both TFF and BFF, field_seq_flag remains zero, and decoded YUV420P SHA-256 was unchanged for both fixtures. CI also checks unchanged decoded pixels before the linked native parser test. The complete pinned-CBS regression still requires its next CI run.

Android build audit: both ARM ABI runs failed the mandatory Vulkan BWDIF configuration check even though Vulkan Video was enabled. The pinned FFmpeg filter dependencies require `spirv_compiler`; merely finding NDK glslc is insufficient. The Vulkan build now builds the reviewed glslang 15.1.0 revision as a separate native host executable, verifies both staged BWDIF and interlace shaders using the pinned FFmpeg glslang command-line contract, passes its absolute path through `--glslc`, and explicitly requests both filters. The mandatory post-build configuration checks remain; failed configurations include the shader probe details. No Android link success is claimed until CI completes.
