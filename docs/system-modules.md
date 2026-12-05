# Downloadable system libraries

This document records the staged migration from the existing Full APK to a
verified downloadable-module architecture. Production publication remains gated
by the final integration checklist below. Earlier sections describe historical
milestones; they are not claims of current production readiness.

## Scope

Optional: Monogram, SmartTube, Spotify native receiver, MPV, VLC, Moonlight,
LibretroDroid, ProjectM, SVP and shader runtimes/assets.
Keep Media3, Radio Browser, weather, Plex, Jellyfin and Emby in the base.
Retro cores remain separate downloads in both distributions.

Both APK variants must use the existing applicationId and signing identity,
with a coordinated versionCode and explicit update-channel preference.
The Full APK ships compatible embedded engines; Modular omits them.
Do not reset accounts, library databases or preferences when changing variants.
Full prefers a compatible, verified downloaded update at a cold start and
falls back to embedded code when no such update is active. User removal of an
override does not delete the embedded engine. No hot replacement of JNI/JNA.


## Status

In main: stage 1 (signed catalog, store, archive checks, transport), unused.

In PR #686 (draft, not merged): the materializer, binary validation, dependency
resolution, owned DEX class loader and runtime; the availability registry with
`MODULE_PACKAGING` (`full`, the default, or `modular`); the module host; all
eleven engines connected (sections below); the local test path; the release
and publishing workflows; the update channel per packaging. Full builds behave
as before. Nothing has been validated on a device.

## An absent engine shows nothing (owner requirement)

When an engine is not present, nothing of it may appear anywhere: no sidebar
entry, Home row, settings page or switch, search source, player option,
reminder, Companion or backup entry. Only the place where a system is added may
mention it. Every screen asks one question, `SystemModuleAvailability.present()`:
the engine is embedded in the APK, or a downloaded package is selected. An
engine's migration is complete only with a checked list of every place it
becomes visible.

### Spotify receiver: where it becomes visible

All of these depend on `present(SPOTIFY)`; in the Full build that equals the
former `BuildConfig.SPOTIFY_ENABLED`, so nothing changes there.

Directly:
- the list of systems that can be added or shown (`SystemIdentity`)
- the Spotify settings category (`SettingsHub`)
- the credits entry under About (`SettingsScreen`)
- `AppPreferences.spotifyEnabled` (engine present **and** switched on by the user)

Through `AppPreferences.spotifyEnabled`:
- sidebar entry, menu order dialog and start navigation (`SidebarViewModel`, `Sidebar`, `MenuOrderDialog`)
- Home rows (`HomeViewModel`)
- search source and results (`SearchViewModel`)
- settings pages and their state (`SettingsSystemPages`, `SettingsViewModel`, `SettingsUiState`)
- the receiver service at app start and on TV wake (`AmbientTvApplication`, `MainActivity`)
- Companion playback requests (`MainActivity`)
- the local-network permission reason (`LocalNetworkAccess`)

Not yet checked on a device with the engine absent; that needs the Modular build.

### Moonlight core: where it becomes visible

Engine: `libmoonlight-core.so` (one self-contained library), only in builds with
`MOONLIGHT_NATIVE=1`. Reviewed patch `scripts/patches/moonlight/0023` lets the
app choose where Moonlight's JNI bridge loads it from
(`MoonlightNativeLoader`); without a selected package it loads from the APK as
before.

Every screen asks `MoonlightFeature` instead of the build flags:
`nativeAvailable` (backend compiled in and engine present) and `setupAvailable`
(setup shown). In the Full build both equal the former flags.

- "Add system" list and its Settings category (`SystemIdentity`, `SettingsHub`, `SettingsNavigation`)
- sidebar entry, hosts and start destination (`SidebarViewModel`, `MainActivity`)
- Home rows and search (`HomeViewModel`, `SearchViewModel`)
- settings state (`SettingsViewModel`), credits under About (`SettingsScreen`)
- stream start (`MoonlightStreamActivity`, `PlaybackAvailability`)
- wake, reachability and reconnect of paired hosts (`WakeMachines`, `HostConnectivity`, `BrowseReconnects`)
- local-network permission reason (`LocalNetworkAccess`), preloader at app start (`AmbientTvApplication`)
- `AppPreferences` (whether any system is configured)
- network overview and network panel actions (`ConnectivityOverviewSource`, `NetworkPanelActions`)

