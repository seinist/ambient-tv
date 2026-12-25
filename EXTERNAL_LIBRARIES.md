# External libraries and update workflow

Ambient TV keeps external media engines pinned so normal builds are reproducible. The versions displayed under **Settings → About** are generated from the same build inputs.

## Maven / Gradle dependencies (independent of external engines)

```bash
./build.sh deps-check          # read-only: all catalog pins
./build.sh deps-update         # update eligible Maven pins, compile/test, rollback on failure
./build.sh deps-check media3   # check one shared version key
./build.sh deps-update media3  # update Media3 alone
```

Requires Python 3.11+. The updater reads `gradle/libs.versions.toml` (including
inline version pins and plugin markers), checks Google Maven and Maven Central,
and also the Gradle Plugin Portal for plugin markers. New catalog libraries are
discovered automatically. Modules with a shared version must all advertise the
candidate and publish its Maven POM before the pin advances; BOM-managed
dependencies follow their BOM. A POM check is not a full Gradle resolution or ABI test. Ordinary APK builds never
change these pins. No native engine downloads, source pins, assets or Cargo
lockfiles are changed by these commands. Validation may fetch pinned upstream sources and build test outputs; it never publishes an APK.

Stable numeric releases (including Final, GA and RELEASE qualifiers) are the
default; snapshots and unknown qualifiers are ignored. Versions are sorted numerically, including alpha, beta, milestone and
RC stages when explicitly enabled. No downgrades are performed.

```bash
MAVEN_CHANNEL=prerelease ./build.sh deps-check
MEDIA3_CHANNEL=prerelease ./build.sh deps-check media3
MAVEN_ALLOW_MAJOR=1 ./build.sh deps-update okhttp
```

The same options are available with `deps-update` and `build-deps` (`update-deps` is a legacy alias). Media3 stays on the stable
channel unless an explicit prerelease channel is selected. Major-version
upgrades are reported for manual review by default (the date-based Compose BOM
and Chromium release numbering are exempt); libVLC stays on its current major even with the major opt-in. The toolchain, Bouncy Castle, Cronet, JNA and SmartTube pins participate in validated updates.
Missing metadata is reported as UNAVAILABLE rather than guessing a version.
Network/parse errors abort before writing the catalog. Review the diff and run
the build and playback tests after any update.

Third-party source trees, vendored JARs, transitive dependencies, JitPack-only
packages and Monogram's rustls pin are not independently rewritten. The old
`libs-check` / `libs-update` workflow (including its legacy aliases and libVLC
handling) remains available for compatibility. Both libVLC update paths keep
the current major and never downgrade an explicitly selected newer pin.

## Check for external engine updates

