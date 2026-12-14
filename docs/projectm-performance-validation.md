# projectM performance validation

The native runtime is pinned in `gradle/external-versions.properties`. Patches under
`native/ambientprojectm/patches` are reapplied to a clean pinned checkout.
The normal build uses O3/ThinLTO, the driver-keyed bounded shader cache and indexed
warp mesh. `PROJECTM_DIRECT_CLASSIC_COMPOSITE=ON` is now the default after the Mesa
GLES pixel-equivalence test passed on head `fa31c56` (62,437,824 channels;
maximum byte difference 4, mean rounded to 0.00000). Set it to `OFF` to build
the reference fallback if a device-specific rendering issue is found.

## Audio, HDR and shader cache (patches 0008/0009)

- **Stereo PCM.** The native tap, the JNI feed and the Media3 `AudioPcmSink` deliver interleaved
  stereo (`PROJECTM_STEREO`). MilkDrop's XY-scope, spiral and double-line waves and custom waves
  read left and right separately; mono input is duplicated. Surround: front L/R kept, other
  channels shared by both sides.
- **Direct HDR output.** With HDR active, `ProjectMHdrView` creates its window surface as 10-bit
  BT.2020 PQ (RGBA1010102 GLES3 config). projectM renders into a 10-bit FBO through the
  backported `projectm_opengl_render_frame_fbo`; its final composite goes into a separate
  RGB10_A2 target (`projectm_ambient_set_high_precision_composite`) while the feedback buffers
  stay 8-bit, so preset decay is unchanged. One native pass converts sRGB/BT.709 to PQ with a
  max(R,G,B) highlight mask (saturated colours reach the HDR range, hue preserved), the user's
  HDR peak (300–600 nits) and a one-step 10-bit dither. There is no second GL context and no
  SurfaceTexture hop any more. Entering/leaving HDR recreates the view's EGL context. MaxCLL is
  the peak, MaxFALL the SDR reference white. Sustained dropped frames (two 6 s windows >10 %)
  revoke HDR; preset loads and transitions are excluded. Optional "Vivid HDR colours"
  (`projectm_hdr_vivid`, off by default): the BT.709 values are read 70 % as Display-P3
  primaries, so saturated colours leave the SDR gamut while greys stay neutral.
- **Program cache.** Linked programs are persisted in `cacheDir/projectm-programs` (64 MiB,
  keyed by GL vendor/renderer/version and full source, verified on load). The next rotation
  preset is compiled in the background by a 64×36 projectM instance on its own offscreen
  context (`ProjectMShaderPrewarmer`), so the visible switch loads a binary instead of compiling.
- **Adaptive resolution** ignores frame timing during preset loads and soft transitions, because
  a level change resizes projectM's buffers and restarts the visible feedback image.
- The window has no depth/stencil buffer, and a seamless-only `Surface.setFrameRate` hint asks
  for 60 Hz (24 Hz when throttled) without ever forcing an HDMI mode switch.

## Host regression checks

```bash
g++ -std=c++17 -O2 -Wall -Wextra -Werror -pthread \
  -fsanitize=address,undefined -fno-omit-frame-pointer -fno-pie -no-pie \
  native/ambientprojectm/tests/pcm_tap_test.cpp -o /tmp/projectm-pcm-test
/tmp/projectm-pcm-test
bash scripts/test_projectm_classic_composite.sh
bash scripts/test_projectm_target_fbo.sh
```

`test_projectm_target_fbo.sh` renders through the public C API into caller-owned FBOs, checks the
default framebuffer stays untouched and compares the 10-bit composite against the 8-bit picture
(bounded well below the flipped-picture difference) and for sub-8-bit precision. It also runs the
JNI bridge's PQ pass on known colours against a CPU reference (with and without the vivid look)
and renders projectM through `nativeRender` with HDR on and off.

The latter compiles the actual projectM code twice and compares the reference and
direct classic composite outputs on Mesa GLES, including echo orientations, filters,
gamma and multiple viewport shapes. A pass is not proof of driver-specific parity.

## Collect PGO data on a device

1. Set the same NDK used for the final native build. Choose the installed APK ABI
   (not necessarily the first ABI advertised by the device).
2. Build developer-instrumented libraries with
   `PROJECTM_PGO_GENERATE=ON PROJECTM_ABIS=arm64-v8a bash scripts/build_projectm_android.sh`.
   Use the same optimizer, LTO, architecture tuning and composite flags for training
   and subsequent profile use. The generation build intentionally does not publish
   a production cache marker. Package the generated libraries into the debuggable
   projectM audit APK without rebuilding the libraries in ordinary mode.
3. Run the existing playback instrumentation with the `projectmAudio=true` argument
   (MPV and VLC, file and live audio-only playback). After its last successful
   rendering check it writes `cache/projectm-audit.profraw` in the audit package.
4. Pull the raw file and use the exact NDK's llvm-profdata:

   ```bash
   bash scripts/collect_projectm_pgo.sh DEVICE_SERIAL AUDIT_PACKAGE arm64-v8a ./profiles
   ```

5. Build with `PROJECTM_ABIS=arm64-v8a PROJECTM_PGO_DIR=./profiles bash scripts/build_projectm_android.sh`.
   For an all-ABI build provide one matching `<abi>.profdata` for every selected ABI.
   Missing or stale profile data must not silently fall back to a purported PGO build.

## Device comparison

Compare regular and profile-use builds separately from any resolution changes.
Use the same preset sequence, audio, output resolution, mesh and HDR mode.
Measure rendered frame cadence, p95/p99 frame times, CPU load and GPU load where
supported. Repeat on ARM64 Shield and a phone, including pause/resume, preset
switches, shader-heavy presets and HDR routing. Host software rendering timings
must not be treated as Android GPU benchmarks. No device performance claim is
made until such measurements exist.