Paired hosts stay stored while the engine is absent; they are only not shown.

### Vulkan Slang runtime: where it becomes visible

Engine: `liblibrashader_capi.so`, only in builds with `LIBRASHADER_NATIVE=1`.
The shader presets stay in the APK. The game renderer opens the library by
name; `GameShaderRuntime.prepare()` loads a selected package before a game view
is created so that this open finds the package's copy.

`GameShaderRuntime.nativeAvailable` replaces the build flag in the game player
(eight places: native presentation for software and GLES cores, native-only
presets and transfers) and in the credits under About. Absent engine in a
Modular build: the player behaves exactly like a build without the runtime,
which is an existing configuration (`SKIP_LIBRASHADER_NATIVE=1`).

Open: `prepare()` verifies the package on the thread that creates the game
view; and that the renderer's open-by-name picks up a library loaded from the
package folder is the documented linker behaviour but not device-tested.

### MPV: where it becomes visible

Engine: `libmpv.so` and its JNI shim `libambientmpv.so`. FFmpeg and the other
shared libraries stay in the APK (local audio uses FFmpeg too); the package pins
the ones it links against by hash, so it belongs to one APK build. MPV opens the
SVP and audio-tap libraries by name; they stay in the APK as well.

Function was already gated everywhere by `MpvBackendAvailability.isAvailable`
(player selection, fallbacks, audio routing). What was missing for "an absent
engine shows nothing" are the places that name MPV even when it cannot be used.
They now ask `MpvBackendAvailability.shown` (engine on this installation;
always true in the Full build):

- renderer lists: general playback, TVHeadend, image and audio defaults, Live TV
  profiles (two lists) - "MPV" is left out
- a stored choice "mpv" is displayed as the standard player in those lists and
  in the playback overview and saved-profile names (`displayed()`); the stored
  value is not changed, so it applies again once the engine is installed
- the "MPV unavailable" hints (settings and player panel) and the credits entry
- the Vulkan output lines under Device capabilities (`SettingsDeviceCapabilities`)
- the load attempt itself is skipped, so nothing is logged about MPV

Not hidden because unreachable without the engine: everything inside the MPV
player and its settings sections, which only open for the renderer "mpv".

Open: in the Full build the system libraries card in Settings is now always
present, because MPV is part of every build.

### SVP: where it becomes visible

Engine: `libambientsvp.so`. The mpv and VLC adapters open it by name, so one
process must never hold two copies. Therefore, unlike the other engines, SVP is
taken from a package **only by a build that does not embed it** (Modular). The
Full build has no SVP contract: it cannot install or load an SVP package and
always uses the embedded library (test).

- the SVP switch and its section in the image defaults are shown only while the
  engine is present
- playback and the player panel ask `AppPreferences.svpUsable` (switch on **and**
  engine present) in eight places; the settings page keeps reading and writing
  the stored switch, so the choice survives while the engine is absent

Open, device test needed: in a Modular build the adapters find the library only
after `SvpNative` loaded it from the package. The performance profile sets the
SVP gate before playback, which loads it; if an adapter opened the library
earlier, SVP would stay inactive for that playback (no crash, no second copy).

Also fixed here: saving settings no longer stores the Spotify switch as off
while the Spotify engine is absent.

### projectM: where it becomes visible

Engine: `libprojectM-4.so` and its bridge `libambientprojectm.so`. MPV and VLC
hand audio to projectM through a tap they look up only in an already loaded
library (`RTLD_NOLOAD`), so a package and the embedded copy can never both be
active; projectM can therefore also be updated from a package in the Full build.

Function was already gated by `ProjectMAvailability.isAvailable` in every
player. `ProjectMAvailability.shown` (always true in the Full build) now hides
the places that name it:

- visualizer lists: general visualizer setting and the Spotify visualizer
- the projectM preset section of the visualizer settings and its hint
- the Spotify player's visualizer button (skips projectM)
- the "projectM unavailable" hint and the credits entry
- a stored choice "projectm" is displayed as the spectrum (`displayed()`); the
  stored value is not changed

