# Monogram MTProto integration (GPL-3.0-only)

Ambient TV uses the name and icon **Monogram** for its Telegram-backed media
system. The app's stable internal `telegram` key is retained for preference and
Home-row migrations.

**Unofficial client, uses the Telegram API.** The same plain notice is shown at
the top of the Monogram account card in Settings (and so in the first-run
setup, which opens that page), before API credentials or sign-in.

The Monogram build is **GPL-3.0-only**. Its corresponding source is this
repository plus the pinned upstream release (`MONOGRAM_VERSION`, with
`MONOGRAM_REF` and `MONOGRAM_MONO_RS_REF` in `gradle/external-versions.properties`) with the
changes from `scripts/patch_monogram_leave.py`.

## What is built

Only upstream `monogram-android/monogram:native/mtproto` is compiled.
The build invokes `./gradlew :native:mtproto:assembleRelease` in an independent
checkout of a pinned upstream **release tag**. It never builds or packages Monogram's
`:app`, `core:ui`, `core:database`, `feature:auth`, `feature:chats`,
`feature:dialog`, `feature:folders`, `feature:profile`, `feature:settings`,
`network:bridge`, `network:http` or `native:markup` modules.

The pinned upstream native Rust crate depends on mono-rs and also originally
includes tlottie/TGS sticker rendering, VPX video-sticker decoding, native
waveform generation, an OpenH264 picker decoder and a separate Rust QR codec. Ambient TV does not call
these features: the reproducible source patch in
`scripts/patch_monogram_leave.py` removes their Rust modules, UniFFI exports,
Kotlin facades and `tlottie`/`rxing`/`flate2`/`openh264` dependency declarations
**before compilation**. The native builder no longer checks out tlottie.
The actual MTProto `mono-rs` transport, auth, session, chat metadata and
media fetching remain intact; broader mono-rs functionality cannot all be
safely removed without independent, reviewed upstream feature work. The
upstream Rust release uses `opt-level="z"`. Ambient TV selects a portable
speed-oriented `opt-level=2` by default (compare `MONOGRAM_OPT_LEVEL=3` or
`z`), retaining full LTO, one codegen unit, stripping and `panic="abort"`.
R8 also shrinks Kotlin/Java code in release APKs.
The saved native bytes from this trim must be confirmed by a passing four-ABI
CI rebuild and compared with the previously recorded raw ELF figures.

Unused UniFFI exports are removed as well. Upstream 0.6.0 exports 200 Rust functions
(sending, uploads, polls, reactions, passkeys, proxy, folders, drafts, push
decryption and more); Ambient TV calls 52 of them. Every exported FFI symbol is
a link root, so LTO keeps its whole call graph, and the AAR's R8 rule keeps the
generated Kotlin bindings in full. The patch keeps `#[uniffi::export]` only for
the functions in `AMBIENT_UNIFFI_EXPORTS`; the others stay ordinary Rust
functions and their code is dropped at link time. Facade methods of
`MtprotoNativeUniFfi` that would need one of them throw
`UnsupportedOperationException`; Ambient TV calls none of them
(`AMBIENT_FACADE_METHODS`). The behaviour of every function Ambient TV calls is
unchanged. The step fails closed: the build stops if a kept export disappears
upstream, if a kept facade method would need an unexported function, or if any
upstream Kotlin source still calls one. New upstream exports are not exported
until they are added to the list. `scripts/tests/test_monogram_export_trim.py`
checks that both lists match the adapter's calls, so a new call has to extend
them instead of failing at runtime.

The same step then computes which DTOs the kept exports still reach (their
signatures and, transitively, the fields of those records) and drops the
`#[uniffi::remote]` declarations of the rest, 48 of 72 for the pinned 0.6.0, as
well as the callback interface no kept export accepts. The Rust types stay;
unexported functions still use them. Their FFI converters and generated Kotlin
classes go, which matters because the AAR's R8 rule keeps every
`uniffi.monogram_mtproto` class. Facade members that name one of these DTOs
(55 interface members, with their stub and UniFFI overrides) are removed; the
build stops if Ambient TV calls one, and if any upstream Kotlin source still
names such a DTO.

