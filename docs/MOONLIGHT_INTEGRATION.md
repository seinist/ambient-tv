# Moonlight / Sunshine — native Ambient TV integration (experimental)

## Status as of 2026-11-26

PR #494 builds a native GameStream client **inside** Ambient TV; it does not
launch an external Moonlight APK or route game video through Media3/MPV/VLC.
The PR is a **DRAFT** and normal APKs still ship with the optional native core
disabled. No real Sunshine/Shield/Philips/phone session has been accepted yet.

### Implemented technical components
- Host profiles, on-demand Android NSD/mDNS discovery and bounded public serverinfo.
- Moonlight Android v12.2 with pinned common-c and patched ENet, 4 ABI build
  matrix, 16 KiB ELF alignment; original upstream protocol Java/JNI in a
  protocol-only module rather than upstream's launcher UI.
- Upstream PIN challenge-response pairing, per-install AndroidKeystore client
  identity, encrypted host certificate pins and HTTPS-only authenticated catalog.
  A host certificate change must not auto-repair or silently use HTTP.
- Cached multi-host application lists and artwork, favorites/recents, explicit
  PC wake button, browse/detail screens, sidebar/handheld navigation, global
  search and configurable Home shelves; no automatic NAS or PC wake on Home.
- Experimental StreamEngine using NvConnection + MediaCodec Surface + AudioTrack
  with separate media player lifecycle. 8-bit H.264/HEVC/AV1, tentative HDR10
  negotiation with Main10/BT.2020/PQ metadata and SDR fallback.
- Physical gamepads, keyboard, mouse, touch, input release on focus changes,
  native controller hotplug and rumble, and reuse of the existing Companion
  TLS phone-gamepad session, not a new unauthenticated receiver.
- Portable stream quality preferences: resolution, FPS, bitrate, H.264/HEVC/AV1,
  HDR10 auto/on/off, stereo/5.1/7.1. Host profiles and preferences are portable;
  certificates and keystore keys are never part of backup or Companion sync.

### In-player playback UI

The `MoonlightStreamActivity` now uses the same right-anchored
`RightPanelOverlay` / `RightSidePanel` used in Ambient TV's other systems.
The full-screen OSD deliberately has **no seekbar, timeline pause, chapter skip,
next episode, renderer selector or other file-video controls**, because the PC
desktop stream is interactive rather than a seekable video file.

The OSD's wired actions are:
- **Resume**: hides the overlay; the remote game continues.
- **Text**: sends at most 512 characters of UTF-8 to the connected PC.
- **Info**: displays stream status and sampled decoder, audio, frame and
  network metrics where supported.
- **Options**: opens the right-side playback settings page, with streaming
  quality, text entry, info and an explicit remote quit subpage.
- **Disconnect**: stops the client connection and leaves the PC game running.
- **Quit game on PC**: nested in Options, *only with explicit confirmation*;
  invokes authenticated Sunshine cancel; errors are reported without claiming
  success. It is never tied to Android Back or Activity destruction.

Quality changes made during streaming persist for the **next stream connection**.
They do not mutate live MediaCodec/RTSP parameters behind the user's back.
Back moves through panel subpages within the same right drawer and returns
the D-pad focus to the OSD button that opened the panel.

### Vector logo
`app/src/main/res/drawable/system_moonlight.xml` is the existing Android
VectorDrawable (a stylized display and moon). It is the Android-native
SVG-like vector asset, **not a standalone `.svg` file**. It is referenced by
`MediaSystem.MOONLIGHT` and used by the system menu, settings and player panel.

## Upstream and license

- Moonlight Android: https://github.com/moonlight-stream/moonlight-android
- Pinned reviewed release: v12.2.
- Native transport: https://github.com/moonlight-stream/moonlight-common-c
- common-c includes a **modified ENet**. Do not substitute an unrelated
  system libenet. Retain GPL-3.0 notices and corresponding sources.