The preset panel and its player-panel entry only appear while projectM renders.

**Presets and textures (about 33 MB) travel with the engine.** The packaging
script puts everything below the APK's `assets/projectm/` into one deterministic
ZIP inside the package (`assets/projectm/pack.zip`); preset names contain
characters a package path may not, so they are never package paths themselves.
A Modular build leaves `assets/projectm/` out of the APK. `ProjectMPresetRepository`
reads through `ProjectMAssetSource`: the APK's assets exactly as before, or the
pack of the loaded engine package. Texture names are checked before they are
written to the app's files. A build that embeds projectM and never downloaded
anything reads its APK assets without loading any library, as before.

### Game engine (LibretroDroid): where it becomes visible

Engine: `liblibretrodroid.so`. Reviewed patch
`scripts/patches/libretrodroid/1002` lets the app choose where LibretroDroid
loads it from (`GameEngine.install()`); without a selected package it loads
from the APK as before. Oboe, libadrenotools and the C++ runtime stay in the
APK and are pinned by hash. The libretro cores and the Slang runtime are opened
by name and remain separate downloads/packages.

`GameEngine.present` (always true in the Full build) is the one question:

- `AppPreferences.rommEnabled` (and with it `isRommConfigured`): RomM in the
  sidebar, Home, search, reconnects - about 45 call sites depend on these two
- `GameLibraryRepository.hasConfiguredFolders()`: the local game library
- settings pages RomM, Games (cores, BIOS, shaders) and Game controls, including
  their search shortcuts
- "Add system": RomM is offered when the engine can be installed and then opens
  the install dialog

Stored RomM sign-in, game folders, saves and downloaded cores are kept while
the engine is absent.

Not hidden: the generic controller page, which other systems use as well.

### FFmpeg: a package other engines link against

Libraries: `libavcodec`, `libavformat`, `libavfilter`, `libavutil`,
`libswresample`, `libswscale`, and where the build produces them `libavdevice`,
`libpostproc`, `libplacebo`. MPV and the APK's local audio library link against
them, so, like SVP, FFmpeg comes from a package **only in a build that does not
embed it** (Modular). The Full build has no FFmpeg contract (test).

How a package may use libraries of another package, without a new catalog
format: an engine package already pins every non-system library it links
against by SHA-256 (`hostNativeSha256`). Until now only the APK could satisfy
such a pin. Now, only when the APK does not contain the library, the selected
and authenticated package of a dependency that the host contract names
(`allowedModuleDependencies`) may satisfy it, if the library inside that
package has exactly the pinned hash. Because the FFmpeg and MPV packages are
cut from the same Full APKs, the hashes match. The same MPV package therefore
works in the Full build (FFmpeg in the APK) and in the Modular build (FFmpeg
package).

The rule is applied at every point that already checked a pin: before a
download (`matchesHost`), at installation (`validateCandidate` /
`validateContract`), before loading (`hostLoadOrder`, name ownership) and at
activation (`requireProvidersActive`: the providing package is loaded,
unchanged and still the selected one). A dependency package is loaded completely
before anything of the dependent package is prepared. APK libraries may never
link into a downloaded package. Unit tests cover the ordering rule.

- Installing MPV installs FFmpeg first; FFmpeg cannot be removed while MPV is
  installed.
- MPV is shown only while FFmpeg is present too.
- Local audio loads FFmpeg from the package before its own library; without it
  `LocalAudioBridge.AVAILABLE` is false and playback uses the platform decoders,
  which is the existing fallback.

Limits: an MPV package stays bound to one exact FFmpeg build (hash), so MPV and
FFmpeg are updated together. Rolling FFmpeg back alone makes MPV refuse to load
until both match again. Not device-tested; the loader extension has not had the
line-by-line security review yet.

### VLC: loader patch (first step)

`native/vlc-aar/jni-patches/host-selected-native-libraries.patch` lets the app
choose where libVLC's Java side loads `libvlc.so` and `libvlcjni.so` from, the
same way as for Moonlight and LibretroDroid. Without a registered loader
nothing changes, including upstream's behaviour of ending the process when the
embedded libraries cannot be loaded. A registered loader that fails throws to
its caller instead.