A host x86_64 comparison build of the earlier 0.5.0 crate (same LTO profile,
`opt-level=2`, stripped) measured 10.31 MB before and 6.81 MB after
(3.92/2.80 MB gzip). The generated Kotlin bindings shrink from 10,588 to 4,729
lines. Android per-ABI figures come from the CI size report.

The adapter lives under `app/src/monogram/java` and is included when
`MONOGRAM_NATIVE=1`. `./build.sh release` sets that flag for all four ABIs.
Debug and single-ABI builds leave it unset, so they contain neither the AAR,
its JNA/Rustls dependencies nor the Kotlin adapter. Each ABI APK ships only its
matching native library. For x86, the build explicitly compiles `i686-linux-android`;
if the native Rust crate cannot target it, the build must **fail** rather
than silently ship an unusable x86 APK.

## Reproducible build

Install Android SDK platforms 37.1 (app) and 37.0 (library modules),
NDK, JDK 17, Rust >= 1.98 and `cargo-ndk`.
**Builds require no Telegram application credentials**, and there are no
`MONOGRAM_API_ID`/`MONOGRAM_API_HASH` BuildConfig constants.

After installing a Monogram-enabled APK, open **Settings → Systems → Monogram**,
enter your own **API ID** and **API hash** (obtained at
https://my.telegram.org/apps), then select **Save API credentials**. Both
values are written atomically to the encrypted, private TokenStore
(`@EncryptedPrefs`). They are never included in source code or APK bytecode.
The hash field is masked; it is an application key, not a session token.
QR/phone/2FA login remains disabled until both fields are valid.

Application credentials can be edited only while signed out and with no
authentication in progress. Saving an update destroys the old unsigned native
client, discards stale local session files and starts a new application context.
User session credentials are kept separately under `noBackupFilesDir`
(app-private, excluded from Android backups). Ambient TV adds no extra
encryption layer to this session file; its protection is the Android app
sandbox. Phone codes, QR tokens and 2FA passwords are not persisted by
Ambient TV.

## Local data and sign-out

- Thumbnails, opened photos and streamed media chunks are cached **unencrypted**
  in the app-private `cacheDir/monogram` (sandboxed, never backed up, size-bounded,
  may be cleared by Android). In-flight `part-*.bin` downloads are never trimmed.
- Resume positions for reopening a post are kept **in memory only** and dropped on
  sign-out, account change and leaving a channel.
- **Sign out** first asks Telegram to end the session. Afterwards, and also when
  Telegram cannot confirm the logout (for example offline), this device deletes the
  native session file, the account id and the complete Monogram media cache. In the
  offline case the session may still be listed under Telegram › Settings › Devices
  until it is ended there; the app says so.

**Migration:** Builds that previously relied on `telegram.properties` or
`-PMONOGRAM_API_ID` now require entering the credentials in Monogram Settings.

```sh
./build.sh monogram                     # build the pinned native AAR, all Android ABIs
MONOGRAM_ABIS="arm64-v8a" ./build.sh monogram  # narrow standalone native build
./build.sh release                       # four ABI APKs, Monogram included
MONOGRAM_NATIVE=0 ./build.sh release     # four ABI APKs without Monogram
MONOGRAM_NATIVE=1 ./build.sh arm64       # one ABI APK with Monogram
./build.sh libs-check                   # includes the Monogram release pin
./build.sh libs-update                  # moves the Monogram pin with the other libraries
./build.sh libs-check monogram          # compare only the Monogram pin
./build.sh libs-update monogram         # move only the Monogram pin
./build.sh monogram-check               # alias of libs-check monogram
./build.sh monogram-update              # alias of libs-update monogram
```

### Release pin

Monogram is pinned to an upstream GitHub **release**, not to a branch head or
an arbitrary commit. Upstream publishes every release as a *pre-release*
(there is no non-pre-release yet), so pre-releases are accepted; drafts are not.

| Key | Value | Meaning |
|---|---|---|
| `MONOGRAM_VERSION` | `0.6.0` | Upstream release tag (pre-release; the tag has no `v` prefix) |
| `MONOGRAM_REF` | `d8f2c2d6a2c6cd800548bfed5c9787d56b5047c4` | Commit the tag pointed to when reviewed |
| `MONOGRAM_MONO_RS_REF` | `461c55098a33e6ec9462a9dc9f093fb58d5fa7f7` | `vendor/mono-rs` submodule commit at that tag |

`scripts/build_monogram_native.sh` fetches only the tag, and fails if the tag
no longer points to `MONOGRAM_REF` or the submodule is not at
`MONOGRAM_MONO_RS_REF`. The AAR stamp records `version=`, `ref=`, `abis=`, `patch=`,
`builder=`, `build_config=` and `opt_level=`; stale builds are rejected.
The build configuration includes the Rust compiler and effective Rust flags.
Do not globally enable optional CPU instructions on portable ABI builds.
`./build.sh libs-check` asks the GitHub releases API for the newest published
release (pre-releases included) and prints its tag, commit, mono-rs commit and
rustls version together with the other managed libraries. `./build.sh libs-update`
writes that pin. `monogram-check` and `monogram-update` do the same for Monogram
only.

Before it writes the pin, the updater applies `scripts/patch_monogram_leave.py` to a
throwaway checkout of the new release and runs `cargo check` on the result. If either
fails, the working release stays pinned and every place that no longer fits is listed.
This does not cover the Kotlin adapter: a changed DTO only shows when the app is built.

The patch script is written to survive upstream releases. New functions are appended
rather than anchored, unused modules, crates and exports are found by name, and edits
inside upstream functions ignore line breaks and trailing commas. Speed-only edits
(preferring a warm media lane, promotion in the download queue) are skipped with a
warning when they no longer fit; all other mismatches stop the build.

Release 0.6.0 has its own in-place AES-IGE, allocation-free KDF, per-connection receive
buffer, socket detach after a finished request and batch streaming without retained
payloads, so the Ambient TV versions of these were removed. `getHistoryPage` returns a
page object since 0.6.0. `scripts/build_monogram_native.sh`
force-resets the mono-rs submodule, because the previous build's patched files
otherwise block switching it to a new pinned commit.

External pins are in `gradle/external-versions.properties`. `./build.sh libs-check`
and `./build.sh libs-update` include the Monogram release pin with the other
managed libraries. An ordinary APK build still does not fetch a newer release.
The UniFFI ABI, MTProto models and licensing must be rechecked on every pin
update, and the native AAR rebuilt with `./build.sh monogram`. Generated AARs,
upstream source and credentials are git-ignored.
The assembly script merges per-ABI AARs only if their non-native Java resources
are identical.

## Size budget and release APK measurement

The native CI workflow builds all four ABIs, records the **raw MTProto ELF**
and compressed AAR size per ABI, checks ELF page alignment, exercises the
patched Rust range/crypto tests and compiles the opt-in Android adapter. A raw ELF budget alone
does **not** show that the final APK fits: Android can store native libraries
uncompressed, and Monogram also needs UniFFI, JNA and Rustls dependencies.

To measure the **actual extra bytes per ABI**, use the full normal release build
with the required existing Ambient TV engines (SmartTube, VLC/MPV,
projectM and SVP) available:

```sh
./build.sh monogram-size arm64      # baseline release vs Monogram release
./build.sh monogram-size armv7
./build.sh monogram-size x86
./build.sh monogram-size x86_64
./build.sh monogram-size all        # all four comparisons, sequential
```

Each benchmark builds the **same source and versionCode**, first with
`MONOGRAM_NATIVE=0` and then `MONOGRAM_NATIVE=1`, using the same single ABI,
release minification, R8 and packaging options. The normal build infrastructure
prepares/reuses its native engines; `CI=1` prevents a versionCode bump between
the pair. The check fails if the added APK bytes exceed **15,000,000 bytes**
(15 MB, decimal), if the architecture mismatches or if the baseline already
contains Monogram. Report files are written to
`dist/monogram-size-<abi>.md` and `dist/monogram-size-<abi>.json`.

The report shows total APK byte delta (the **actual budget gate**), native
library ZIP contribution, DEX, resources and largest increased entries.
Compressed AAR/ELF figures must **never** be described as an APK-size result.
An opt-in APK requires the same GPL source/distribution review regardless of
the size budget.

## Account setup and sign-in (Android TV / phone)

The in-app Monogram account section follows the **Settings → Media sources
& accounts** workflow: application credentials, the current account
status, then the available sign-in actions in a single settings card.

1. Create an application at https://my.telegram.org/apps, then open
   **Settings → Media sources & accounts → Monogram** in a Monogram-enabled APK.
   Use the **Open Telegram API applications** action: on Android TV it shows a
   QR to the dashboard; on the phone it opens the browser.
2. Enter **API ID** and **API hash**, select **Save API credentials**, then
   enable Monogram. The status becomes **Not signed in to Telegram** until a
   user account is authorized.
3. **TV QR method:** Select **Sign in with QR code**. Telegram on a separate,
   already signed-in phone scans the QR through **Settings → Devices**. The
   QR contains `tg://login?token=...`, **not** a web callback.
   Closing the dialog does not sign into Telegram; the account status reflects
   actual native authorization.
4. **Phone/code method (also on TV):** Enter an international phone number,
   request a code, confirm the code and enter the optional two-step verification
   password. A phone uses this method because it cannot scan its own screen.
5. The **Connected account** status confirms native authorization. From here
   the user can browse six tabs/Home rows: Recent media, Channels, Videos,
   YouTube links, Music & audio and Photos. **Sign out** revokes access to
   account-private media and cache. The API ID/hash can only be changed after
   sign-out.

The UI keeps input errors visible and never stores phone verification codes,
QR tokens or 2FA passwords in preferences or backups.

## Minimal channel leave patch

The pinned upstream Monogram MTProto interface provides joinChat but no
`channels.leaveChannel`. The opt-in build therefore applies the versioned,
idempotent `scripts/patch_monogram_leave.py` to the pinned GPL module and
its pinned mono-rs submodule. Only the standard Telegram channels.leaveChannel
RPC plus a small Rust/UniFFI/Kotlin bridge are added: no extra UI, databases,
or Monogram feature modules are compiled.

The AAR stamp includes this patch's SHA-256 checksum. A patch change cannot
silently reuse old MTProto binaries. Distributions must include these GPL
patches and corresponding source. Release acceptance covers join, leave, reconnect, account cache
invalidation and all four ABIs on representative devices.

### Filtered global search

The same script exports `search_global_filtered` to Kotlin: Telegram's
`messages.searchGlobal` with a media filter (videos, music, URLs) and
`broadcasts_only`. Since 0.5.0 upstream mono-rs has its own media-filtered
`search_global_filtered` (with a folder, but no channels-only scope), so the patch
adds `search_global_channels` in mono-rs on top of upstream's request builder and
routes the UniFFI export through it; the Kotlin signature is unchanged. The Videos, YouTube and Music categories load
one global page per request instead of one `messages.search` per channel, which
ran into FLOOD_WAIT on a first load without cache. If Telegram rejects the empty
query with a filter, the app falls back to the per-channel search.

### Modification notices (GPL-3.0 section 5a)

The patch script writes a dated notice at the top of every upstream file it
changes, for example:

```
// Modified by Ambient TV, 2026-11-01: added leave_chat (Telegram channels.leaveChannel).
// Changed by scripts/patch_monogram_leave.py; distributed under GPL-3.0-only.
```

The notice is added once (re-running the script changes nothing) and also to
files patched by an earlier version of the script. The date is fixed in the
script, not taken from the build, so builds stay reproducible; update it with
the description when the patch changes. Three unused upstream Kotlin facades are
removed instead of modified: `LottieNative.kt`, `PickerH264.kt`
and `VpxNative.kt` in `native/mtproto`. Changing the script changes its SHA-256 in
the AAR stamp, so the Monogram AAR must be rebuilt (`./build.sh monogram`);
normal builds and unit tests do not use the AAR.

## Settings backups and migration

The ordinary Ambient TV settings backup includes Monogram activation, visible
submenus/TV chips, Home-row definitions, system names, sidebar order and
section view-mode preferences (including `ROWS`, `GRID`, `LIST` and `INFO_LIST`).
It does **not** include the Telegram application API ID/hash.

Select **Export with credentials** and enter a backup passphrase to include the
**application API ID and hash**. The exported file is encrypted with
`BackupEncryption`; imported values are validated and stored in the encrypted
`TokenStore` on the receiving device. Older backups and backups without
credentials leave a device's configured Monogram API identity untouched. To
avoid breaking a live native MTProto client, an incoming identity that differs
from already configured credentials is rejected before settings are modified.
Sign out and set matching API credentials in Monogram settings first.

**User account login state is never portable.** Native authorization, phone/QR
codes, 2FA material, private messages, original media and cached thumbnails are
not exported, including with credentials. A restored installation needs a new
Telegram sign-in. Companion transfers follow the same secret classification:
API credentials move only with an explicit credentials transfer and can be
adopted only on a device without an existing application identity.

## Distribution / legal considerations

Monogram's native module and its original logo artwork are GPL-3.0-only.
The logo artwork lives in `app/src/monogram/res` and is packaged in
`./build.sh release` and other `MONOGRAM_NATIVE=1` builds. Debug and single-ABI
builds use a separate CC0 icon from `app/src/plain/res` and show no
Monogram/Telegram UI at all.
An optional compile-time flag, separate source directory or independent
dependency build **does not** waive the GPL. If distributing a Monogram-enabled
Ambient TV binary, review GPL-3.0-compatible distribution of the combined
program, retain copyright notices and licenses, and provide corresponding
source including build instructions, patches and source/pins for mono-rs.
Also review Telegram's API Terms of Service. The plain build stays separate.

This source integration does not in itself establish successful compilation
of the optional Rust/UniFFI path, full Android device playback, ABI size or
licensing approval. Before release: build arm64/armv7/x86/x86_64; instrument
QR, code, 2FA, logout, session restore and media seeking; inspect ABI APK
size with `apkanalyzer`; test background playback and session/cache cleanup.


## Native streaming performance

Ambient TV's versioned source patch adds a bounded 512 KiB in-memory origin
range sink to mono-rs, preserving existing authentication, file-reference
refresh, migration, flood handling, cancellation and session-lease publication.
Inline responses retain the bounded file fallback. Streaming ranges request
origin data instead of starting the whole-file CDN receiver; ordinary full
downloads retain upstream CDN behavior. The UniFFI
byte-array export avoids a native payload write and Kotlin payload re-read;
the app can persist a single atomic cache copy. The dedicated Android JNI path returns the final JVM byte array directly,
avoiding the intermediate UniFFI RustBuffer/JNA lifting. Media3 and the
loopback transport already consume byte arrays; introducing a DirectByteBuffer
would add a conversion copy here. UniFFI remains a missing-symbol fallback. No global CPU-feature assumptions are added.

A sequential read grows a bounded prefetch window from one to three parts;
a discontinuous seek discards it and cancels native request controls when
the final waiter leaves. Four concurrent part RPCs are allowed across players.
Identical part requests are coalesced by account generation and offset. Preview and individual streaming ranges
use single wire requests per lane, while known large complete user downloads
may pipeline up to four parts. The chunk cache tracks LRU order incrementally.
The chunk hot cache retains 4–24 parts depending on heap class (4 parts on low-RAM devices), cleared on account generation changes. The encrypted metadata snapshot retains a bounded
in-memory parsed cache and skips unchanged snapshot writes.
The pinned aes 0.9.3, sha1 0.11.0 and sha2 0.11.1 depend on cpufeatures
0.3.1; preserve their safe CPU dispatch rather than forcing AES/SHA/AVX on
all devices. Authentication and constant-time comparisons are upstream's, unchanged.

Benchmark on Shield and a phone: first frame, random and forward seek latency,
sustained 1080p/4K throughput, concurrent thumbnail load, native and Java heap,
GC, disk writes, and release APK delta per ABI. Compare the three compiler
profiles before raising the portable default; keep the existing APK size gate.

For compiler profile size comparisons, run `MONOGRAM_ABIS=arm64-v8a bash scripts/measure_monogram_native_profiles.sh`. This reports actual AAR and raw ELF bytes, not APK overhead or device throughput.

An opt-in Shield-oriented build is available with `MONOGRAM_CPU_TUNE=cortex-a57 MONOGRAM_ABIS=arm64-v8a bash scripts/build_monogram_native.sh`. Use the same `MONOGRAM_CPU_TUNE=cortex-a57` when assembling the ARM64 APK. Multi-ABI and ordinary release builds use the generic default; the AAR stamp prevents accidentally packaging the tuned binary as a generic one. Android-only compiler flags do not affect host bindgen. Optional AES/SHA/CRC features are not globally enabled. CI builds the additional tuned ARM64 variant and verifies the JNI symbol in each ELF.

### Native transport follow-up
The bounded range path collects wire responses in the memory sink and returns them over JNI. Receiving, decryption and RPC result handling are upstream's since 0.6.0. Warm same-DC media lanes are preferred. Visible/demanded reads promote the same native request instead of issuing duplicates. The read-ahead window and hot cache remain bounded by bitrate/observed wait and heap class. Small preview windows remain single-part. The full native build now uses the locally provisioned compatible JDK (JDK 21 in CI) without the external Foojay resolver. Use measured device profiles before changing server transfer limits, adding multi-range CDN handling, replacing allocators or selecting default PGO/SIMD variants.

Inline previews are content-addressed and staged outside the chunk lock, then published only under the current account/media revision. Identical images do not rewrite their file or touch timestamps on every browse conversion.

### Optional device-native experiments
`MONOGRAM_CDN_RANGES=1` enables the bounded hash-verified CDN path when packaging the APK. Default remains origin ranges. `MONOGRAM_PERF_COUNTERS=1` enables native timing snapshots in the MonogramPerf logcat tag (16 successful media windows per snapshot). The normal build does not enable profiling.

For Android PGO, build the chosen single ABI with `MONOGRAM_PGO_MODE=generate MONOGRAM_ABIS=arm64-v8a MONOGRAM_NATIVE=1`, install the matching debuggable APK, exercise browsing/streaming/seeks, and collect `files/monogram-pgo.profraw` with adb run-as after at least 16 native media windows. Merge using llvm-profdata from the exact Rust toolchain, then rebuild using `MONOGRAM_PGO_MODE=use MONOGRAM_PGO_PROFILE=/absolute/path/monogram.profdata` and the same ABI, compiler, sources, optimization level and CPU tune. The profile SHA-256 and mode are included in the AAR stamp; packaging rejects mismatches. Do not ship instrumented training builds as normal releases.

Playback startup warms only the actual header/initial requested media block, coalesces with demand, and cancels abandoned startup work. Upstream detaches a completed RPC's socket from request cancellation before pooling; abandoned speculative work has an 80 ms bounded grace to finish at a verified boundary before hard cancellation. Foreground cancellation remains immediate. The optional PGO generation variant is compiled in CI; a trained profile-use build uses device performance counters.

Full-file media batches retain at most one initial window plus four bounded refills before continuing on the same connection, preventing transient raw/typed response vectors from accumulating an entire file. The PGO collector verifies the installed APK's exact native source stamp against the retained local training AAR and the profile-use builder requires matching compiler, source pins, patch, builder, ABI, CPU and optimization level. Use `scripts/collect_monogram_pgo.sh <application-id> <absolute-path.profdata>` before rebuilding the AAR. CPU capability diagnostics (AES/SHA/NEON or x86 capabilities) are available only in the opt-in performance-counter mode.

## Card artwork performance follow-up

- Measured decode dimensions map to three bounded preview classes (160/320/640). The native metadata-only index keeps at most 2,048 Telegram file identities and up to 16 actual network size candidates per identity. It is cleared on account/cache invalidation. If metadata is absent, use the indexed default display location; no guessed size letters. Full photos and playback use their own paths.
- Preview requests include the class in shared work, disk filenames and Coil cache extras. Exact native identity permits hardlink reuse across posts and classes only when the selected physical size matches. The RAM path is bounded to 1 MiB and requires known exact length or contiguous verified EOF; larger/unsupported paths fall back to staged files.
- Speculative thumbnail transfers are constrained on metered/slow links. Native full-file pipeline width is reevaluated at most every five seconds from Android's bandwidth hint, metered and low-RAM flags (1/2/4 parts); the four demand lanes and existing FLOOD_WAIT backoff remain independent. Hints are not measured throughput. Single-block playback and preview ranges remain single-part.
- These are bounded optimizations, not measured speedup claims. PGO profile-use and architecture-specific changes still require representative device traces and release size checks.

- Full-photo requests share one account/revision-scoped transfer with reference-counted cancellation, independent two-request admission and a separate 24-file / 128 MiB cache. Photo and sharp-preview transfers also contribute to opt-in PGO flush cadence, so an artwork-only training session can produce profiles.

- The pinned upstream Gradle build is limited to `:native:mtproto`; unused application/Compose/KSP/serialization/Google Services plugins and project configuration are removed by the source patch. Native Android library plugin, dependency repositories and Rust pins are unchanged.

- CI limits concurrent native matrix jobs to three and retries only Gradle dependency-resolution failures at most twice, with staggered backoff and a final negative-cache refresh. Compilation, test and APK-size failures remain fatal; dependency pins and repositories are unchanged.

## PR #525 re-audit follow-up

- Two adjacent blocks use the new `downloadMediaParts` JNI symbol: the native authenticated range validates the exact combined length, then copies directly into the two final JVM arrays. No intermediate JVM payload or Kotlin split is allocated on this path. The old one-array JNI and UniFFI exports remain compatible fallbacks only when the new symbol is unavailable. CI checks the new ELF export for every ABI; the host range suite covers exact and short-tail lengths.
- Fully RAM-cached windows take a nonblocking handle read-lock rather than the connection/setup mutex. Native authorization, account/cache generation, document digest, media revision and channel-membership checks remain mandatory. A queued writer, absent handle or partial RAM miss takes the existing slower path. This is not permission-free cache access or end-to-end zero-copy.
- Edits/deletes invalidate persistent snapshots before durable native update acknowledgement. A failed invalidation stays fenced until retry succeeds; the UI is notified after releasing the native update fence. Recovery artifacts from AtomicFile are included. Active browsing/streaming shortens healthy update polling without shortening failure backoff.
- For a practical A/B measurement, package each exact revision with `MONOGRAM_PERF_COUNTERS=1`, restart the app (fresh PID), run the same warm/cold playback and forward/random seek workload on the same device, then run `python3 scripts/measure_monogram_device.py <application-id> [--serial <adb-serial>]`. The collector reports successful backend window counts, bytes, p50, p95 and max latency by RAM, disk-or-mixed, or native path. It reads only the MonogramPerf tag and emits no media or account identities. Partial cache windows may be measured as individual misses; these service times are not end-to-end first-frame or sustained playback throughput. Use the same instrumentation on both builds; collect memory/GC and first-frame/seek latency separately. Logcat retention limits the sample; use shorter controlled runs.
- PGO training still requires the actual device workload and matching instrumented APK; use the existing collector and exact build provenance checks described above. No trained profile or measured speedup is supplied by the code changes alone.
