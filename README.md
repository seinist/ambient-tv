<div align="center">

<img src="branding/png/wordmark/ambient-tv-wordmark-readme.png" alt="Ambient TV" width="420">

**Android TV & phone client for local media — Plex, Jellyfin, Emby, TVHeadend, SmartTube, Radio, DLNA, files/NAS and photos in one app, played through MPV, VLC or Media3, plus retro games through libretro from your own folders or a RomM server. Monogram brings Telegram media.**

[![Android 10+](https://img.shields.io/badge/Android-API%2029%2B-3DDC84?logo=android&logoColor=white)](#requirements)
[![Android TV](https://img.shields.io/badge/Android%20TV-ready-3DDC84?logo=androidtv&logoColor=white)](#features)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.5-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-UI-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)

<!-- version-badge:start -->

[![Version](https://img.shields.io/badge/Version-1.1%20%28700%29-E5A00D)](#)

<!-- version-badge:end -->

[![GitHub Sponsors](https://img.shields.io/badge/GitHub%20Sponsors-Sponsor-EA4AAA?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/seinist)
[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/seinist)
[![License: CC0](https://img.shields.io/badge/License-CC0%201.0-lightgrey)](LICENSE)

[Screenshots](#screenshots) · [Features](#features) · [Why?](#why) · [Support](#support) · [Disclaimer](#disclaimer) · [Build](#build) · [Docs](#documentation) · [Thanks](#thanks) · [Deutsch](README.de.md)

</div>

## Screenshots

<table>
<tr>
<td width="33%" valign="top"><a href="docs/screenshots/01-home.webp"><img src="docs/screenshots/thumbs/01-home.webp" alt="Home" width="320"></a><br><b>Home</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/03-player-osd.webp"><img src="docs/screenshots/thumbs/03-player-osd.webp" alt="Player" width="320"></a><br><b>Player</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/08-stats-video.webp"><img src="docs/screenshots/thumbs/08-stats-video.webp" alt="Stats for Nerds" width="320"></a><br><b>Stats for Nerds</b></td>
</tr>
<tr>
<td width="33%" valign="top"><a href="docs/screenshots/12-tv-guide.webp"><img src="docs/screenshots/thumbs/12-tv-guide.webp" alt="TV guide" width="320"></a><br><b>TV guide</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/17-visualizer-preset.webp"><img src="docs/screenshots/thumbs/17-visualizer-preset.webp" alt="Music visualizer" width="320"></a><br><b>Music visualizer</b></td>
<td width="33%" valign="top"><a href="docs/screenshots/21-games-library.webp"><img src="docs/screenshots/thumbs/21-games-library.webp" alt="Retro games" width="320"></a><br><b>Retro games</b></td>
</tr>
</table>

[All screenshots on the website](https://seinist.github.io/ambient-tv/?lang=en#screens)

<p align="center">

**Package** `com.ambient.tv` · **Version (Repo)** <!-- version:start -->`1.1` (700)<!-- version:end --> · **Min Android** API 29 · **License** [CC0 1.0](LICENSE)

</p>

## Why?

It started with Plex. Every client out there was missing something — Wake-on-LAN for the server, say, or real picture processing with the scalers, upscalers and filters that no other Android TV player offers. So this one has them.

From there the goal grew into an all-in-one app: every video, whatever its source, runs through the renderer of my choice. WireGuard is built in, so the libraries are just as close when I'm away from home. And the good ideas that are usually scattered across half a dozen players finally live together in one place.

## Support

Ambient TV is built in spare time, out of love for a good couch evening. If it makes your TV a little nicer, a coffee or a sponsorship helps keep it going — thank you! ☕

[![Ko-fi](https://img.shields.io/badge/Ko--fi-Support-FF5E5B?logo=kofi&logoColor=white)](https://ko-fi.com/seinist) [![GitHub Sponsors](https://img.shields.io/badge/GitHub%20Sponsors-Sponsor-EA4AAA?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/seinist)

## Disclaimer

> [!WARNING]
> Ambient TV is a hobby project, provided as is. **Use at your own risk.** No responsibility is taken for melting TVs, exploding TV boxes, overheated living rooms or a sudden urge to buy new hardware.
>
> Picture processing is hungry: how well filters, upscalers/shaders, motion smoothing (SVP), deinterlacing, HDR conversion and friends run depends **heavily on your hardware**. What is silky smooth on one box can turn another into a slideshow (and a space heater). If playback stutters, lower the settings or switch the performance mode to Low.

## Features

**At a glance**

- 📺 **One app for everything** — Plex, Jellyfin, Emby, TVHeadend live TV, IPTV, YouTube (SmartTube), radio, Telegram media (Monogram), DLNA, files/NAS, photos and music
- ▶️ **Three players in one** — MPV, VLC and Media3 behind the same remote, OSD and settings; choose per source or per title
- 🎨 **Real picture processing** — GPU upscalers, scalers, deband/sharpen/denoise, deinterlacing, HDR tone mapping, SDR → HDR10 and motion smoothing (SVP)
- 🔊 **Sound up to TrueHD/DTS-HD** — passthrough, AC-3 encoding, multichannel PCM and a fallback chain that always ends in working audio
- 🎮 **Games** — libretro player with 41 systems and 60 cores, game library from your folders or RomM, shaders, save states, rewind and RetroAchievements
- 🖥️ **PC game streaming** — Moonlight/Sunshine built in, with controller, keyboard and touch-as-mouse
- 🌐 **Home network aware** — Wake-on-LAN per server, built-in WireGuard, network icon and panel with the state of every server
- 📱 **TV and phone in one APK** — D-pad UI on the TV, touch UI on phones, phone as remote or gamepad, Android Auto audio

<details>
<summary><b>📚 Sources</b></summary>

- **Plex · Jellyfin · Emby** — libraries, Home rows, search, theme music, Android TV system and voice search
- **TVHeadend** — live TV, EPG, recordings and timers (edit padding and priority, delete), artwork from the guide, TMDb or the channel logo
- **IPTV** — M3U playlists with an XMLTV guide
- **SmartTube (YouTube)** — feeds, SponsorBlock, QR sign-in, extended frame-rate and quality selection
- **Monogram (Telegram media)** — channel media, full post text, YouTube links, six Home rows including Photos, QR/phone/2FA sign-in
- **X** — read-only videos, GIFs and photos, with Home rows and media search. See the [setup and account notice](docs/x-integration.md).
- **Radio** — internet stations by genre, country and language, favorites and recent stations, no account needed
- **Trailers** (TMDb) · **DLNA servers** · **Photos**
- **Files** — local/USB, SMB 1/2/3, NFSv3/v4, WebDAV, SFTP (password or SSH key); music with tags, album order and folder artwork

</details>

<details>
<summary><b>▶️ Playback</b></summary>

- **MPV, VLC and Media3** in one shared player; picture settings remembered per title
- **Live TV timeshift** — pause, seek, back to live; EPG reminders and TVHeadend direct recording
- **Teletext** (with subtitles) and **HbbTV / red button** where the channel offers it
- **Subtitles** — sidecar files, OpenSubtitles.com search (own API key), automatic sync, your own look for text subtitles
- **Player tools** — A-B repeat, frame step, bookmarks, screenshots, sleep timer, scheduled playback
- **Next Up** with a compact card, Kodi-style watched and resume thresholds, smooth seek bar
- **OSD** — statistics cards and graphs (FPS, drops, decoder, transport, hardware), minimal layout without title and artwork
- **Music** — gapless playback, lyrics (Plex, Jellyfin, LRCLIB), visualizer and projectM
- **Mini-player and background playback**; Back returns to the running player
- **Clear notices** whenever a setting falls back to a working route

</details>

<details>
<summary><b>🎨 Picture</b></summary>

- **MPV scalers and GPU shader upscalers** — NNEDI3, RAVU, FSRCNNX, ArtCNN, Anime4K, NVIDIA NIS, AMD FSR
- **Debanding, sharpening, denoise, film grain**, HDR tone mapping
- **Media3 GPU filters** with MPV's kernels (EWA Lanczos, Robidoux, Splines, …), rendered at 4K on 4K panels
- **Deinterlacing** — BWDIF (also on Vulkan), YADIF, NNEDI, IVTC, …
- **Motion smoothing (SVP)** for MPV and VLC, GPU-resident, with a selectable processing resolution
- **HDR10, HDR10+ and Dolby Vision** paths where the device supports them; **SDR → HDR10** on Android 14+
- **Display-mode matching** for frame rate and resolution
- **Vulkan output and zero-copy frame transport** where the device allows it

</details>

<details>
<summary><b>🔊 Sound</b></summary>

- **Audio profiles** per output (TV / HDMI-AVR / headphones)
- **Passthrough** — AC-3, E-AC-3, DTS, DTS-HD, TrueHD; **AC-3 encoding** for outputs that only take stereo PCM
- **Fallback chain** — passthrough → AC-3 encode or PCM → stereo → server conversion or another player; failures are remembered per output
- **Upmix, night mode** (also by the clock), **dialogue boost**, normalization, 10-band EQ

</details>

<details>
<summary><b>🎮 Games & streaming</b></summary>

- **libretro game player** — 41 systems, 60 catalog cores from NES to PlayStation 2, GameCube/Wii/Wii U, DS/3DS, PSP, Dreamcast, Saturn and the Commodore family; several cores per system, three signed core profiles (Default, Optimized, A57)
- **Game library** from local, USB and NAS folders — consoles, favorites, recently played, A–Z, Home rows, metadata and artwork; large disc images stream directly from the NAS
- **RomM** as its own system — library, firmware, saves, states and favorites from the server, playable offline
- **Save states like chapters**, rewind, fast forward, cheats, RetroAchievements, LAN play with a second Ambient TV
- **Picture** — filters (CRT, handheld, analog signal), RetroArch and Slang shader packs, integer scaling, Vulkan presentation, SDR games as HDR10
- **Moonlight / Sunshine** — PC search and pairing, library cards per host, phone portrait mode, touch as mouse or trackpad, clear start errors

</details>

<details>
<summary><b>🕹️ Controls</b></summary>

- **Menu, playback and game controls** — own actions per key, pressed or held, for remote, keyboard and controller, chosen on a picture of the device
- **Game controllers** operate the whole app; Xbox, PlayStation and Nintendo models are recognised
- **Game layouts** per console, emulator and game
- **Touch controls** on phones and the paired **phone as a gamepad** for the TV

</details>

<details>
<summary><b>🌐 Network</b></summary>

- **Wake-on-LAN** per server (machine): one wake shared by all its services, rule "at app start", "when I open something on it" or "by hand", wait time per server; Plex, Jellyfin, Emby, TVHeadend, NAS and DLNA
- **Network icon** next to clock and weather, with a **network panel** showing network, VPN, every server and the internet, each with the matching action
- **Built-in WireGuard**, switchable per server
- **Offline servers** keep their saved rows; Retry wakes only a machine that is really down
- **DLNA renderer** — receive from BubbleUPnP, VLC, …

</details>

<details>
<summary><b>📱 Interface & devices</b></summary>

- **TV (D-pad / sidebar)** and **phone (touch)** UI in one APK; phone video with finger zoom and pan
- **Phone ↔ TV pairing** — remote, send playback, transfer accounts and settings
- **Android Auto audio browser** — radio, IPTV/TVHeadend radio, Plex/Jellyfin/Emby music, DLNA, local/NAS audio
- **Look** — 14 accent materials with selectable light gestures, light moods above Home, view transitions, TV interface resolution
- **Clock and weather** in headers, on Home and in the player; weather with forecasts and radar/satellite maps, also as screensaver
- **Menu sounds** with sound packs, test sequence and a full sound editor
- **Storage location** — caches, databases and the game library on a USB drive or SD card
- **Performance modes** Auto / Balanced / Low, screensaver, home-screen channels
- **Log viewer** (search, filters, ZIP export), settings backup with encrypted credentials, German and English UI

</details>

**Spotify:** currently disabled in regular builds. Spotify no longer supplies usable audio keys to the librespot-based backend, so it is hidden rather than advertised.

📖 Every setting and player option: **[feature compendium](docs/DOCUMENTATION.md)** · [Deutsch](docs/DOCUMENTATION.de.md) · [Docs index](docs/README.md)

## Built for the best experience

Ambient TV is not a thin wrapper around stock libraries. The app itself, the bundled engines and libraries, the shaders and the game cores have been heavily optimized to get the best possible user experience out of every device: patched builds of mpv, FFmpeg, VLC and LibretroDroid, zero-copy frame transport and Vulkan paths, GPU-resident motion smoothing, ARM-tuned core profiles, fast startup and fallbacks that keep playback running when a device cannot do something.

## Requirements

| Requirement | Details |
| --- | --- |
| **Devices** | Android TV / Google TV, phones and tablets with **Android API 29+** |
| **ABIs** | arm64-v8a · armeabi-v7a · x86 · x86_64 |
| **Device-dependent** | Vulkan output/decoding, SDR → HDR (Android 14+, HDR10 display), passthrough formats, SVP, Vulkan for GPU game cores |
| **Network** | LAN to media servers / NAS / RomM; internet for Plex Link, SmartTube, trailers, Monogram and loading game cores |
| **Build** | **JDK 17**, Android SDK/NDK (`ANDROID_NDK_HOME` or `ANDROID_NDK_ROOT`); optional keystore |

## Choose a release APK

[Installation and Obtainium](docs/INSTALLATION.md)

The [release downloads](https://seinist.github.io/ambient-tv/releases.html#app) group APKs by variant. Choose the APK for your device's architecture.

- **Full** (`ambient-tv-full-<abi>-<version>.apk`) includes the libraries shipped with that release.
- **Modular** (`ambient-tv-modular-<abi>-<version>.apk`) installs the libraries you need under **Settings → Systems → System libraries**. You can also install compatible signed bundles there. Restart the app after installation.

Both variants use the same app ID. Install one variant at a time. See [APK updates and variant switching](docs/app-updates.md).

## Build

<details>
<summary><b>Build & run</b></summary>

```bash
# Debug APK (builds native engines if needed)
./build.sh debug

# Signed release (when keystore.properties is present)
./build.sh release

# ARM release only (arm64-v8a and armeabi-v7a)
./build.sh release-arm

# Modular APK plus its system-library bundles, all local (dist/modular-local);
# modules-push copies the bundles to the device's Download folder. Install them
# in the app: Settings > Systems > System libraries > Install from file.
./build.sh modular-local        # or: ./build.sh modular-local arm
./build.sh modules-push [adb-ip]

# Private build: compile account keys from private-keys.env (git-ignored,
# template private-keys.env.example) into the APK; Settings hide those inputs.
# Keys inside an APK can be extracted: never publish such builds.
PRIVATE_KEYS=1 ./build.sh release

# Single ABI (ARM TV / devices)
./build.sh arm64
./build.sh armv7

# Emulator ABIs
./build.sh x86
./build.sh x86_64

# Check / update Gradle Maven dependencies (stable releases)
./build.sh deps-check
./build.sh deps-update
./build.sh deps-update media3  # optional single pin
MEDIA3_CHANNEL=prerelease ./build.sh deps-check media3

# Check / update pinned external engines
./build.sh libs-check
./build.sh libs-update
# Check / update emulator core pins independently
./build.sh cores-check
./build.sh cores-update
./build.sh cores-update ppsspp
```

All registered cores are managed by `cores/cores.json`. `cores-update` resolves their configured upstream refs, validates reviewed hotpath/Vulkan/build anchors and retains incompatible pins. It does not publish binaries; signed core release builds are handled by CI. The three public Ambient TV profiles are Ambient TV Default (`baseline`), Optimized (`optimized`) and A57 (`optimized-a57`, ARM64 only). A57 can fall back to Optimized and then Default. Buildbot is a separate origin, not a fourth performance profile. Available binaries and supported architectures are described in the [core catalog and release information](docs/LIBRETRO_FOLLOWUPS.md). Wii uses Dolphin with independent Wii/GameCube controller settings and system-specific phone/companion layouts for Wiimote, sideways, Nunchuk, Classic, Classic Pro and GameCube-compatible games. MotionPlus uses the corresponding layout; functionality depends on the core and available motion sensors.

**Core expansion:** Doom (PrBoom), Quake (TyrQuake), Quake II (vitaQuake II), Pokémon Mini (PokeMini), Intellivision (FreeIntv), Atari Jaguar (Virtual Jaguar), 3DO (Opera), Vectrex (vecx), Odyssey²/Videopac (o2em) and ColecoVision (Gearcoleco) have catalog recipes and system integration. The catalog contains 60 core IDs and 41 registered game systems. Available binaries depend on the published release and architecture. A Vulkan frontend can present software frames; this does not imply a native Vulkan emulator renderer or end-to-end zero-copy. Direct frame access is negotiated at runtime and may fall back to a copy. See the [per-core evidence and release gates](docs/LIBRETRO_FOLLOWUPS.md#core-expansion-and-rendering-evidence-594) for technical details.

Local `build.sh` APK builds reserve one build number per invocation and update `version.properties` and both README version markers only after all requested APKs and release packaging succeed. Failed builds do not advance the counter.

Artifacts land under `dist/` (e.g. `ambient-tv-full-arm64-<version>.apk`, `ambient-tv-full-x86_64-<version>.apk`). Pre-release suffixes such as `beta`, `alpha` or `rc` keep the suffix and insert the build number before it (`ambient-tv-full-arm64-1.0.270-beta.apk`).

Local native cache maintenance: `./build.sh cache-status` lists usage; `./build.sh clean-native --dry-run` previews safe eviction. See [native build cache maintenance](docs/native-build-cache.md) for retention, shared downloads and lock behavior.

Gradle only (no native preflight): `./gradlew :app:assembleDebug` — prefer `./build.sh` for product-like builds. `SKIP_MPV_NATIVE=1` skips the native MPV build (quick builds/CI), e.g. `SKIP_MPV_NATIVE=1 ./gradlew :app:assembleDebug :app:testDebugUnitTest`.

Game metadata keys and provider setup: [docs/game-metadata.md](docs/game-metadata.md).

Details & env vars: [docs/DOCUMENTATION.md §14](docs/DOCUMENTATION.md#14-development-and-build) · [EXTERNAL_LIBRARIES.md](EXTERNAL_LIBRARIES.md)

</details>

<details>
<summary><b>Release signing</b></summary>

The release keystore and `keystore.properties` are not in the repository (both are in `.gitignore`). To sign, either keep a local `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) next to `build.sh`, or set:

```bash
export AMBIENT_TV_KEYSTORE_FILE=/path/to/release.jks
export AMBIENT_TV_KEYSTORE_PASSWORD=…
export AMBIENT_TV_KEY_ALIAS=…
export AMBIENT_TV_KEY_PASSWORD=…
```

Without either, debug builds work and release APKs stay unsigned. `./build.sh gen-keystore` creates a new key.

</details>

<details>
<summary><b>Settings map</b></summary>

| Area | Contents |
| --- | --- |
| Start & controls | Home rows, media selection, language, library |
| Appearance | Theme, accent, scale, **performance**, background video, screensaver |
| Systems & accounts | Plex / Jellyfin / Emby / TVH / IPTV / SmartTube / Radio / Monogram / Trailers / DLNA / RomM / Files |
| Devices & network | Phone & devices, UPnP receiver, WireGuard / VPN, servers & Wake-on-LAN |
| Playback | Player backend, subtitles, “Up next”, seek & resume, games (cores, BIOS, game folders, shader packs) |
| Picture & sound | Image/audio profiles, visualizer, photos |
| App & data | Backup, diagnostics, menu / playback / game controls, advanced, About |


</details>

### Monogram setup (Telegram media)

> **Unofficial client, uses the Telegram API.** Monogram in Ambient TV is not an app made by Telegram.

**License:** The Monogram integration is **GPL-3.0-only**. Its complete source is this repository plus the pinned upstream Monogram release in `gradle/external-versions.properties` (`MONOGRAM_VERSION`, currently release 0.5.0, with its reviewed tag commit `MONOGRAM_REF` and mono-rs submodule commit `MONOGRAM_MONO_RS_REF`), with the changes from `scripts/patch_monogram_leave.py`; every upstream file that script changes carries a dated modification notice.

<details>
<summary>Use your own Telegram API ID and hash, then sign in by TV QR or phone code</summary>

**Availability:** Full releases ship Monogram. On Modular, install the Monogram system library first. Enable it with your own Telegram API credentials. Developer/debug builds may omit it; see the [technical integration and build notes](docs/monogram-integration.md). GPL licensing and Telegram API terms apply. Playback compatibility depends on the renderer, media format and device.

1. Sign in at [my.telegram.org/apps](https://my.telegram.org/apps) using **your own Telegram account** and create a Telegram API application. Copy its **API ID** (a number) and **API hash** (32 hexadecimal characters).
2. In an Ambient TV release APK, open **Settings › Media sources & accounts › Monogram**. The credentials section is available even before turning the system on.
3. Enter the **API ID** and **API hash**, then choose **Save API credentials**. The hash is masked and both values are stored in encrypted app preferences, *not embedded in the APK*.
4. Enable **Monogram**. The account section will show your connection status and sign-in methods:
   - **Android TV:** Choose **Sign in with QR code**, then use Telegram on an **already signed-in phone** to scan and approve the QR from **Settings › Devices** in Telegram. This is a Telegram `tg://` login token.
   - **Phone or TV alternative:** Enter the Telegram phone number including the country code, choose **Send login code**, enter the code delivered by Telegram, and confirm a **two-step verification password** if requested. On a phone, the QR method is omitted because it cannot scan its own screen.
5. Once the **Connected account** status appears, configure the six available Monogram tabs/Home rows: **Recent media, Channels, Videos, YouTube links, Music & audio, Photos**. The YouTube tab opens videos via the existing SmartTube selection behavior; full Telegram captions are shown on post detail pages.

**Backups:** Regular backups include Monogram settings, menu/TV chips and Home rows. **Export with credentials** additionally includes the API ID/hash inside a passphrase-encrypted backup; Telegram authorization and downloaded private media **never** travel in backups. Sign in again after restoring on another device. Changing your API credentials requires signing out first.

</details>

### Releases

A `v*` tag push builds the signed release and debug APKs and publishes a GitHub Release — setup, secrets and versioning: [build docs §14.5](docs/DOCUMENTATION.md#145-releases-and-versioning).


## Try it & help shape it

Ambient TV is built by one enthusiast for everyone who wants more from their media setup. **Give it a spin**, push the filters to the limit (gently — see the disclaimer) and tell me what you think: bugs, crashes, ideas and "it would be great if…" are all welcome in the [issues](../../issues). Every report helps make Ambient TV the best media client on Android TV.

## Known limits

- NNEDI deinterlace weights (`app/src/main/res/raw/nnedi3_deinterlace_weights.bin`, GPL-2.0-or-later) are kept in-tree; other native libraries (MPV/FFmpeg, …) are built or downloaded by `./build.sh` on first use.
- No guarantee for every codec/filter combination on every device; image filters need a GPU video output
- Files: no NFS Kerberos, NFSv4.1+ or NetBIOS discovery, no FTP; WebDAV with Basic or Digest auth
- DLNA renderer: no Google Cast, DRM content or images
- Games: the PlayStation 2, Wii U and Ymir (Saturn) cores are experimental. Core and game compatibility varies by hardware and architecture. GameCube, Wii, Wii U, 3DS and PlayStation 2 need a 64-bit device, so 32-bit TVs (armeabi-v7a) can use only cores available for that ABI. The available signed builds and core selection depend on each core and its ABI support. No ROMs, BIOS files or game databases are included

## Documentation

| Document | Language |
| --- | --- |
| [docs/DOCUMENTATION.md](docs/DOCUMENTATION.md) | English (default, full) |
| [docs/DOCUMENTATION.de.md](docs/DOCUMENTATION.de.md) | Deutsch (vollständig) |
| [README.de.md](README.de.md) | Deutsch – Kurzüberblick |
| [docs/README.md](docs/README.md) | Docs index (EN) |
| [docs/RETRO_GAME_LIBRARY.md](docs/RETRO_GAME_LIBRARY.md) · [docs/game-player-osd.md](docs/game-player-osd.md) · [docs/game-metadata.md](docs/game-metadata.md) | EN – games: library, game player, metadata |
| [EXTERNAL_LIBRARIES.md](EXTERNAL_LIBRARIES.md) | EN – engine pins |

## Thanks

Ambient TV stands on the shoulders of many open-source projects. A big thank-you to all the developers of the players, engines, libraries, shaders and emulator cores that make this app possible, and to everyone who shares their work freely. Their licenses are listed under **About** in the app and in `third_party_licenses/`.

## License

This project is dedicated to the public domain under **[Creative Commons Zero v1.0 Universal (CC0-1.0)](LICENSE)** — to the extent possible under law; no warranty.

Third-party engines and trademarks (Plex, Jellyfin, Emby, YouTube/SmartTube, …) remain under their own licenses and branding — see About in the app and `third_party_licenses/`.

**Built APKs:** the app bundles GPL-licensed components (mpv: GPL-2.0-or-later; FFmpeg, built by mpv-android with `--enable-gpl --enable-version3`: GPL-3.0-or-later; NNEDI weights: GPL-2.0-or-later; TVHeadend logo: GPL-3.0-or-later) and LGPL components (VLC, SVP adapters); the game player uses LibretroDroid (GPL-3.0). libretro cores are never bundled: each core is downloaded on request and keeps its own license (some allow non-commercial use only). The bundled GLSL shaders are LGPL-3.0-or-later, MIT, BSD-2-Clause or CC0-1.0 (see `SHADER_SOURCES_027.json`). APKs built from this repository are therefore distributed under the terms of the **GNU GPL v3.0**; the corresponding source is this repository plus the pinned upstream sources in `gradle/external-versions.properties`.

---

<div align="center"><sub>Ambient TV · made for the big screen · <a href="#why">why it exists</a></sub></div>