The patch was written against the load site as found in a 2022 mirror of
libvlcjni, because the pinned revision could not be read from the development
environment. The VLC build applies patches fail-closed, so a mismatch stops the
build with a clear message; the `vlc-ahb-experimental` workflow verifies it.

Only the self-built VLC 4 AAR can carry this patch. With the Maven fallback
libVLC, VLC always stays in the APK.

### VLC: package and central gates (second step)

Engine: `libvlc.so` and `libvlcjni.so`, only with the self-built AAR that
carries the loader hook (`BuildConfig.VLC_HOST_LOADER`, detected from the AAR).
`VlcEngine.install()` registers the loader only when a package can be involved
(Modular build, or something was downloaded before); a Full build that never
downloaded anything keeps libVLC's own loading code untouched.

`VlcEngine.present` (always true in the Full build) is asked by the central
decisions:

- `RendererAvailability.disabledKeys`: explicit renderer choices in every
  player panel and `RendererCapabilityPolicy.effectiveBackend`
- `PlaybackBackendResolver.resolve`: a request for VLC becomes the standard player
- the renderer lists in Settings (the same five lists as MPV) and in the player
  panel; a stored choice "vlc" is displayed as the standard player
- every place that creates libVLC: the playback controller (returns "no
  controller", the existing error path), the Vulkan capability probe and the
  HDR offscreen analysis
- the credits entry

### VLC: automatic fallbacks (third step)

All 97 places that name the renderer "vlc" were read. Most only describe the
*running* player (conditions on the active backend, logging, VLC's own
settings) and are unreachable while VLC cannot start. Several automatic
choices already pass `RendererCapabilityPolicy.effectiveBackend` and are
covered by the central gate: the local audio fallback list, the Live TV
selection and `switchToVlcOrError`. The remaining direct switches now ask
`VlcEngine.present`:

- YouTube: language change (MPV, else VLC, else stay), the two automatic
  switches to VLC after a Media3 problem
- MPV player: decoder stall falls back the normal way instead of to VLC
- Dolby Vision AV1 fallback chain (`nextDolbyVisionAv1Backend`)
- audio routing: PCM fallback to VLC when Media3 cannot decode
- `PlayerViewModel.switchPlaybackBackend` (same early return as for MPV)
- Live TV: a stored VLC choice is reported as "unavailable", not as Dolby Vision
- YouTube stream relay warm-up

With VLC absent, MPV takes over the two roles VLC has as compatibility player:
after a Media3 failure under "Auto" (`switchToVlcOrError`, with its own notice)
and for PCM audio Media3 cannot decode. The Full build always uses VLC there,
as before. Where neither MPV nor the standard player can play a stream, the
normal playback error appears.

### YouTube engine (J2V8): where it becomes visible

Engine: `libj2v8.so`, the JavaScript runtime SmartTube needs to open any stream
(about 30 MB per ABI at the current pin; no dependencies beyond the system).
SmartTube's own code stays in the APK. `scripts/patch_smarttube_compat.py`
adds the loader hook to J2V8's `LibraryLoader` (verified against the pinned
SharedModules revision); Gradle detects it (`J2V8_HOST_LOADER`) and only then
lets a Modular build leave the library out. Upstream J2V8 names itself
`libj2v8-android-<abi>.so`; the contract allows exactly that SONAME for
`libj2v8.so` (nothing links against it), every other package library must carry
its own file name. Upstream's x86_64 build is 4 KiB aligned: on x86_64 it loads
on 4 KiB-page devices only, as the embedded copy does.

`YouTubeEngineModule.present` is false only where the build expects the engine
as a download and none is installed; every other build answers true, including
builds made without the SmartTube sources, whose YouTube pages were visible
before as well (the unit tests caught an earlier version that hid them):

- `AppPreferences.youtubeEnabled` (76 call sites: sidebar, Home, search,
  player entry points, Lounge receiver) and `trailersEnabled` (35 call sites;
  trailers play through the YouTube engine)
- settings pages YouTube and Trailers, the credits entry
- "Add system": YouTube and Trailers are offered when the engine can be
  installed and then open the install dialog

Stored sign-in and settings are kept while the engine is absent.

### Telegram engine (Monogram): where it becomes visible