## Security and lifecycle invariants

Pairing data must remain separate from portable profile preferences. Discovery
never confers trust. Application list/artwork and remote quit must use mutually
authenticated, pinned HTTPS. Disconnect must not terminate the remote process.
OSD/settings/menu transitions release held buttons, cursor inputs and vibration.
The libretro engine, video players and Android Auto do not own these resources.

## Audit follow-up

The audit introduced bounded XML/HTTP parsing and cancellable requests, an
authenticated post-pairing identity check, owner-scoped streaming and input,
serialized native start/teardown, explicit remote-app checks before quit,
codec capability negotiation, decoder and audio recovery safeguards, input
mapping/capabilities, pointer routing, aspect-ratio layout, bounded reconnect,
and sampled playback statistics. Catalogs use a 60-second process-local
authenticated freshness window, remain browseable offline, and are refreshed
only on visible entry/poll, explicit refresh or completed WOL. Artwork uses
the shared priority scheduler and certificate-scoped cache. The native feature
is still opt-in. Cancellation cannot undo a host launch already accepted by
Sunshine, and the current-game check and remote quit are separate host requests.

## Native latency and adaptive buffering

- The opt-in MediaCodec renderer copies picture fragments synchronously from
  the active native decode unit directly into the codec's writable input
  buffer. JNI validates the direct address, exact byte count and capacity.
  The unit is thread-local and cleared before native packet ownership ends.
  Codec-configuration NALs retain the separate byte-array path, and the base
  renderer keeps its legacy callback. This is one CPU copy, not end-to-end
  hardware zero-copy.
- If a surround stream falls back to stereo, Opus PCM is downmixed natively
  before the JNI short-array copy. ARM64 uses NEON for four frames per iteration,
  including saturation; other ABIs and remaining frames use the scalar
  implementation. Native allocation failure retains the Kotlin fallback.
  The Opus source pin is unchanged; the archive is now built locally.