The UI uses [AndroidSVG](https://bigbadaboom.github.io/androidsvg/) 1.4 to render
local branding SVGs as vector drawing commands. Its Maven version is pinned in
`gradle/libs.versions.toml`; it is managed by the separate Maven updater, not the native media-engine updater.
Only SVG `currentColor` accents are replaced at runtime; branding PNGs are exports.

```bash
./build.sh libs-check
```

This performs a network check for the managed external components without modifying the project:

- libVLC Android — newest stable Maven release (pre-release/EAP builds are ignored)
- SmartTube — newest stable GitHub release for the displayed baseline. The engine follows the MediaServiceCore and SharedModules pair from the newest published release, including beta, when MediaServiceCore stays the same or moves forward and the compatibility patches apply.
- mpv-android — newest stable GitHub release/commit
- projectM — newest stable GitHub release
- Spotify native core (`SerafiniJose/rusty`, developer opt-in only via `SPOTIFY_NATIVE=1`; disabled in regular builds because Spotify's audio keys no longer work with librespot) — newest stable GitHub release/tag
- Open-SVPFlow — newest published versioned release, or an explicitly named nightly when no stable version exists; always resolved to an exact commit
- Monogram (GPL-3.0-only; included in regular release builds, optional in developer builds) — newest published GitHub release, including pre-releases; the tag commit, the `vendor/mono-rs` submodule commit, and the `rustls-platform-verifier-android` version from that release. Drafts are ignored. Moving the pin does not build the native AAR.

## Apply updates

```bash
./build.sh libs-update
```

This updates `gradle/external-versions.properties` and the libVLC entry in `gradle/libs.versions.toml`. It does **not** silently update anything during an ordinary build.

The next normal build compares the pinned native revision with the marker next to the packaged native libraries and rebuilds mpv, projectM or Spotify when the pin changed. SmartTube is re-fetched/re-patched when its compatible release/submodule pair changed.

`libs-update` does not move the pins of what those engines pull in themselves; review them by hand when mpv-android or projectM moves:

- mpv-android's `download-deps.sh` clones mpv, libplacebo, dav1d and libass from their default branch. `scripts/pin_mpv_deps.sh` moves them (and the freetype2 tag) to `MPV_DEP_*_COMMIT` and fetches the source tarballs of its `depinfo.sh` only with a matching `MPV_DEP_SHA256_<file>`. A new mpv-android release with other tarball versions stops the build until their sums are added.
- The projectM preset and texture packs are checked out at `PROJECTM_PRESETS_*_COMMIT` and `PROJECTM_TEXTURES_COMMIT`.

SVP participates in both commands. To update only SVP (without changing other libraries):

```bash
./build.sh libs-check svp
./build.sh libs-update svp
./build.sh svp                 # build/test the pinned native engine, no APK
```

Monogram participates in both commands as well. To update only that pin:

```bash
./build.sh libs-check monogram
./build.sh libs-update monogram
./build.sh monogram            # build the pinned native AAR, no APK
```

`monogram-check` and `monogram-update` are aliases for the Monogram-only commands. The pin only moves when `scripts/patch_monogram_leave.py` applies to the new release and the patched crate compiles; otherwise the working release stays pinned and the reasons are listed. After it moved, review the UniFFI ABI, auth, streaming and GPL license before distributing. An ordinary APK build does not fetch a newer Monogram release.

`lib-check` / `lib-update` are also accepted aliases. SVP updates require Python 3.11+ and stable Rust via rustup. Updating resolves Cargo dependencies but does not compile a native runtime. It stages all three Rust dependency pins, `Cargo.lock`, the matching Vulkan shader, upstream provenance, and notices together. Download/resolution failures leave the current sources and pins intact; upstream license changes require manual review. Ordinary builds never fetch a newer release automatically.

The next build checks pin/shader/lockfile consistency, runs portable SVP regression tests and rebuilds changed native inputs. Per-ABI `.svp-engine` fingerprints include the engine sources, build scripts, Rust/NDK toolchain and flags; unchanged runtimes are reused. `REBUILD_SVP=1 ./build.sh svp` reruns preparation; `SVP_ABIS=arm64-v8a ./build.sh svp` restricts a standalone build. `SKIP_SVP_NATIVE=1` deliberately bypasses preparation and requires existing packaged libraries. Updating does not alter the Maximum-performance-only runtime gate.

Always review the diff and run playback/login regression tests after an update. Upstream API changes can require a compatibility patch even when the upstream release itself is stable.

## Emulator core updates

Emulator cores have their own updater, independent of the native library
updater and Maven dependency updater:

```bash
./build.sh cores-check
./build.sh cores-update
./build.sh cores-check ppsspp,citra2018
./build.sh cores-update ppsspp
```

With no IDs, all catalog cores are checked. Selecting a variant sharing an
upstream repository and branch (for example VICE) also checks its siblings
to keep their source pins consistent. Incompatible patch candidates remain
pinned. Before writing `cores/cores.json`, `cores-update` also checks the
source patches for selected pins that stay in place, even when there are no
updates. An incompatible retained pin prevents the write. Review the diff
and push to main to trigger incremental signed core builds.
Yabause and YabaSanshiro have separate branch pins. LibretroDroid itself
remains managed by `libs-check libretro` and `libs-update libretro`.

Use `deps-check` / `deps-update` / `build-deps` for Maven dependencies; the previous
`check-deps` / `update-deps` spellings remain aliases. The old
`libs-check cores` / `libs-update cores` spellings also remain aliases for
the dedicated core updater.

## Manual overrides

The existing environment variables still take precedence for one-off testing, including `MPV_ANDROID_REF`, `PROJECTM_REF`, `RUSTY_REF`, `SMARTTUBE_MEDIA_SERVICE_REF` and `SMARTTUBE_SHARED_MODULES_REF`. Those overrides do not rewrite the project pins unless `libs-update` is used.

## LibVLC feature set

The app's VLC 4 build (`scripts/build_vlc_vulkan.sh`) is playback-only. Ambient TV never
streams out, transcodes, casts, discovers servers or opens SMB/NFS/SFTP shares, archives,
DVDs or Blu-rays with VLC: network shares reach every player through the app's own local
HTTP server, and shared links are http(s) only. `scripts/vlc_module_policy.py` holds the
configure switches (`--disable-sout`, `--disable-lua`, `--disable-upnp`,
`--disable-microdns`, `--disable-smb2`, `--disable-dsm`, `--disable-nfs`, `--disable-sftp`,
`--disable-archive`, `--disable-dvdnav`, `--disable-dvdread`, `--disable-bluray`,
`--disable-rist`), which removed 55 of the 333 plugins linked into `libvlc.so` (278 remain, measured in CI) (stream
output and Chromecast, muxers, access outputs, x264/twolame encoders, Lua, discovery,
share/disc/archive access, RIST), together with their contrib libraries. libvlcjni enables some of these features explicitly later on the configure line, so the build also rewrites those `--enable-…` in the staged libvlcjni scripts (`vlc_module_policy.py rewrite`, which prints the resulting configure lines to the build log). Decoders,
demuxers, subtitles, audio and video filters, HTTP adaptive streaming, RTSP/RTP/UDP and
teletext stay. After linking, the build checks every ABI's plugin install tree: it fails if
a removed plugin is still present or if a playback plugin is missing.
`scripts/tests/test_vlc_module_policy.py` also fails if app code starts using a removed
feature. The policy file is part of the VLC source hash, so a change rebuilds VLC in a
fresh tree.

## Android ABIs

App-owned native engines (mpv, projectM, Spotify/Rusty, Open-SVPFlow) are built for:

- `arm64-v8a`, `armeabi-v7a` — Android TV / physical devices
- `x86`, `x86_64` — emulators (and rare x86 Android TV images)

`./build.sh release` packages ABI split APKs plus a universal APK. Use `./build.sh x86_64` (or `x86`) for a single emulator APK. Spotify x86 binaries require a cargo-ndk source build; Rusty upstream prebuilts are ARM-only.

## Games (libretro)

- **LibretroDroid** — the Argosy launcher's fork (GPL-3.0), pinned in `gradle/external-versions.properties` (`LIBRETRODROID_*`), fetched and patched by `scripts/fetch_libretrodroid.sh` (`scripts/patches/libretrodroid`: core options v2, netplay sticks). Moving the pin: change the commit, run the script, check that the patches still apply.
- **librashader Vulkan Slang runtime** — [SnowflakePowered/librashader](https://github.com/SnowflakePowered/librashader) 0.12.1, pinned to `LIBRASHADER_COMMIT` in `gradle/external-versions.properties`. The C header is vendored as build-only source under `scripts/native_libretro_vulkan/`, while `scripts/build_librashader_android.sh` builds a **Vulkan-only** `liblibrashader_capi.so` for each Android ABI and checks 16-KiB ELF alignment. Upstream licenses: MPL-2.0 OR GPL-3.0-only (check the exact distribution and static dependency license obligations before release); the host C++ glue is GPL-3.0-or-later. Rust static dependencies and notices require a third-party attribution audit in production packaging. The runtime is not downloaded as executable code by the app. Regular native shader APKs include the ABI-specific `.so` (ARM64 stripped CI size ~6.7 MB before APK compression); `SKIP_LIBRASHADER_NATIVE=1` makes a GLES-only APK and explicitly excludes leftover `.so` files from packaging. This is **experimental SDR output only**, not tested HDR passthrough.
- **libretro cores** — never bundled. Pinned in `cores/cores.json`, built by `.github/workflows/cores.yml` into a signed `cores-*` release (or loaded from the libretro buildbot, see the core source setting). Update cores with `./build.sh cores-update` (optionally specify core IDs).
- **Libretro pixel-art shaders** — eight authentic filter families from pinned [glsl-shaders](https://github.com/libretro/glsl-shaders) and [slang-shaders](https://github.com/libretro/slang-shaders): ScaleFX, SABR v3, xBR Level 2, xBRZ Freescale, 2xSaL, Super 2xSaI, SuperEagle and ScaleHQ 2x. The GLES sources, file hashes and generator live in `third_party_assets/game_shaders/` and `scripts/import_game_upscalers.py`; the Vulkan subset and its provenance are under `app/src/main/assets/games/slang/upstream/`. Original notices and MIT/GPL license terms are retained. Only the selected shader chain is compiled, with no additional native runtime or automatic download. ScaleFX requires floating-point render targets and bounded multipass support; unsupported configurations retain a safe picture fallback.
- **Apache Commons Compress** (Apache-2.0) with **XZ for Java** (0BSD) for ZIP/7z, **junrar** (UnRAR licence, extraction only) for RAR4 — versions in `gradle/libs.versions.toml`.