Engine: `libmonogram_mtproto.so` (Rust MTProto core), only in builds with
`MONOGRAM_NATIVE=1`. Monogram's Kotlin binding and JNA's own library stay in the
APK, so no program code is loaded from a download. Monogram opens the library
twice: through its generated binding and through `System.loadLibrary`.
`scripts/patch_monogram_leave.py` adds one host hook that runs before both (the
three anchors were checked against the pinned source); `TelegramEngineLoader`
loads the selected package and points the binding at exactly that file.

`TelegramEngine.available` (compiled in **and** engine present) replaces all 17
direct reads of `BuildConfig.MONOGRAM_NATIVE`: sidebar and handheld navigation,
start destination, search, the settings page and its shortcuts, "Add system",
the credits and the repository's own availability. Equal to the build flag in
the Full build (test).

The patch changes the Monogram source patch set, so the Monogram AAR has to be
rebuilt once (`./build.sh monogram`); Gradle already refuses a stale one.

## Interface numbers instead of source fingerprints

A package is bound to the app by a small number per engine, not by a hash of
source files. The app keeps one number per engine (`SystemModuleHost`, e.g.
`SPOTIFY_INTERFACE`), every signed package entry states the number it was built
for (`hostInterface`), and a package is loaded only when both are equal. The
number is raised by hand, and only when the interface between the app and the
engine changes: JNI functions or signatures, exported symbols of the native
adapter, the expected asset layout. An engine update that keeps the interface
keeps the number and works with every app of that interface; an app or a
package from the other side of an interface change is rejected in both
directions. This replaces the draft's `hostBindingSha256`, which changed with
any edit to the bridge sources.

## Signed catalog v1 (initial implementation)

Release tags: modules-*. Each release includes manifest.json and manifest.json.sig
(ECDSA P-256/SHA-256 DER over the exact manifest bytes). Only the pinned host
trust key may authenticate a release. Asset names are
module--abi--profile.zip. Each signed entry binds the module, ABI, profile,
monotonic module version, exact host API, minimum Android SDK, asset byte count
and lowercase SHA-256, with optional exact module dependency versions. Supported profiles: baseline, optimized, optimized-a57.
Cortex-A57 applies only to ARM64 and is explicitly selected; architecture-neutral
packages use baseline only. Resolve the actual process ABI, not hardware ABI.
An authenticated missing candidate permits fallback; invalid signatures do not.
A persistent high-water version prevents unsolicited downgrade; rollback requires
explicit user selection of a previously verified compatible version.

SystemModuleChannel implements the signed catalog and selection contract;
the trust key is passed by the caller, which must pin it. SystemModuleTransport fetches a named release from fixed GitHub HTTPS origins;
SystemModuleStore stages the verified ZIP and its signed catalog, checks bounded
archive entries, persists a monotonic version floor and atomically replaces the
selection pointer. Rollback re-authenticates the previous archive. Removal clears
the selection but preserves the version floor. SystemModuleMaterializer extracts
verified packages into new private trees and validates each binary before the
SystemModuleRuntime activates a host-approved entrypoint. The caller must supply
the pinned key, process ABI, host API, and module contracts. The first production paths now consult the loader; release discovery and
process-lease garbage collection are implemented for the migrated modules.

## Building engine packages

`scripts/package_system_modules.py` cuts an engine package out of the matching
Full APKs, one ZIP per ABI, and writes the catalog (`manifest.json`) with the
app's interface number for that engine. It refuses libraries the engine is not
allowed to link against, and pins the APK-owned libraries it uses by hash. It
never signs; signing the catalog is a separate step.

Locally: `ENGINE_PACKAGES=1 ./build.sh release` (or `release-arm`) builds the
Full APKs as before and then writes the packages for the ABIs it built to
`dist/engines/<engine>/`. Without `ENGINE_PACKAGES=1` nothing changes. The
Spotify receiver is only part of a build with `SPOTIFY_NATIVE=1`.

## The Modular build

`MODULE_PACKAGING=modular` leaves the engines listed in `externalModules`
(`app/build.gradle.kts`) out of the APK. An engine is listed there only when
its migration is complete; so far that is the Spotify receiver. Every other
engine stays in the APK in both builds. `BuildConfig.EXTERNAL_MODULES` carries
the list; `SystemModuleAvailability.external()` and `bundled()` read it.