- The session-local network policy samples ENet RTT variance, observed frame
  gaps and network status once per second. After two pressure samples it may
  increase the audio reordering reserve (4–30 ms, in addition to the FEC
  block's negotiated duration) and the video UDP receive-capacity tier.
  After ten consecutive stable samples the reserve falls by 3 ms, down to
  the latency/balanced/smooth floor (4/6/10 ms), and video capacity falls one
  tier. Missing RTT telemetry cannot trigger shrinkage. Video receive capacity
  preserves the upstream 2048-packet floor and caps at 4096 packet-equivalents;
  the OS may clamp or reject changes. This is a kernel capacity, not an
  intentional video playout delay. Only the receive thread calls setsockopt.
- Android CI runs source-level native regression harnesses for JNI copy bounds,
  thread ownership, scalar/ARM64 NEON downmix parity (via QEMU) and socket
  capacity limits. The Kotlin policy has deterministic hysteresis tests.
  These do not replace device measurements of actual decoding, presentation,
  network jitter, underruns or input-to-photon latency.

- Native PCM uses a session-owned direct ByteBuffer for stereo or compatible
  surround output. The sink writes synchronously using AudioTrack's nonblocking
  ByteBuffer API; only a partial-write tail is copied into its own pending
  storage. Non-opt-in renderers or direct buffer allocation failure keep the
  short-array path. The borrowed view cannot outlive the callback.
- The pinned NanoRS submodule uses a specialized single-erasure reconstruction
  with the negotiated parity coefficients (including custom audio parity),
  explicit ARM64 XOR vectorization and the existing finite-field SIMD kernels.
  Multi-erasure reconstruction remains on the general solver. A regression
  harness checks unaligned buffers, odd lengths, every single erasure/parity
  row, multiple erasures, insufficient parity and concurrent initialization.

- Opus 1.6.1 is fetched from the reviewed full commit and built from source
  with the consuming NDK 30 toolchain for every requested ABI. Static PIC,
  -O3, ThinLTO, upstream runtime SIMD selection and ARM64 Cortex-A57 tuning
  are enabled. Fast-math is disabled; the original verified archive hashes
  remain provenance records, not the linked library. CMake and Ninja are
  required on the build host.
- ENet selects an optional ARM64 IEEE CRC32 implementation through HWCAP;
  generic builds keep the byte-table implementation. CRC32C is not used.
  The tests compare the actual implementation to a polynomial reference.
- NanoRS uses direct one- and two-erasure reconstruction and restricts general
  elimination to the active matrix columns. The video receive owner adapts
  recvmmsg batch width between 1 and 8 without waiting to fill a batch.
  Queue-depth telemetry uses relaxed atomic loads; ownership, shutdown and
  condition-variable behavior remain protected by the queue mutex.

## Release and device acceptance gates

- All four native ABIs must compile, pass alignment checks, and appear in the
  correct verification APK. Run the native-enabled unit tests and R8 check.
  The CI verification APK intentionally omits unrelated native media builds;
  it is **not** a distribution artifact and does not replace the full build.sh.
- Native Android and common-c license texts, available ENet/NanoRS notices,
  exact source pins and patch list are packaged under assets/moonlight-licenses.
  The repository's CC0 dedication does not change the GPL-3.0 distribution
  obligations for the combined APK. The upstream dependency update
  [31b7003](https://github.com/moonlight-stream/moonlight-android/commit/31b700304a9eb2827516f52c33d9da0845fc1ece)
  identifies the [exact Android dependency build](https://github.com/cgutman/moonlight-mobile-deps/tree/419349aa689e8749a9fb91a22dc45531ddd3df45),
  including NDK 29.0.14206865 and submodules
  [Opus 1.6.1](https://github.com/xiph/opus/tree/22244de5a79bd1d6d623c32e72bf1954b56235be)
  and [OpenSSL 4.0.2](https://github.com/openssl/openssl/tree/f089acdf4bc7ba94a79f4bf6eb7362c3e7d14aa9).
  Exact license texts, Git blob hashes of all eight static archives, and
  source/build references are packaged and checked. New binary hashes require
  review before an upstream upgrade is accepted. The release distributor must
  still provide complete corresponding source and notices for the combined
  APK; passing the license-asset check alone is not legal certification.
- Test against Windows/Linux Sunshine on Shield, Philips TV and phones:
  pairing/revocation, WOL, cancellation at every handshake stage, hotplug and
  Companion handoff, stereo/surround, SDR/HDR10, codec negotiation, display
  mode restoration, frame pacing, latency and long reconnect/stop cycles.
- Test standard builds with Moonlight disabled and verify no unrelated
  playback, gaming, settings, backup or Android Auto regression.

**Do not merge or enable Moonlight in normal releases until these gates pass.**

### Follow-up audit gates

- Native decode-unit bounds and JNI callback failures are checked before allocation; vendor non-direct buffers use a bounded synchronous array fallback. PCM writes must remain channel-aligned, including partial tails. The queue estimator extrapolates only after observed playback progress.
- Socket capacity is read back from SO_RCVBUF; Linux bookkeeping doubles the reported capacity, which is normalized for tier changes. Artwork lookups and proof reuse are bounded and identity-scoped. Launch and quit still require a fresh authenticated probe.
- The host Opus comparison builds a separate O2 baseline and O3/ThinLTO candidate, runs upstream API/decode tests and compares identical multichannel bitstreams and loss concealment, reporting median CPU time. These are host measurements, not Shield/Android device benchmarks or a substitute for official external conformance vectors.

- Follow-up hardening: irreversible audio-sink failure is quarantined; native audio scratch is freed even if JNI attachment fails, and global references are collected after the stop worker joins. The depacketizer caps native frame assembly before allocating additional fragments. UDP receive-buffer resizing retries at most three times with monotonic backoff. Pinned artwork connections use a dedicated bounded HTTPS pool (not shared with launch, pairing or quit); cache reads no longer hold the global disk-writer lock. Input queue items are invoked directly without drain-time closure allocation. Opus comparisons time only in-memory decoding and cover the exact legacy 5.1 mapping plus representative negotiated 7.1 and independent-channel modes at 5/10/20 ms; device measurements and external normative vectors remain separate acceptance gates.

## Additional device validation and distribution gate (2026-11-28)

The player Info panel reports the decoder's actual MediaCodec output color
standard, transfer, range and HDR metadata length, separate from the negotiated
HDR signal. BT.2020/PQ reporting is evidence of decoder output signaling,
not a measurement of panel luminance or HDMI InfoFrames. Use **Copy diagnostic
snapshot** to retain the redacted decoder, FPS, loss, network, queue and latency
observations before and after each test. Nothing is uploaded automatically.

On each device (Shield, Philips TV and phone), test Windows and Linux Sunshine:
- H.264/HEVC/AV1 SDR and HEVC/AV1 HDR10 where supported; explicitly record
  unsupported profiles rather than treating fallback as HDR success.
- For HDR, use a known PQ/BT.2020 test pattern, verify the TV/HDMI HDR mode,
  compare grayscale/primary color patches with a meter where available,
  and verify that SDR returns correctly after switching/disconnect.
- Record diagnostics after warm-up and after at least 60 seconds at each
  resolution/refresh/bitrate/pacing setting. Repeat after reconnect, packet
  loss/jitter and network interruption. Keep raw samples and device/host versions.
- Measure input-to-photon externally with a high-speed camera (or a calibrated
  photodiode and input trigger). Measure at least 30 events for median and p95.
  The decoder and input dispatch statistics are not input-to-photon measurements.
- Verify physical controller motion on Android 13+ with a supported gamepad.
  Host-requested rates are capped at 120 Hz, subscriptions end on focus/OSD
  changes; Android 12 is conservatively excluded. Companion sensor units are
  converted from g/rad/s to m/s²/deg/s. Confirm axis orientation on real hardware.
- Text panel supports explicit paste into the editable field and explicit send.
  This is text injection, not a bidirectional remote clipboard synchronization.

The dedicated Moonlight full distribution validation workflow executes the
normal four-ABI release path with Moonlight enabled and a disposable signing
key, and omits Monogram as requested for this validation. It does not publish.
It verifies APK signatures, alignment, Moonlight ABI and license assets,
then generates per-component source archives, notices and SHA-256 manifest
using the exact checked-out pins and reviewed Ambient patches. This is
Moonlight corresponding-source packaging, not certification of every
third-party library in the combined APK. A public signed release still
requires device acceptance, complete combined-app license/source review
and the distributor's actual signing key.

Android MediaCodec Surface output already avoids CPU copies of decoded
pictures. Its public compressed input API lends a codec-owned ByteBuffer;
the GameStream UDP/FEC/reassembly buffers have different ownership. A
portable end-to-end hardware zero-copy compressed path is not available
through this API; claiming it by using a direct ByteBuffer would be incorrect.
Keep the bounded one-copy compressed path and direct Surface output until
a vendor-supported externally importable compressed input path is available.

### Reproducible measurement report

Copy two diagnostic snapshots from the same running stream, at least 60 seconds
apart, and save them as local text files. Then run:

```bash
python3 scripts/moonlight_device_validation.py before.txt after.txt --expected-hdr hdr10
```

For external input-to-photon measurements, provide camera frame indices
(input indicator activation and first visible response), one event per CSV row:

```csv
input_frame,presented_frame
120,128
```

```bash
python3 scripts/moonlight_device_validation.py before.txt after.txt \
  --expected-hdr hdr10 --camera-csv camera.csv --camera-fps 240
```

Use at least 30 actual events (the row above only illustrates the format).
The script rejects session changes, counter resets and insufficient elapsed
time, and reports missing measurements as unknown. Keep the camera footage
and color-meter/HDMI observations alongside each report.

### Audit hardening

Diagnostic snapshots v2 carry a random per-stream measurement identifier and independent audio/decoder generations. Interval P95 is computed from bucket-count differences (upper bucket bounds); current cumulative telemetry is retained for troubleshooting. A changed renderer generation or HDR transition invalidates a comparison. Input queue age distinguishes oldest and latest coalesced state; operation duration includes the local dispatch/native call, not host processing or input-to-photon. Required HDR waits for the real host signal and fails if it cannot establish HDR; unknown vendor metadata is not proof of HDR. The normal manually dispatched release workflow has a Moonlight opt-in, disabled by default while device acceptance is pending. When enabled it requires a source archive and compares all packaged Moonlight notices with the prepared source notice hashes before release draft creation.

### Copy-free decoder capability measurement after the main integration

The diagnostic snapshot distinguishes the active compressed input path from Android's
API-30+ `MediaCodec.LinearBlock.isCodecCopyFreeCompatible` capability of the selected
hardware decoder. A positive result is not proof of end-to-end zero-copy: the current
RTP/FEC fragments still have to be written to a codec-owned input buffer. Direct JNI
picture copies, array fallback pictures and legacy array pictures are counted separately.
The device comparison tool reports their interval counts; older v2 reports remain valid.
Do not enable a block-model decoder without testing its callback lifecycle, buffer
ownership, HDR transitions and recovery on real hardware. Android's block-model API
requires asynchronous callbacks rather than the current synchronous dequeue path.

Stock Sunshine does not currently implement a negotiated bidirectional clipboard;
its text-only proposal was closed as not planned (Sunshine #5384). Foundation Sunshine
has a separate control extension (0x5508), not part of stock GameStream. Ambient TV's experimental text-only implementation is documented below; it does
not send clipboard data to unnegotiated peers or synchronize clipboard contents
automatically. The existing explicit client-to-host text injection remains available.

### Experimental Foundation Sunshine text clipboard

The optional bidirectional text clipboard uses Foundation Sunshine's negotiated
control extension 0x5508: feature bit 0x04, v1/TEXT kind 1, little-endian 32-bit
echo token and payload length, then UTF-8 bytes. Protocol reference:
https://github.com/qiin2333/moonlight-common-c/blob/7f996093d20fad2d50029170da16506828b33152/src/Limelight.h
Stock Sunshine and GameStream hosts keep the existing explicit text-injection
path. Clipboard is offered only on Sunshine with negotiated control-v2
encryption and the text feature bit. No images, references, files, HTML, URI
coercion or background listener. The client caps text at 4096 UTF-8 bytes and
rejects malformed or oversized frames rather than truncating them.

The keyboard/text panel provides separate explicit send, enable-reception,
stop-reception and copy-received actions. Enabling reception starts with an
empty single-frame native mailbox. Only a new host copy is accepted; a second
valid message replaces the first. Leaving the panel, pausing the Activity or
ending the stream disables reception and discards buffered data. Local system
clipboard writes only follow a foreground user click; outbound content is
read only on a user click. Owner/generation checks and the native input gate
prevent stale actions from reaching a subsequent session. No clipboard payload
is persisted, included in diagnostics, or sent to an unnegotiated peer.

Test on a paired Foundation host with clipboard text enabled, including
Unicode/newline, 4096-byte boundary, empty/invalid messages, page/background
exit, reconnect, hostile unsupported kinds and a regular Sunshine host.
A successful ENet send is not a host clipboard acknowledgment. Device
interoperability and performance are evaluated using the acceptance matrix; this entry records implementation evidence.

## Experimental block-model input (2026-11-29)

Select Decoder input → LinearBlock (experimental) in the shared stream quality
settings (Android 11+). The default remains standard input. A compatible codec
is tried with the callback-only block model; configuration failure retries with
standard input. Runtime codec failure requests the existing conservative reconnect
with LinearBlock disabled for that retry; the stored profile is unchanged. An
in-session non-direct decoder recovery likewise returns to standard input. The diagnostic compressed_input_path distinguishes linear_block
from codec_input_buffer. RTP/FEC data still needs a synchronous copy into the
mapped block; the codec compatibility signal is not proof of end-to-end zero-copy.
Compare both paths on the same codec, host, resolution and bitrate, including
IDR recovery, HDR transitions, rapid disconnect/reconnect, frame pacing and
input-to-photon. No device or distribution acceptance is implied by this change.

For clipboard acceptance, use a Sunshine host that advertises the matching
clipboard capability. Verify ASCII, Unicode, newline and maximum-size UTF-8
text in both directions, explicit send/receive, no automatic Android clipboard
write, revocation on focus loss/stop, and no delivery after reconnect. Record
host and client versions and pass/fail without retaining clipboard contents.
An unsupported host is not a successful clipboard test.

### Combined distribution dependency audit (open)

The full-distribution verification now archives the resolved release runtime graph,
resolved artifacts and SHA-256 values, available upstream Maven POM files, native
APK library hashes and packaged license/notice candidates. Missing POMs are listed
explicitly; they are not classified as permissive. This is the Moonlight-enabled
verification configuration (Monogram disabled); it does not certify other feature
combinations. The independent upstream pins and source package remain required.

Review every resolved artifact and native/static dependency against its exact
source, license version, exceptions, build flags and corresponding source.
In particular: SmartTube and its MediaService/SharedModules, libretro frontend,
core packages, libretro submodules, mpv/FFmpeg and linked codec libraries, VLC,
SVP and optional native modules, shader/preset/texture assets, Cronet and other
Maven artifacts, bundled artwork and fonts. A component's presence in a lockfile
or a merged META-INF notice is not proof of compatibility. GPL-3.0 obligations
for the combined Moonlight APK require a complete compatible distribution and
corresponding source; do not treat the repository CC0 file as that grant.
No legal clearance, full distribution success or physical acceptance is claimed.

Use `--expected-input-path linear_block` when analyzing experimental device
measurements and `--expected-input-path codec_input_buffer` for the control
run. A silent fallback or unknown input path cannot pass this assertion.
The block path submits parameter sets with the IDR in a single input block;
the standard decoder retains the separate codec-config submission. The direct
picture slice starts after the parameter sets, avoiding accidental overwrite.

## Shared performance OSD integration (PR #565 dependency)

Moonlight provides a pure interval adapter and a composable line provider, using
only the existing once-per-second engine metrics. No separate hardware collector,
preferences, or graph renderer is introduced. Session, owner, decoder generation,
input path, HDR transitions and counter resets invalidate the interval. Render
callbacks are not physical screen presentation measurements. Network frame gaps,
local input rejection, output discard and callback cadence deficit remain separate.
After #565 merges, attach the provider to the shared PerformanceOsd extension slot
and the shared performance subpanel/optional action. Use the existing shared graph
for cadence deficit (estimated, not a drop count) or output-discard share (local
codec output only); unsupported callback telemetry remains a gap. The provider
must only be composed when the shared overlay is enabled and streaming.

Clipboard receive consent is revoked on actual window focus loss as well as
pause/stop and panel disposal. The Java-side permit is invalidated immediately;
queued native toggles cannot publish an obsolete acknowledgement. A receive
operation discards data if the permit changes while it runs, and the panel
rejects a late result even if the window has regained focus. Already submitted
network sends cannot be recalled. Render-callback evidence is now scoped to the
current decoder generation rather than cumulative session history.

The redacted diagnostics export now includes local decoder input rejection,
output discard and generation-specific render-callback counters. The device
comparison script treats older snapshots as legacy and never derives physical
display losses from them. For the shared graph, Moonlight supplies six metric IDs
(network frame gaps, output discard share, estimated callback cadence deficit,
RTT, decoder release p95 and input-dispatch p95), using an elapsedRealtime
history bounded to 120 seconds and 241 observations. Invalid samples are gaps;
new owner/session/measurement and lifecycle exit clear old histories. After #565
lands, bind the shared overlay's externalContent and externalGraphContent to one
MoonlightPerformanceReading. Map observations to FrameDropHistoryPoint using
MoonlightGraphMetric.milliseconds and estimated; reuse PlaybackFrameDropHistory
and the shared graph selection/preferences. No physical display drop claim.

The experimental block output path reads OutputFrame metadata and checks the
presence of a graphic buffer, as in Android's MediaCodecBlockModelTest, closing
only the temporary hardware-buffer handle before Surface release. No pixel
readback is introduced. This is a source-level correction, not device evidence.
The distribution inventory rejects mixed or duplicate ABI payloads, hashes the
whole APK, and binds the dependency/POM evidence to the corresponding-source
and update manifests. This integrity binding still does not grant legal clearance.

API-contract follow-up: Android's OutputFrame.getLinearBlock throws for graphic
output, and OutputFrame.getFormat is only valid until releaseOutputBuffer.
The Surface path now only inspects the graphic buffer and consumes frame format
synchronously on the callback looper, including the first actual picture after
startup or a format notification. No OutputFrame/format reference escapes its
owned slot. Reference: https://developer.android.com/reference/android/media/MediaCodec.OutputFrame

See [MOONLIGHT_COMBINED_LICENSE_AUDIT.md](MOONLIGHT_COMBINED_LICENSE_AUDIT.md) for the open distribution license findings and exact review scope.

Decoder watchdog and normal info panel now use generation-scoped callback evidence, suppress unknown FPS rather than showing a misleading zero, and use monotonic elapsed stall deadlines (one recovery per session). Full combined license clearance is explicitly outside the remaining PR implementation scope; existing source/notice and evidence packaging is retained and does not imply legal approval.

Audio/A/V audit: queue-budget correction resets on audio or decoder generation changes, during HDR transitions and invalid timing; underruns during recovery impose a cooldown. PCM callbacks validate packet bounds and channel alignment, recheck the combined queue after draining a previous tail, and rebuild an AudioTrack whose write position becomes uncertain. Focus transitions invalidate previous timestamp estimates. These local queue estimates do not establish physical A/V synchronization.

Audio recovery transfers ownership of a replacement sink before querying its properties, clears recovery state on initialization failure, retains a failed-release handle for teardown, and restores old ownership if starting the worker fails. Failed/closing sinks invalidate their metrics. JNI audio-queue diagnostic failures no longer trigger AudioTrack rebuilds.

After #565 merged, main was merged into the Moonlight feature branch through sync PR #569. Moonlight now connects its own stream sample/history to the common PerformanceOsd and shared graph renderer, exposes the common performance subpanel and optional globally shared action-bar button with long-press navigation, and avoids covering its controls and right-side panel. No second hardware sampler or media session is created. Integrated Android CI and device UI testing are pending.

Integrated OSD audit: Moonlight's standalone Activity now supplies the handheld and resolved performance composition profiles. Live text/performance panels close on disconnect, and focus no longer targets a removed streaming button. Stale engine samples are rejected using their nanoTime clock; gaps continue aging while a source is frozen and all-null graph history is discarded. The shared renderer's reduced-effects gate therefore applies to Moonlight too.

Follow-up integration audit: render callbacks now publish count and timing atomically into the captured decoder epoch, never into its replacement. HDR transitions suppress timing anchors; the watchdog's terminal failure explicitly selects conservative input for experimental block streams. The graph expiry worker stops when no measurement/history remains instead of ticking on an empty overlay.