`./build.sh release-modular` (or `release-modular-arm`; for one ABI only
`release-modular-arm64`, `-armv7`, `-x86`, `-x86_64`, the last being the quick
build for an emulator on a PC) runs both builds with one version: the unchanged Full APKs into `dist/`, the engine packages cut out
of them into `dist/engines/`, then the Modular APKs into `dist/modular/`.

Still open:
- The release workflow does not build Modular APKs yet.
- The app update channel does not distinguish Modular from Full yet.

"Add system" (first-run setup and Settings) lists a system whose engine is
absent when this build can install it (`SystemModuleHost.offered()`). Choosing
it opens the engine's install dialog; after the installation and an app restart
the system is set up as usual. In the Full build `offered()` is always false.

## Local test installation

A package must be signed, and the release key's private half is not on a
developer machine. For local testing, `./build.sh release-modular` therefore:

1. creates a test key once in `keystore/engine-local-signing.pem` (git-ignored),
2. signs the catalogs in `dist/engines/` with it,
3. builds the Modular APK with that key as its only accepted engine key
   (`MODULES_LOCAL_PUBLIC_KEY`, refused by Gradle in CI and in Full builds).

Such an APK installs from a folder on the device instead of downloading:
`adb push dist/engines/. /sdcard/Android/data/com.ambient.tv/files/engines/`,
then Settings › System libraries › install, then restart the app. Every check
of a download applies unchanged (signature, hash, size, version floor,
interface number, candidate validation); only the source and the key differ.
A local test APK cannot install published packages, and a released APK never
contains a local key or the folder source's button behaviour.

At app start a Modular build reads which packages are selected, so an installed
engine is visible from the first frame. The Full build skips this.

Not tested on a device yet.

## Publishing

1. "Build release" with `engine_packages` ticked: besides the Full APKs it cuts
   every engine the build contains into packages (`dist/engines/`), with the
   licence notices of exactly the sources it built. With `modular` ticked it also
   builds the Modular APKs (`dist/modular/`, see "App updates").
2. `.github/workflows/system-modules.yml` (manual, main only, with the reviewed
   box ticked) takes the Full APKs of that run of the same commit, cuts the
   chosen engine's packages for all four ABIs, builds them twice to prove they
   are reproducible, takes the licence notices from that run's package, signs the
   catalog with `CORES_SIGNING_KEY` and publishes `modules-<engine>-v<run id>`.
   The app finds releases by that tag prefix. All eleven engines can be chosen.

A package pins the APK libraries it links against by hash, so it belongs to the
Full/Modular APKs of that build. MPV pins FFmpeg's libraries: a Modular build
needs the ffmpeg package of the same run. An engine can only be published from a run that
contains it: Moonlight needs `moonlight_native`; the Spotify receiver needs
`SPOTIFY_NATIVE=1`, which the release workflow does not offer yet. Publish engines before a release that
offers Modular APKs, otherwise those APKs start without engines.

Not run yet: the workflows can only be started once they are on main.

## App updates

A Modular installation must never update to a Full APK or the other way round.
Each kind has its own manifest asset in a release: `update.json` (Full, as
before) and `update-modular.json`, whose manifest says `"packaging": "modular"`.
The app reads only the asset of its own packaging and refuses a manifest of the
other kind (`UpdateManifest.kt`). Modular APKs are named
`ambient-tv-<abi>-modular-<version>.apk`. `./build.sh release-modular-apks`
builds only them (release key, no local key); the release workflow runs it when
`modular` is ticked.

## CI check of a real Modular build

The `modular-build` job in PR checks builds the Full and the Modular release APK for arm64 in two
separate Gradle runs, as the release does, with LibretroDroid, projectM and SVP. With the
release's own packaging code it cuts every engine the Full APK contains into a package and
checks (`scripts/check_modular_build.py`): an external engine leaves no library or data in the
Modular APK; every library a package pins by hash is in the Modular APK with exactly that hash
(or in another external package); embedded engines and all other libraries are identical in
both APKs; every package library passes the app's ELF load rules. It runs when build files, native sources, the packaging scripts or the module code
change. MPV, FFmpeg, VLC, Moonlight and the Spotify receiver are not built there.

`.github/workflows/modular-distribution.yml` is the complete test run for PR #686: the whole
`./build.sh release-modular` path for all four ABIs with every engine built from source (one run
with the release engines and Moonlight, one with the Spotify receiver and Telegram), a
disposable APK signature and the same check for each ABI. It publishes nothing; its APKs and
unsigned package catalogs stay workflow artifacts for 14 days.

## Security review of the loading path (2026-12-04)

Reviewed line by line: `SystemModuleChannel`, `SystemModuleStore`,
`SystemModuleArchive`, `SystemModuleMaterializer`, `SystemModuleBinary`,
`SystemModuleRuntime`, `SystemModuleHost`, `SystemModuleTransport`,
`SystemModuleLocalSource`, and the publishing workflow.

What holds:
- Trust comes only from the pinned key (`MODULES_PUBLIC_KEY`). The catalog is
  verified before it is parsed; tag, schema, ABI, profile, size, SHA-256,
  interface number and dependencies are validated; the version floor prevents
  automatic downgrades. URLs come from fixed origins only; redirects may not
  leave GitHub's release hosts; transfer encodings and sizes are bounded.
- An archive is copied into private storage while it is hashed, so what is
  checked is what is used. The ZIP is parsed by hand before `ZipFile` sees it:
  no ZIP64, no comments, no gaps or overlaps, only regular files, ASCII names
  confined to four roots, case-insensitively unique, every byte CRC-checked
  and bounded against decompression bombs.
- Materialization writes each file read-only into a fresh private directory,
  re-verifies the archive afterwards, and re-hashes every file and the exact
  directory tree (no links, no extra paths) right before loading.
- ELF checks: matching machine and class, no interpreter, no executable stack,
  no writable+executable segments, LOAD alignment of at least the device's page
  size (what an embedded copy needs as well), no RPATH/RUNPATH or
  text relocations, dependency names bounded and validated. A package may only
  link against its own libraries, the public NDK libraries and APK libraries
  pinned by hash; it cannot replace an APK library unless the contract names it.
- Activation is serialized, never falls back to the embedded copy once native
  code of a package may have run, and never swaps an engine in a running process.

Findings and how they were handled:
- Publishing offered only three engines and fetched licence notices from
  upstream: now all eleven, with notices from the release run's own build tree.
- Updates did not distinguish Modular from Full: fixed ("App updates").
- New screens from main named Moonlight and MPV directly: they now ask the
  availability gates (network overview and panel, device capabilities).
- Cores and engine catalogs share one signing key. They cannot be confused
  (different schema, `modules-` tag inside the signed bytes); a separate key
  would add domain separation and is a possible later step.
- Local test builds read packages from `Android/data/…/files/engines`, which a
  legacy app on Android 10 could write to. Harmless: catalog signature and
  archive hash are checked after the copy into private storage. Local test
  builds are refused in CI and in Full builds.
- First use of an engine verifies and extracts its package on the calling
  thread, which can be the main thread (VLC, the shader runtime). For tens of MB
  this can stall the UI for a moment. The `modules` log now records the time and
  the thread of every package load; a device log decides whether a background
  warm-up is needed.

Found by the complete Modular test run (`modular-distribution.yml`), all fixed:
- `build.sh` still expected SmartTube patchset `live-v115` after the J2V8 commit
  raised it to `live-v116`: every release build stopped.
- The Telegram engine loader did not compile (only built with `MONOGRAM_NATIVE=1`).
- The Slang runtime links the APK's `libc++_shared.so`; neither the packaging
  script nor the app's contract allowed it.
- The app refused J2V8's per-ABI SONAME and required 16 KiB alignment even on
  4 KiB-page devices, so the YouTube engine package would never have loaded
  outside arm64. The CI check now applies the app's ELF rules to every package
  library, so such a package fails in CI instead of on a device.

## Diagnostics

With the diagnostic log switched on (Settings > Diagnostics), lines tagged
`modules` show: at app start what this build expects (`packaging`, which key,
which engines are external and installable) and per engine whether it is in the
APK, which version is installed and whether it counts as present; on first use
of an engine whether a package was loaded or why it failed; and the result of
every install, removal or rollback started in Settings. A Full build with
nothing downloaded writes none of these lines.
