# Ambient TV – Feature compendium

**Languages:** **English** · [Deutsch](DOCUMENTATION.de.md)

**App:** Ambient TV (`com.ambient.tv`) · version `1.0` (see `version.properties` for versionCode) · minSdk 29, targetSdk 37, compileSdk 37.1 · settings backup schema 87
**License:** [CC0 1.0 Universal](../LICENSE)

This compendium lists what the app does today: every settings page, the player's Video and Audio panels, and the media sources. Labels are the real UI texts from `app/src/main/res/values*/`. Defaults are read from the code (`AppPreferences`, `AudioOptions`, `VideoImageOptions`, `SettingsUiState`). Nothing here is planned work.

**How to read the tables**

| Column | Meaning |
| --- | --- |
| Options / values | Choices the control offers. Ranges are inclusive. |
| Default | Value on a fresh install. "—" means there is no stored value (an action or a field that starts empty). |
| Engines | **M3** = Media3 (ExoPlayer), **MPV**, **VLC**. "All" = all three. |
| Devices | **TV** = Android TV / Leanback UI, **Phone** = phone and tablet (touch UI). "All" = both. |
| Shown when | Conditions under which the control appears. Without a note the control is always shown on its page. |

---

## Table of contents

1. [Overview](#1-overview)
2. [Settings structure and saving](#2-settings-structure-and-saving)
3. [Interface & controls](#3-interface--controls)
4. [Media sources & accounts](#4-media-sources--accounts)
5. [Devices & network](#5-devices--network)
6. [Playback settings](#6-playback-settings)
7. [Player panel (during playback)](#7-player-panel-during-playback)
8. [Performance modes](#8-performance-modes)
9. [App & data](#9-app--data)
10. [Setup](#10-setup)
11. [Navigation and controls](#11-navigation-and-controls)
12. [Phone, tablet and TV together](#12-phone-tablet-and-tv-together)
13. [Backup and restore](#13-backup-and-restore)
14. [Development and build](#14-development-and-build)
15. [Limits and notes](#15-limits-and-notes)

---

- [16. Current playback and gaming features](#16-current-playback-and-gaming-features)

## 1. Overview

Ambient TV is one APK with two interfaces: a D-pad UI with a sidebar for Android TV, and a touch UI with a bottom bar for phones and tablets. Android's UI mode decides which one starts.

| System | What it brings | Devices |
| --- | --- | --- |
| Plex | Libraries, Home rows, search, playback, plex.tv/link sign-in, theme music | All |
| Jellyfin | Libraries, Home rows, search, playback, user/password sign-in, theme music | All |
| Emby | Same feature set as Jellyfin | All |
| TVHeadend | Live TV, guide, recordings, timers, own player choice, deinterlacing | All |
| IPTV | M3U playlists, XMLTV guide, channel groups, live player | All |
| SmartTube | YouTube feeds, sign-in by device code, SponsorBlock, "Watch on TV" phone link | All |
| Radio (Radio Browser) | Internet radio, genre/country/language categories, favorites, history and search, shared audio-only player | All |
| Monogram (Telegram; GPL-3.0-only) | Telegram channel media, full post captions, six Home rows, YouTube links via SmartTube; TV QR or phone code/2FA login | All |
| Trailers | TMDB trailers and a "Now in cinemas" row; needs your own TMDB key | All |
| DLNA | Browse UPnP/DLNA media servers on the LAN | All |
| Files | Local/USB folders, SMB 1/2/3, NFSv3/v4, WebDAV and SFTP sources, favorites, recently opened, continue watching | All |
| Photos | Albums, timeline, folders, slideshow, photo screensaver | All |
| UPnP receiver | Other apps (BubbleUPnP, VLC, …) can send media to this device | All |
| Companion | Pair a phone with a TV: remote control, send playback, transfer accounts | Phone ↔ TV |
| WireGuard | Built-in tunnel, switchable per media system | All |

Shared building blocks: global search across enabled systems, mini-player, background playback, screensaver, notification cards with history, settings backup, UI in English or German. Android Auto exposes supported audio sources through its standard media browser.

**Spotify is currently disabled:** Spotify no longer provides working audio keys to the librespot playback backend used by Ambient TV. Playback therefore does not work, and Spotify is hidden in regular builds.

---

## 2. Settings structure and saving

Settings has five areas. Each area lists its pages; the settings search finds pages and options across areas.

| Area | Pages |
| --- | --- |
| **Interface & controls** | Home rows · When selecting media · Language · Library · Look & feel · Background video · Screensaver · Menu sounds · Clock · Weather |
| **Media sources & accounts** | Plex · Jellyfin · Emby · TVHeadend · IPTV · SmartTube · Radio · Monogram · Trailers · DLNA · Files (configured systems first, then "add" entries) |
| **Devices & network** | Phone & devices · UPnP receiver · WireGuard / VPN · Servers & Wake-on-LAN |
| **Playback** | Default player · Subtitles · Intros, credits & next up · Seek & resume · Picture profiles · Audio profiles · Audio visualization · Photos |
| **App & data** | Notifications · Transfer accounts and settings · Settings backup · Diagnostics · About this app |

**Saving.** Ordinary values are a draft and apply with **Save**. Leaving with open changes asks to save or discard. These act at once: sign-in, sign-out, server changes, connection tests and import ("Sign-in, server changes, tests and import apply at once; save for everything else."). Pairing and TV availability on *Phone & devices* also apply at once. Export writes the saved values, not the draft.

Every media system page also has:

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Display name | Free text | Empty (provider name) | Replaces the system name in the menu, on Home, in search and in settings. |
| Submenu items | Per-system entries | All on | Which entries the sidebar submenu shows. Includes a "Settings" shortcut at the end. |
| Start page of this system | Continue Watching, Recently Added, Collections, Libraries, Recently Watched, Top Unwatched Picks, Top by genre, Because You Watched …, Server Recommendations | All on except Plex "Server Recommendations" | Rows on the system's own page. Home has its own layout. |
| Network settings | Link | — | Jumps to Servers & Wake-on-LAN and WireGuard. |

---

## 3. Interface & controls

### 3.1 Home rows

| Setting | Options / values | Default | Devices | Description |
| --- | --- | --- | --- | --- |
| Customize Home | Show, reorder, remove rows | Plex: Continue watching, Recently added, Collections; TVHeadend: Live TV | All | Row editor for the app's Home. |
| Add a row | Continue watching · All systems; per system: Continue watching, Recently added, Collections, Libraries; Recently watched TV channels; TVHeadend Live TV / Guide / Recordings / Timers; SmartTube Home / Subscriptions / History / Playlists / Shorts / Music / News / Gaming / Live / Kids; Monogram Recent media / Channels / Videos / YouTube links / Music & audio / Photos; Radio shortcut; Trailers / Now in cinemas; Recently added photos; Top in genre; shortcuts to system sections | — | All | Content rows or shortcuts to a section of a system. |
| Systems in "Continue watching · All systems" | Plex, Jellyfin, Emby | All on | All | Which servers feed the combined row. Shown when that row is on Home. |
| Show on the home screen | On / Off | On | TV | Watch Next plus the channels "Continue watching" and "Recently added" on the Android TV launcher. Shown when the launcher supports it. |
| Clear TV channel history | Action | — | All | The recent-channels row keeps up to 12 channels on this device; not in backups. |

**Layout on TV:** the hero fills the upper part of the screen; one row rests on the bottom edge beneath it, the others fade out until you move to them (like Plex). Tiles in these rows scale with the screen, independent of the UI scale, so one row fills the space under the hero at 4K too. Down from the last row wraps to the first; Up from the first row reaches the page header or whatever sits above (e.g. the update notice), otherwise the last row. The same applies to library recommendation pages. Titles, context and descriptions use the available hero space and can wrap onto additional lines when height permits, including in Cinematic view. Metadata and playback progress keep their space; text is shortened only at the actual height limit.

**Saved content while servers are unavailable:** Home, Plex/Jellyfin/Emby overviews and previously loaded categories keep their last saved content. The status never shifts content: on Home the hero shows an **Offline** badge and affected rows carry "· Offline" in their title; library, search, Live TV, file (NAS) and DLNA pages show it beside the header actions, where **Reload** reconnects. The connection is also re-checked automatically. When a server goes down, every service on it (media server, TVHeadend, shares, DLNA) is offline together. A source without saved content shows an explanation and a connection action. A failed request does not mean an empty library. Existing posters and channel logos use the bounded local image cache; images that were never stored or were evicted fall back to a title/name card.

Offline servers are not polled: their pages reload when the machine answers again. A source that fails on a reachable server is read again after 15 s, 30 s, 1, 2 and 5 minutes. During playback, connection notices appear only for the playing server (and the other services on its machine), and "Connected" after an outage does not interrupt playback. Online services (SmartTube, Radio Browser, weather, Monogram, TMDB) stay in the menu when the internet is down, and an internet outage does not mark servers in the home network offline. WireGuard does not start a tunnel without internet unless its peer is in the local network.

**Browsing and playback have separate permissions:** An unverified source shows a reduced detail preview with its poster, title, basic metadata and summary. Playback, episode, people, recommendation and editing actions become available only after a current successful data read. Missing portraits on verified details use equally sized name/role cards. Direct play with details skipped, resume, external playback requests and next-item transitions also require the corresponding source to be verified. A connection dialog stays over the original view; a successful retry resumes that exact start. Cancel, navigation and account changes discard the pending start. Retrying a normal detail preview refreshes its details without automatically playing it.

**Retry** checks the actual service and current account first. If it already responds, data reloads immediately. Wake-on-LAN is considered only when the machine is still unreachable and a MAC is available; authentication failures lead to sign-in. Plex, Jellyfin, Emby and TVHeadend verify access independently even on the same NAS, while unrelated sources remain usable. TVHeadend and the Live TV views retain saved channels, logos, guide and recording lists; expired programme information is never presented as currently playing.

**An outage while browsing:** Failed requests, network changes or stream errors reveal an outage. The configured automatic Home/library refresh helps too; the app does not continuously probe every reachable server. After a known service failure, saved content remains visible even if another service on the same NAS still responds. Server actions stay unavailable until a successful new data read. Open TV timer editors preserve their draft and offer **Retry** and **Back**. If a recording or timer change received no response, Retry reads the current state; it does not automatically repeat a write that might already have succeeded.

**An outage during playback:** A working buffered stream continues. When the player reports a connection failure, its last known local position is retained for that title and account. One automatic reconnect respects the affected source's WOL setting. **Retry** verifies access freshly and resolves the stream again; films and recordings use the local position ahead of an older server progress value. Live TV obtains a new valid live stream; a lost timeshift buffer cannot be promised. Back, another title/channel or an account change discard old recovery attempts. Service-owned Auto audio is resolved again through its catalog. A failed minimized player offers **Open player** in its notification, returning to the guarded playback view so its version, queue and stream can be resolved again.

**Refresh on entry and after reconnect:** Content views fetch fresh data asynchronously every time they are entered, including a return from a detail page or from the background. A successful server reconnect or network recovery also refreshes the currently open view. This covers Home, libraries, details and submitted searches, plus Live TV channels, guide, recordings and timers; YouTube, files/NAS, DLNA, photos and trailers participate too. The source, section, query and existing content remain in place while loading; previously loaded pages and focus are preserved where possible. Successful empty lists remove outdated entries, while a failed partial request retains its previous data. IPTV also requests fresh M3U and XMLTV data. Simultaneous entry and an already pending reconnect are combined. Ongoing changes, such as recording actions or watched-state updates, finish before the pending refresh runs.

**Offline labels in the menu:** Plex, Jellyfin, Emby and TVHeadend, as well as individual NAS and DLNA sources, use the same confirmed host status on TV and handheld devices. Entries remain selectable. A login error or stored guide data alone does not set that host label. The content view treats unconfirmed service access separately; one account's failure is not transferred to another reachable Live TV profile. The Offline label for Live TV from a saved server profile uses that profile's own host, even when a different server is currently selected for the library.

### 3.2 When selecting media

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| When selecting media | Show detail page · Play immediately · Show playback options | Show detail page | For Plex, Jellyfin and Emby. SmartTube has its own choice in the SmartTube module (default: play). |

### 3.3 Language

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| App language | Automatic · Deutsch · English · 22 more languages | Automatic | Automatic follows the Android locale. Changing it reloads the UI. German and English are built in; other languages are downloaded from GitHub as a language pack when chosen (or *Install language pack from file*). |
| Metadata language | Automatic + language list | Automatic | Titles and descriptions from Plex, Jellyfin and SmartTube. |

The preferred **audio language** is on *Playback › Audio profiles*; subtitle languages are on *Playback › Subtitles*.

### 3.4 Library

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| High-resolution images | On / Off | Off | Sharper covers and backdrops; more network and storage. |
| Posters per row | 4–12 | 8 | Grid density. |
| List rows on screen | 4–10 | 7 | List density. |
| Filter bar | On / Off (View menu) | On | Filters and sort as a bar directly above the content in Library, person/collection results, photo albums, Live TV/guide, Trailers and SmartTube: each filter opens its values in place, two-value filters are switches, Reset appears only with active filters. Off moves filters and sort back into the View panel. |

**View** is the last action on the right of the page header, including Live TV, guide, DLNA, search, person/collection results and photo albums. Its position stays the same when the filter bar is shown or hidden. It opens a shared panel containing the layouts, filters or sorting options supported by that page. Search offers rows/list, while person/collection results offer grid/list; a layout changes only when selected. Live TV keeps A–Z as a shortcut beside channel navigation and shows the channel count with the title context. Photos keeps timeline/folders as a separate section choice, while date/name and sort direction appear together in the filter bar or panel. The fixed chronological photo timeline has no additional view options. Closing the panel returns focus to the View action.

**Refresh** appears before **View** on refreshable browse pages: libraries and Plex/Jellyfin/Emby overviews, person/collection results, SmartTube, the trailer catalog and photos. Live TV, guide, recordings/timers, Files and DLNA retain their existing refresh action. It shows the active request and keeps existing content along with the current section, filters and sort. DLNA also reloads the extent of pages already loaded. The manually activated header button keeps focus; removed content may fall back to a neighboring item on the next content entry. Global search is run again through **Search**.

Changing filters, sort or layout keeps focus on the control being edited while results update. If a filter leaves no results, **Reset filters** returns focus to the last edited filter. With the filter bar hidden, it reopens the View panel at that filter. Normal content entry and returning from a detail page still restore the selected item.

### 3.5 Look & feel

| Setting | Options / values | Default | Devices | Shown when / Description |
| --- | --- | --- | --- | --- |
| Appearance | Dark · OLED black · Dim | Dark | All | Theme. Live preview at the top. |
| Interface size | Slider 50–150 % | 100 %; on TVs 90 % at 1440p and 70 % at 4K | All | Size of text, cards and controls. The TV default is set once from the display resolution. |
| Interface resolution | System default · 1080p · Display resolution | System default | TV (Android 12+) | Controls UI rendering **independently from video resolution**. Applies on next app start. UI HDR requires System default. |
| Accent style | Anodized · Ceramic · Facet · Filigree · Flat · Glass · Glow · Guilloché · Lacquer · Metal · Pearl · Satin · Smoked glass · Velvet (listed alphabetically) | Satin | All | Material treatment for focused cards, chips, buttons, artwork badges, poster overlays, playback progress and scrollbars. Each style has its own material: Satin a soft sheen, Glass a bright top rim, Metal a hard highlight line, Glow a halo, Pearl iridescence from your own accent color, Ceramic a rich matte glaze, Facet fixed crystal planes, Smoked glass a tinted, darkened glass with a clear lip, Lacquer deep piano lacquer with a narrow reflection, Guilloché fine engraved waves, Velvet deep in the middle and lit along every edge, Filigree a fine double rim, Anodized matte aluminium with hairlines. Flat stays solid; low UI performance removes extra glow layers. Structures are tiny repeated tiles (no offscreen layers). The preview includes a sample card and both accent roles. |
| Accent animations | Off · On focus · Ambient | Off | All | Optional, subtle motion with each style's own gesture on border and surface: Flat breathes, Satin shimmers across, Glass glints along the top edge, Metal flashes briefly, Glow breathes its halo, Pearl sends its hues around the border, Ceramic shows a wandering lamp reflection, Facet sparkles at corners and planes. Only active with an explicitly maximum interface performance. On focus plays the gesture once when focus rests for 600 ms (not on every step); Ambient repeats it about every 12 seconds while there is no input. The live preview honors the same performance limit. |
| Light gesture | Match material · Breathe · Edge spark · Engraved light · Flash · Gloss glide · Hairline band · Halo · Iridescence · Lamp reflection · Rim glint · Sheen · Smoke veil · Sparkle · Velvet stroke (alphabetical after Match material) | Match material | All | Shown while accent animations are on. Chooses the gesture independently of the material; Match material keeps each material's own gesture. Borders carry the full gesture; on control surfaces a gesture stronger than the material's own is scaled into the material's reserved brightness, so text contrast never changes. Halo adds a breathing halo to any material; Glow keeps its static halo under other gestures. |
| Accent color | Gold, Orange, Blue, Teal, Green, Purple, Pink, Red, Artwork, Custom | Gold | All | Artwork tints detail pages from the cover; elsewhere gold. Custom opens a color picker (default `#E5A00D`). |
| Separate playback color | On / Off | Off | All | Second color for playback status and progress. |
| Swap main and playback colors | Action | — | All | Shown with a separate playback color. |
| Playback color | Color picker | `#1A5FF2` | All | Shown with a separate playback color. |
| HDR interface | Automatic (safe) · Always HDR · Always SDR | Automatic (safe) | All | Shown on Android 15+ (API 35) with an HDR display and wide color gamut. Automatic lifts the UI only while HDR plays. |
| SDR video to HDR | On / Off | Off | All | See [3.5.1](#351-sdr-video-to-hdr). Works only with HDR interface "Automatic". |
| View transitions | Off · Soft fade · Fade + micro-slide · Cinematic blend | Off | All | Opt-in navigation animation (180/210/270 ms). Off retains the existing TV instant switch and phone navigation. Only the active destination is drawn: the cinematic mode blends a dark veil and very small scale rather than retaining a second expensive grid. Native video, fullscreen pages and player OSD are excluded; visible background video uses a cheaper veil, and reduced interface effects disable these transitions. Included in file backups and Companion preference/settings transfers; older backups do not overwrite it. |
| Interface performance | Auto · Balanced · Maximum performance · Low | Auto | All | Animations, shimmer, heavy surfaces. See [§8](#8-performance-modes). |
| Check interface | Action | — | All | Measures UI drawing load and suggests a mode. |
| Start animation | Off · Light field · Daybreak | Light field | All | Plays once on a cold start, in the accent colors. While a server wakes, the light keeps breathing. Any key continues. Low mode shows the settled wordmark. |
| Playback performance | Auto · Balanced · Maximum performance · Low | Auto | All | Motion smoothing, heavy upscalers, double-rate deinterlace. |
| Frame drop test duration | Automatic, 2, 5, 6, 10, 15, 30, 60 s | Automatic (2–6 s) | All | Window of the filter test (MPV, VLC, Media3). |
| Check playback | Action | — | All | Measures filter load off-screen. |
| Light effect above Home | Quiet · Light sweep · Artwork color · Depth motion · Aurora · Cinema light · Prism · Dusk · Ember · Tide · Focus · Moonlight · Mist · Candlelight · Stardust · Projector · Color breath | Depth motion | All | Moving look of the Home hero. Low mode and reduced effects show "Quiet". |
| Light intensity | 0–100 % | 60 % | All | Strength of the hero effect. |
| Light spread | Soft · Focused · Wide | Soft | All | Size of the light. |
| Home background on all screens | On / Off | Off | All | Home effect behind other screens. Off in Low mode. |

#### 3.5.1 SDR video to HDR

Off by default. Shows eligible SDR video as HDR10 on an HDR display. Does not create Dolby Vision.

| Requirement | Value |
| --- | --- |
| Android | 14+ (API 34) |
| Display | HDR10 in the current mode, wide color gamut, HDR/SDR ratio ≥ 1, peak luminance ≥ 300 nits |
| HDR interface | Automatic (safe); "Always SDR" disables it |
| Performance | Not with reduced effects |
| MPV | Vulkan video output must already be selected |
| VLC / Media3 | VLC with Android output or Media3; confirmed BT.709 or BT.601 SDR up to 1920×1080 at up to 60 fps (the window may be larger, up to UHD), no extra GPU effect chain, SVP or software filters. VLC Vulkan is not supported. Like MPV, conversion falls back to SDR when the display keeps reporting SDR during playback. |
| Status line | off · unavailable · requested (awaiting renderer) · renderer confirmed · disabled after an error. "Renderer confirmed" does not verify the TV output. |

### 3.6 Background video

| Setting | Options / values | Default | Engines | Description |
| --- | --- | --- | --- | --- |
| Show video behind the interface | On / Off | Off | All | Keeps the playing video visible while browsing. Off: only audio continues. |
| Background video visibility | 90 %, 75 %, 60 % visible | 75 % | All | Shown when the option above is on. |

### 3.7 Screensaver

| Setting | Options / values | Default | Shown when / Description |
| --- | --- | --- | --- |
| Enable screensaver | On / Off | On | Starts after idle time; never interrupts playback. |
| Start after | Minutes (1–120) | 10 min | Screensaver on. |
| Style | Ambient · Aurora · Fluid · Starfield · Silk · Media · OLED · Photos | Ambient | Screensaver on. |
| Animation quality | Economy · Balanced · High | Balanced | Shader styles (Aurora, Fluid, Starfield, Silk). |
| Photo source | Album / library, or "Recently added photos (all libraries)" | Recently added | Style "Photos". |
| Show clock | On / Off | On | OLED shows a small dimmed moving clock. |
| Show date | On / Off | On | Clock on. Time format and date style follow [Clock](#39-clock). |
| Use media artwork | On / Off | On | Style "Media". Uses artwork already shown in this session. |
| Artwork change | Seconds (10–300) | 30 s | Style "Media" with artwork. |
| Brightness | Percent (20–100) | 70 % | Dims only the screensaver. |
| Test screensaver | Action | — | Preview until the next key press, without saving. |

### 3.8 Menu sounds

| Setting | Options / values | Default | Devices | Description |
| --- | --- | --- | --- | --- |
| Menu sounds | On / Off | Off | All | Soft clicks on focus and activation. Silent during playback. TV menu sounds stay muted with interface performance Low. Phones use media volume. |
| Menu sound volume | Slider 0–100 % | 30 % | All | Loudness of the clicks. |
| Sound packs | Buttons at the top of the page | Warm (default) | All | Resting on a pack plays its focus and select sounds; OK applies the pack to every event and keeps which events are switched on. The active pack is highlighted; a mixed set reads "custom sound". **Test sequence** sits right below the packs and turns into **Stop** while it plays. **Undo** appears after a pack change and restores the previous sounds. |
| Fine-tune (sound editor) | Per event: Focus movement, Confirm / open, Back / close, Switch on, Switch off, Change value, Success notification, Error notification | Built-in set | All | Presets, listed alphabetically: Airy, Aluminium, Celesta, Clockwork, Crystal, Deep Ambient, Felt, Kalimba, Minimal, Smoke, Soft Glass, Sonar, Tape echo, Warm, Wood. Each preset has its own event rules: focus and value stay short, back and off fall, on rises, success answers with a two-note interval and an error falls by a soft second. Custom sounds in seven groups — Source: soft sine, soft bell, ambient pad, plucked tine (Karplus–Strong), felt piano, marimba, tick, FM tone (ratio, depth), detune, air; Envelope: attack, decay, sustain level, tone length, release; Pitch: pitch, glide by event or in cents, vibrato (depth, rate), second note (falling second, thirds, fourth, fifth, octave; delay, level); Filter: resonant low-pass (cutoff, resonance, envelope amount and time), low cut, warmth; Reverb: amount, room, tail, pre-delay, damping (follows warmth or own); Echo: amount, delay, feedback, ping-pong; Output: event volume, stereo width, saturation. Sounds render as stereo; sets from earlier versions sound unchanged. Export / import as file. |

### 3.9 Clock

Time and date in page headers including detail pages, on Home and in the player, on TV and phone. On TV the Home clock floats above the hero; on phones it has its own row. Color, opacity, font, size and shadow also apply to the player clock. Narrow phone headers shrink the time only when needed and shorten long dates to keep controls reachable. One shared tick jumps to the full minute or second and follows time and time-zone changes at once; the player clock keeps running while the OSD is open. The page has a live preview.

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Show | Off · Home screen only · Everywhere (headers) · Everywhere + player | Everywhere + player | Where the clock appears. |
| Format | 24-hour · 12-hour (AM/PM) · Like the system | 24-hour | Also used by the screensaver. |
| Seconds | On / Off | Off | Updates every second; costs a little performance on slower TVs. |
| Date | Off · Short (Tue, Oct 27) · Long (Tuesday, October 27) · Numeric (10/27) | Short | Also used by the screensaver. |
| Date beside the time | On / Off | Off | One line instead of the date beneath the time. |
| Size | Small · Medium · Large | Medium | |
| Font | Like the interface · Light · Bold · Monospace | Like the interface | |
| Color | White · Accent color · Dimmed | White | |
| Opacity | 40–100 % | 92 % | |
| Shadow | Off · Soft · Strong | Soft | |
| End time in the player | On / Off | On | Shows "Ends at …" next to the remaining time. |

On Home, the clock and optional weather form one aligned header group. If weather is turned off or temporarily unavailable, the clock remains visible and correctly positioned without a weather placeholder.

The clock settings are part of the settings backup; older backups take over their former 24-hour switch.

“Everywhere (headers)” shows the clock outside playback; “Everywhere + player” includes playback. The screensaver shares time format and date style but retains its separate brightness and OLED dimming.

**Network icon** (Settings › Clock): Always · Only when something is off · Off. A small glyph next to clock and weather in page headers, the details bar, Home and Settings shows the connection type, a lock when the VPN is up and a dot when something differs (grey offline, orange action needed, pulsing while a server wakes). Selecting it opens the **network panel**: network, VPN, every server with its services and the internet, each with the matching action (wake, retry, settings); the session history stays folded below.

### 3.10 Weather

Open **Settings › Appearance › Weather**, also available at the Simple settings level. Weather is off until enabled. Its settings remain accessible when its menu entry is hidden.

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Enable weather | On / Off | Off | Enables forecasts for deliberately saved locations; no device location permission. |
| Locations | Search and save up to five places | None | Choose the active place; its local time zone labels the forecast. |
| Show weather in the left menu | On / Off | On when weather is enabled | Opens the weather page from the TV sidebar; on phones it appears in the sources sheet. |
| Weather in the header | On / Off | On when weather is enabled | Symbol and temperature on Home and page headers, independently of the clock and menu entry. |
| Weather in the screensaver | On / Off | Off | Shares the moving, dimmed screensaver block; also works with the clock hidden. |
| Temperature / wind | °C or °F; km/h, m/s, mph or knots | °C / km/h | Units are stored with cached values to prevent relabelling old data. |
| Radar providers | RainViewer, DWD (multi-select) | None selected | Select either or both sources. DWD is regional; RainViewer coverage depends on available radars. |
| Satellite providers | NASA GIBS, EUMETSAT (multi-select) | None selected | Select either or both sources. NASA is daily visible imagery; EUMETSAT provides a separate infrared product. |

The page shows current conditions, the next 24 hours and seven daily forecasts from [Open-Meteo](https://open-meteo.com/en/docs), plus separate Radar and Satellite tabs. Saved places can be switched without changing the map providers. The header and screensaver reuse the same forecast cache. Forecasts refresh at most once per 30-minute cache interval during normal visible use; a manual retry is still subject to request limits.

Maps show the active provider, product and frame time. Enabling multiple providers shows source chips in each map tab; switching is explicit and loads only the active source. Radar and satellite maps stay centred on the selected location. Zoom in and Zoom out change the area around that location; zoom controls and available map animations work with the remote or touch. **There is no automatic provider switch**: on failure, retry or choose another provider yourself. A service error, missing coverage and a blank precipitation overlay do not all mean “no rain”. Previously loaded images may remain visible with their cached status; offline access is limited to already loaded map extents and frames. Cache files may be evicted by Android. Location search, forecasts and maps use the internet when weather is enabled. “Local network only” restricts media-server connections and can remain enabled. Disabling weather cancels active requests and prevents new ones.

Provider documentation: [RainViewer](https://www.rainviewer.com/api/weather-maps-api.html), [DWD](https://geoportal.dwd.de/), [NASA GIBS](https://nasa-gibs.github.io/gibs-api-docs/), [EUMETView](https://user.eumetsat.int/data-access/eumetview/resources). Radar availability varies by region. Satellite imagery and model forecasts are different products and keep their own timestamps. The app displays the attribution with each source.

A weather-only fullscreen **Media3 image player** can be opened from the Radar/Satellite map controls. It uses the common video-player OSD design (title, date/time, clock, accent seekbar, badges, icon controls, fade and TV/phone navigation) over the centred map, with time-seeking, previous/next image, pause, repeat and zoom in/out. Multiple explicitly enabled sources are selected in the standard right-hand source panel. The matching right-hand info panel shows the actual image timestamp, product, frame count, zoom, approximate width, manifest refresh time, coverage/cache warnings, legend and source credits. The normal video/audio rendering and configuration panels, mini-player, playback service and Continue Watching do not apply. Each composite PNG is loaded on demand through the existing weather repository, never downloaded at boot. Leaving or hiding the player cancels pending weather playback image requests. TV screensaver activation is suppressed while this fullscreen viewer is active.

Weather preferences, saved places, menu/display switches and all explicitly selected providers are included in settings backups and preference transfers. Existing single-provider settings and backups remain supported. Older backups without a weather field preserve the receiving device's choices. Forecasts and map images are cache data and are not transferred.

Weather, map and location-search failures use the app's shared feedback components. Cached data stays visible alongside a compact status card; missing coverage is informational. Retry controls stay mounted while loading, and the map page scrolls so all controls remain reachable. Automatic refresh failures stay on their page. An explicitly retried operation can send one normal app notification if it finishes with an error after its view has been hidden; cancelled or superseded attempts never notify and weather feedback does not interrupt playback.

---

## 4. Media sources & accounts

### 4.1 Plex

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Enable Plex | On / Off | On | Hides Plex; servers and credentials are kept. |
| Sign in / Sign out | plex.tv/link code with QR | — | Account link. |
| Saved servers | List; remove | — | Active server marked ●; WOL badge when a MAC is set. |
| Search for server | Action | — | LAN discovery ("Found on LAN"). |
| Server IP · Port · Access token (optional) | Text | Port 32400 | Manual connection. |
| Use HTTPS | On / Off | Off | For reverse proxy or TLS. |
| Use secure address | Action | — | Offered after sign-in when the server has a plex.direct HTTPS address. |
| Test connection | Action | — | Checks address and token. |
| Choose server at startup | On / Off | On | Only used with several saved servers. |
| Local network only | On / Off | On | Limits media connections to the LAN. Off shows a cleartext warning if HTTPS is off. |
| Automatic refresh | Off, 30, 60, 120 s | 60 s | Reloads Plex Home and the visible library. |
| Theme music | On / Off | Off | Plays the title theme on detail pages. |
| Theme music volume | 20, 40, 60, 80 % | 40 % | Shared by Plex, Jellyfin and Emby. Shown when theme music is on. |
| Libraries | Show / hide per library | All shown | Library sections in menu and Home. |

### 4.2 Jellyfin and Emby

Both pages have the same controls.

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Enable Jellyfin / Enable Emby | On / Off | Off | Integrates libraries, search, Home and playback. |
| Saved servers / Search for server | List, LAN discovery | — | Switch or remove servers. |
| Server IP · Port | Text | 8096 | Manual connection. |
| Base path (optional) | Text, e.g. `/jellyfin`, `/emby` | Empty | For reverse proxies. |
| Use HTTPS | On / Off | Off | Reverse proxy or TLS. |
| Username · Password | Text | — | Sign in / Sign out. |
| Test connection | Action | — | |
| Theme music | On / Off | Off | Same as Plex. |
| Libraries | Show / hide | All shown | |

### 4.3 TVHeadend

| Setting | Options / values | Default | Engines | Description |
| --- | --- | --- | --- | --- |
| Enable TVHeadend | On / Off | Off | — | Live TV, guide, recordings and timers. |
| Server address · Port | Text | Port 9981 | — | |
| Username · Password | Text | — | — | Account needs rights for guide, live TV and recordings. |
| Stream profile (optional) | Text | Empty | — | TVHeadend stream profile name. |
| Use HTTPS | On / Off | Off | — | |
| Test connection | Action | — | — | |
| Submenu items | Live · Guide · Recordings · Timers | All | — | |
| Show Live TV on the home screen | On / Off | On | — | |
| TVHeadend player | Media3 · VLC · MPV | Same as the global player until changed | — | Default renderer for live TV and recordings; can also be changed in the player. |
| Deinterlacing | Off · Automatic · On | Off | VLC, MPV | Media3 shows a hint only. |
| Method | See [7.5](#75-deinterlacing) | Automatic | VLC, MPV | Separate saved method for VLC and for MPV. |
| Live TV · Audio and video by width | Editor | — | All | Separate audio/video presets for live channels per source width (opened from *Default player*). |

**Recordings and timers** (TVHeadend, Jellyfin, Emby): every row has its own **Info**, **Edit** and **Delete** buttons next to it; the detail dialog offers the same. Deleting a recording or cancelling a timer asks for confirmation (Back is focused first). Failed recordings are deleted, not cancelled. **Edit** sets padding before/after the programme; on TVHeadend also the priority and, for series timers, Active/Paused (TVHeadend: 0 minutes means the DVR profile's padding). Plex timers cannot be edited.

**Artwork:** rows and dialogs show the recording's own image, else its fanart, the guide programme it came from, art found by exact title on TMDb (only with a TMDb key; loaded without server credentials) and last the channel logo. Jellyfin/Emby also use thumb and series images.

### 4.4 SmartTube (YouTube)

| Setting | Options / values | Default | Devices | Description |
| --- | --- | --- | --- | --- |
| Enable SmartTube | On / Off | On | All | Module in navigation and search. |
| Sign in to SmartTube | Device code at yt.be/activate, QR code | — | All | The QR code and the browser link open youtube.com/activate with the code already filled in; the code stays on screen for typing it at yt.be/activate. The TV shows the QR dialog here and on the YouTube page. Phone: the link also copies the code. Works without sign-in as guest. |
| SponsorBlock | On / Off | On | All | Skips identified sponsor segments. |
| Automatically play next video | On / Off | Off | All | Plays the first suggestion when a video ends. |
| Visible sections | Home, Subscriptions, History, Playlists, Shorts, Music, News, Gaming, Live, Kids | All | All | Sections shown in the module. |
| Maximum video resolution (Media3) | Auto, 720p, 1080p, 1440p, 2160p | Auto | All | Quality and codec are chosen in the player from the available tracks. |
| Connection (Media3) | Classic (OkHttp) · Play services (Cronet) · Android (built-in) | Classic | All | Network engine of the Media3 player. Also in the player: Video › Stream; a change there reopens the video at the current position and is kept. |
| Buffer size (Media3) | Small (30 s) · Medium (50 s) · Large (3 min) | Medium | All | Like the original client; also under Video › Stream in the player. |
| Allow linking with the YouTube app | On / Off | Off | TV | "Watch on TV": phones open, pause, seek and stop videos here. Then "Show TV code" / "Unlink all phones". |

Channel directories offer channel-appropriate sorting (provider order or title), with no video filters or duration sort. In mixed results, video filters apply only to videos and keep channel tiles visible. Videos inside a channel retain their usual filters and sorting; saved video preferences are kept when visiting channel directories.

The **New videos** label on a channel card means YouTube/SmartTube reports new content for that subscription. It is not an online or live status for the channel. Running and scheduled live videos have their own labels on the individual video.


### 4.5 Radio (Radio Browser)

Radio is Ambient TV's built-in internet-radio system, powered by [Radio Browser](https://www.radio-browser.info/). Enable **Radio** under *Media sources & accounts*: no server, account or API key is needed. Radio can be the only configured media system.

- Browse **Popular**, **Favorites**, **Recently played**, **Genres**, **Countries** and **Languages**, with paged station lists, A–Z browsing and remote/touch navigation.
- Find stations on the Radio page or in global search. Station names, logos, country, codec and bitrate appear when provided by the catalog. Favorites use stable station IDs; listening history remains device-local.
- Playback uses the shared audio-only player/OSD and background media session, with live metadata, previous/next for the active list and bounded reconnect attempts. Live radio has no seekable timeline.
- Station lists and categories are cached and revalidated as necessary. Saved favorites remain visible if the catalog is unavailable; playback still requires a reachable audio stream.
- Radio activation and favorites are included in settings backups. Android Auto supports Radio favorites, recent, popular and category browsing. See the [Radio implementation notes](RADIO_BROWSER_INTEGRATION.md).

### 4.6 Trailers

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| TMDB key or read token | Text; Check and save / Remove API key | — | Key from themoviedb.org; no sign-in. |
| Enable trailers | On / Off | On | Trailers on detail pages and trailer rows. |
| Preferred trailer language | Device language · Deutsch · English | Device language | |

### 4.7 DLNA

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Servers | Search and add | — | UPnP/DLNA media servers on the LAN. Optional Wake-on-LAN per server (MAC, auto-wake before browsing, wake now). |

### 4.8 Files

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Show Files in menu | On / Off | Off | Local folders, SMB, NFS, WebDAV and SFTP without a media server. |
| Open sources and files | Add folder · Add NAS | — | Local: Android folder picker with persistent read access. NAS: SMB (share, domain/workgroup, user, password) (SMB 2/3 or, explicitly, legacy SMB1) or NFSv3/NFSv4.0 over TCP (UID/GID). WebDAV over HTTP/HTTPS with Basic or Digest authentication and SFTP with a password or SSH key are also available. Optional Wake-on-LAN per source. |
| Submenu items | Files entries (Browse, Favorites, Recently opened, Continue watching) | All | Shown when Files is on. |

Files play through the shared player (Media3/VLC/MPV) via a local HTTP bridge. Not supported: NFS Kerberos, NFSv4.1+ sessions.

#### Music in Files/NAS
In folders with music the app reads the tags in the background (MP3/ID3v2, FLAC, M4A/ALAC/AAC; up to 300 files per folder) and shows titles with track number and artist. When most files carry a track number, the folder is sorted as an album by disc and track – playback follows that order. A cover (`cover.jpg`, `folder.jpg`, `front.jpg`, `AlbumArt…`) appears with album and artist above the list and in the player. Ogg/Opus, WMA and APE keep showing the file name; embedded covers are not read.

### 4.9 WireGuard / VPN

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Paste a wg-quick config / Load configuration | Text or file | — | Imports one tunnel. Common exports (wg-quick, FRITZ!Box, Mullvad, ProtonVPN, WARP, …) are accepted. IPv4 tunnel. |
| Save config · Test connection · Connect · Disconnect · Remove config | Actions | — | Status: idle, connecting, up, failed. Details show endpoint, address, DNS, allowed IPs, keepalive, MTU. |
| Plex / Jellyfin / Emby / TVHeadend over WireGuard | On / Off each | Off | Shown when a tunnel is imported (on *Servers & Wake-on-LAN* and each system page). Wake-on-LAN for that system also uses the tunnel. |

### 4.10 IPTV (M3U/XMLTV)

Settings › Systems & accounts › **IPTV**: any number of M3U playlists (http/https) with an optional XMLTV guide (`.xml` or `.xml.gz`; empty = the playlist's `url-tvg`) and an optional user agent. Channels, groups, logos, `tvg-chno` and `#EXTVLCOPT` user agent/referrer are used. Each playlist appears in the menu under **IPTV** with Live and Guide and uses the Live TV views and player. The playlist is cached for 6 h, the guide for 12 h (offline, the last loaded playlist is used). Addresses are stored encrypted and are only part of backups that include credentials. No recordings/timers.

---

### 4.11 Monogram (Telegram media)

**Availability:** Full releases ship Monogram. On Modular, install the Monogram system library first. Monogram needs your own Telegram API credentials and activation. Developer/debug builds may omit it. This is GPL-3.0-only; see the [setup guide](../README.md#monogram-setup-telegram-media) and [technical integration notes](monogram-integration.md). Playback compatibility depends on the selected renderer, media format and device.

| Setting | Options / values | Default | Devices | Description |
| --- | --- | --- | --- | --- |
| Enable Monogram (internal system key: Telegram) | On / Off | Off | All | Exposes private channel media only after Telegram authorization. |
| API ID + API hash | Number + masked 32-character hexadecimal hash | Empty | All | Create a Telegram API application at [my.telegram.org/apps](https://my.telegram.org/apps). Both fields are available while Monogram is disabled, and are stored together in encrypted preferences (never compiled into APKs). |
| Save API credentials | Action | — | All | Validates ID/hash and resets the unsigned native client. To change them, sign out first. |
| Monogram account: QR sign-in | Scan and approve from Telegram's Devices page | — | TV | The code is a Telegram `tg://login` token. Requires another already signed-in device. |
| Monogram account: phone code | International phone number; request/confirm/resend code | — | TV, Phone | The phone route works without scanning your own screen; an optional two-step verification password is requested when required. |
| Account status / Sign out | Connected account · Sign out | Signed out | All | The account/catalog/menus become active after authorization; sign-out revokes private access and cache. |
| Submenu TV chips and Home rows | Recent media · Channels · Videos · YouTube links · Music & audio · Photos | All six allowed | All | Each category can be selected independently in the Home editor and in the system menu. |
| Layout and cards | Rows · Grid · List · Info list | Rows | All | SmartTube-style 16:9 cards with channel avatar/name, post date and runtime; bounded lazy paging (rows sideways; Home loads further sections while scrolling), focus restore. |
| Post details / YouTube | Full post caption and YouTube thumbnails | — | All | Link-only or mixed photo/video posts expose each YouTube URL; linked videos open with SmartTube's normal selection behavior. |
| Player and channel OSD | Media3 · VLC · MPV; channel avatar, join/leave | Global player choice | All | MTProto byte-range streaming and shared OSD. Compatibility varies with renderer and device. |

**Backups:** Ordinary settings backups include Monogram layout, system name, TV chips and Home rows. Only the encrypted *Export with credentials* includes API ID/hash. Native Telegram sessions, login codes, passwords, private media and thumbnails never travel across devices. Monogram GPL and Telegram API license/terms review are required before distributing opt-in binaries.

---

### 4.12 RomM (game server)

Settings › Media servers › **RomM** (also in the add-system catalog and the first setup): the games of your own [RomM](https://romm.app) server, in their own menu entry with **All games**, **Favorites**, **Recently played** and RomM's platforms under the names given on the server. Only platforms a core in this app plays are listed (the same consoles as for local games); entries without a file on the server (RomM's physical-only games) are left out.

| Setting | Options / values | Default | Devices | Description |
| --- | --- | --- | --- | --- |
| Use RomM | On / Off | Off | All | Shows the server's games in the menu and plays them in the game player. |
| Address | As in the browser (`http://nas:8080`, `https://games.example.com/romm`) | Empty | All | A pasted `/api` is removed. Requests follow *Local network only* and WireGuard routes like every server. While signed in the address is shown but fixed: a sign-in is never sent to another address; signing out frees the field. |
| Sign in with code | QR code + code | — | TV, Phone | RomM 5: a signed-in phone approves this device (device authorization). The app gets its own device token; no password is stored. |
| Other sign-in | Pairing code or client token (RomM 4.8+); user name and password (any version) | — | All | Token and password are kept in encrypted preferences and never exported. |
| Check connection / Reload library / Sign out | Actions | — | All | Signing out removes the device's copy of that server's library list. |

**Library:** the game library's own screen parts: header, section chips, sort bar, view options and grid/list/rows. View, columns, rows, title style and sort are the same settings as for local games. The library list is kept on the device per server, so menus and the library open at once and stay usable offline; opening RomM reads the server again when its copy is older than 10 minutes (and **Reload**). Detail page with RomM's cover, screenshot, summary, genres, players, developer and publisher.

**Playing:** RomM games start in the same game player with the same OSD, panels, controller layouts, cores, core options and picture settings (these belong to the system and core, not the source). The game (one file, or RomM's ZIP of a multi-file/multi-disc game) is downloaded into the game cache (4 GB, oldest removed first) and opened from there without the server next time.

**Server-managed data:** for RomM games firmware, in-game saves and save states are the server's; local games keep theirs on the device as before. Before a game starts the device's copy is matched to the server: the platform's firmware from RomM (checked by MD5; firmware removed on the server is removed here; core support folders such as fonts come from the shared system folder, firmware never does), the newest in-game save (`.srm`) and all save states. Every save, rename, deletion and the automatic state on leaving go back to the server. States keep their kind, number, label and core build in their file name on the server, so any RomM version keeps them and states of another core build stay marked; other clients' states are left alone. The game's Info panel shows where they stand (on the server, sending, waiting for the server). Without a connection the last copy is played and the changes are sent once the server answers. A required firmware file missing in RomM is named at the start.

**Core data:** what a core writes into the save folder by itself (memory cards, a console's NAND, PSP SAVEDATA, backup RAM) belongs to the game that was running when it changed. It goes to RomM as `ambient-data.zip` among that game's saves, with each file's date; before a game starts, files from its archive replace the device's copy only where the archive's copy is newer. Caches, logs and core settings stay on the device; an archive over 64 MB is not sent.

**Favorites:** marking a RomM game as a favorite shows at once and goes to the user's own **Favorites** collection on the server (created like RomM's web interface does when it is missing); opening RomM brings that collection back, so favorites marked in RomM or on another device appear here too. Without a connection the change waits for the server. Playing a game also sets its *last played* in RomM, so Recently played follows the player across devices and other RomM clients.

**Home and search:** the Home editor offers RomM's **Recently played games**, **Favorite games** and **All games** as rows with the same cards as local games; the global search lists matching RomM games. Both read the library list on the device and never wait for the server.

**Offline:** RomM counts as a server like Plex, Jellyfin or TVHeadend: if its machine is offline, every service on it is shown offline.

---

### 4.13 Moonlight (PC game streaming)

Stream games from a PC running Sunshine (or a compatible host) with the built-in Moonlight engine.

| Item | Description |
| --- | --- |
| Find PC | Searches the local network; PCs already added are shown as found. A missing "local network" permission or no Wi-Fi is named; "No PC found" when nothing answers. Manual entry by address. |
| Pairing | Enter the shown PIN on the host. Outside the home network the app says so right away instead of waiting; timeouts and TLS failures get their own messages. |
| Library | Apps and games of each host as cards shaped by the host's artwork (square icons, 16:9 banners or 2:3 box art). |
| Streaming quality | Resolution, frame rate, video codec, bitrate and audio channels per host. |
| Touch control (phones) | Mouse at your finger (default): tap clicks, drag holds the left button, long press right-clicks · Trackpad: relative movement scaled to the stream, tap-and-a-half drags, double tap double-clicks · both: two-finger tap right-clicks, two fingers scroll · Native touchscreen: needs a virtual touchscreen on the PC. Set per host in the player menu and quality settings. |
| Orientation | Phones follow rotation (portrait included) with the Ambient background around the picture; the TV stays landscape. |
| Start errors | A refused start (for example no display or encoder on the host) or a lost host is explained instead of a bare error code. |

Controllers, keyboard and mouse are passed to the host. Technical notes: [MOONLIGHT_INTEGRATION.md](MOONLIGHT_INTEGRATION.md).

### 4.14 X

X shows videos, GIFs and photos from your account in read-only mode. Media can appear in Home rows and search. Before sign-in the app explains the unofficial access and possible account restrictions. See [setup and supported features](x-integration.md).

## 5. Devices & network

### 5.1 Phone & devices

| Setting | Options / values | Default | Devices | Description |
| --- | --- | --- | --- | --- |
| Allow connections on this TV | On / Off | Off until paired | TV | Paired devices can connect while the app is open. Optional background availability needs "display over other apps". |
| Pair phone / Connect to TV | Action | — | TV / Phone | QR code or eight-character code. See [§12](#12-phone-tablet-and-tv-together). |
| Remote control · Open playback · Disconnect remote | Actions | — | Phone | Shown while connected. |
| End control | Action | — | TV | Ends the current remote session. |
| Restore previous TV settings | Action | — | TV | Shown after an imported transfer created a recovery backup. |

### 5.2 UPnP receiver

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Offer as player in the network | On / Off | Off | Apps such as BubbleUPnP, Web Video Caster or VLC can send video and music. Needs local network permission. |
| Name visible on the network | Text | Device name | |
| Ask before playing | On / Off | On | Asks on the TV the first time a device plays. Shown when the receiver is on. |
| Forget allowed devices | Action | — | Shown when the receiver is on. |

### 5.3 Servers & Wake-on-LAN

Services on the same computer are grouped by host or MAC address: Plex, Jellyfin, Emby, TVHeadend, NAS and DLNA. A shared MAC address can be applied to the services in a group; connection details remain separate for each service.

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| MAC address for automatic wake-up | Text; Find MAC address / Verify MAC | Empty | |
| Wake automatically on start | On / Off | On | TVHeadend: wakes when unreachable and waits. |
| Test connection · Wake now | Actions | — | |

For all systems together, at the end of the page:

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Wake-on-LAN retries | Off · 1× · 2× · 3× · 5× | 2× | If the server has not answered when the wait time runs out, new packets are sent and the wait starts again, at most this many times. Applies to Plex, Jellyfin, Emby, TVHeadend, NAS sources (SMB, NFS, WebDAV, SFTP; each cycle uses the source's own wait time) and DLNA; the quick check when the app returns is never repeated. |

**Per server (machine):** every computer gets one settings block for all its services: **Name** (empty uses the name the media server reports), **Wake up** — When the app starts · When I open something on it · Only by hand (needs a MAC address) — one shared wake for all services on it, **Reach through VPN**, and the **wait time** after waking (wake packets repeat within it). A wake started by one service is shared by all; services without their own automatic wake wait for it instead of reporting offline. When adding Plex, Jellyfin, Emby, TVHeadend or a NAS, **Use an existing server** reuses a known machine next to LAN search and manual entry. On the details page of a sleeping server, **Play when ready** wakes it and starts playback once it answers.

### 5.4 Android Auto (audio)

On supported Android Auto hosts, Ambient TV is an **audio media browser** using the standard driver-safe car interface. It includes Radio Browser (favorites, recent, popular and categories), configured IPTV/TVHeadend **radio** channels, Plex/Jellyfin/Emby music libraries, DLNA audio and local/SMB/NAS audio files. Browsing and voice search are available where supported by the host. Previous/next, playback metadata and notifications use the shared media session.

**Video titles and TV-only channels are not exposed in Android Auto.** There is no custom driving-time video UI. See the [Android Auto integration notes](ANDROID_AUTO_AUDIO.md).

---

## 6. Playback settings

### 6.1 Default player

| Setting | Options / values | Default | Shown when / Description |
| --- | --- | --- | --- |
| Keep playing in the background on Back | On / Off | Off | On: Back leaves fullscreen and playback continues (Media3, MPV and VLC, including SmartTube, Monogram and Live TV; on phones audio keeps playing). Off: Back stops the video, livestreams included. Open player menus close first. |
| Default player | Media3 · VLC · MPV | Media3 | Default player for video sources including Plex, Jellyfin, Emby, SmartTube and Monogram. Automatic starts with Media3. Saved title and resolution choices take precedence where supported. TVHeadend can override the global setting. |
| Saved playback settings | Overview | — | Shows saved per-title and per-width audio/video presets. |
| Live TV · Audio and video by width | Editor | — | Live-only presets per source width. |
| Automatic display switching | Off · Always · On start / stop · On start | On start / stop | Shown when the display reports more than one mode. Between two items (next episode, autoplay, playlist, channel change) the display does not return to the menu mode: an equal mode stays, as does one that already shows the next item without judder (same resolution, 1× or allowed 2× its frame rate, e.g. 25 fps on 50 Hz); otherwise one direct switch. |
| Show display changes | On / Off | Off | Short notice on resolution or refresh-rate change. |
| Allow double refresh rates (24→48, 30→60, 50→100, 60→120 Hz) | On / Off | On | Uses 2× when the display lists that mode, including 100 and 120 Hz. 25 fps stays at 50 Hz when both 50 and 100 Hz exist. |
| Prefer double refresh rate (30→60 Hz even with a native 30 Hz mode) | On / Off | On | Smoother menus during playback; off picks the native rate first. 100/120 Hz still need "Allow 100/120 Hz". |
| Allow 3:2 pulldown (24→60 Hz) | On / Off | On | |
| Display mode | Auto · video resolution + Hz · Auto · full display resolution + Hz · System default · fixed modes | System default | Picking an Auto mode turns switching on (start/stop) if it was off. |
| Allowed display modes | Mode list | All supported modes | Limits automatic switching. |

### 6.2 Subtitles

Applies to every player.

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Subtitle mode | Subtitles off · Forced only · Full subtitles | Subtitles off | |
| Subtitle language | Automatic, de, en, fr, es, it, pt, nl, pl, tr, ru, … | Automatic | Automatic follows the preferred audio language, or the app language. |
| Fallback language | None – subtitles off, or a language | None | |
| Full subtitles for foreign-language audio | On / Off | Off | Full subtitles when the audio is not your preferred language. |
| Forced subtitles in app language | On / Off | Off | Forced subtitles in the app language, even with mode Off. |

Per playback: subtitle track and **Subtitle delay** (±100 / ±500 ms steps, remembered per title) in the player.

**Online subtitles (OpenSubtitles.com):** with your own API key (Settings › Playback › Subtitles, optionally an account for more downloads) the subtitle panel offers **Search subtitles online** for movies and episodes in direct play. It searches by IMDb id, title/season/episode and, for files, the file hash (exact matches first), in your subtitle languages or all. The chosen subtitle is loaded and selected right away.

**Subtitles next to the video file** (Files/NAS and DLNA): `.srt`, `.ass`, `.ssa` and `.vtt` files whose names start like the video are offered as subtitle tracks – in the same folder, in a `Subs`/`Subtitles` folder or in `Subs/<video name>/`. Language, “forced” and “SDH” are read from the name (e.g. `Movie.de.forced.srt`, `Movie.German.srt`, `Movie.pt-BR.vtt`). DLNA servers provide subtitles as subtitle resources or `sec:CaptionInfoEx`.

**Look** (Settings › Playback › Subtitles › Look): size, colour, edge (outline, shadow, none), background, bold and position, with a preview. It applies to text subtitles (SRT, WebVTT, text tracks) in every player. ASS/SSA subtitles always keep their own fonts, colours and positions.

**Sync automatically** (subtitle panel): a loaded subtitle file, e.g. from OpenSubtitles, is laid onto a text subtitle the server has for the same title. The cue timelines are matched (shift up to ±90 s and frame rates 23.976/24/25), the file is rewritten with the found timing and loaded again, so it works in Media3 too. Without a clear match nothing changes.

### 6.3 Intros, credits & next up

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Skip TV show intros | Off · Show button · Automatic | Show button | Uses the server intro marker. |
| Skip credits | Off · Show button · Automatic | Show button | Uses the server credits marker. |
| Show Next Up | On / Off | On | Episodes and collection items from Plex, Jellyfin and Emby. |
| Show before the end | 10, 20, 30, 60 s | 30 s | Shown when Next Up is on. |
| Minimalist Next Up dialog | On / Off | Off | A compact card with the next title, a countdown and Play/Close instead of the preview with artwork. Autoplay and "Still watching?" work as before; the card waits while the controls, a panel or seeking are in use. |
| Automatically play series episodes | On / Off | Off | |
| Automatically continue collections | On / Off | Off | Next movie in the collection order. |
| Ask "Still watching?" after | Off, 2, 3, 5 changes | 3 | Shown with an autoplay option on. |
| Confirmation timeout | 10, 30, 60, 120 s or unlimited | 60 s | Only when still-watching confirmation is enabled. |

**Independent Next Up settings:** The table applies to Plex, Jellyfin and Emby together. SmartTube and Monogram each have a separate Next Up group in their system settings, with enable, overlay, minimalist dialog, lead time, autoplay, still-watching and confirmation timeout. SmartTube defaults to no confirmation; Monogram defaults to three advances. Existing shared preferences are seeded once on upgrade and then stored independently. Backups and TV sync transfer the new groups separately.

In the Next Up overlay, the autoplay switch sits at the left of the bottom action bar next to Close. Play now / Continue stays at the right and receives the initial focus. Long labels and the optional Skip credits action wrap onto another line when needed; the header contains only the title and countdown/status. **Close** only hides the overlay: with autoplay on (even if just switched on in the overlay), the next item still starts at the end; switch autoplay off to prevent that. If the overlay lacks focus when a very short video starts, the first direction or OK key moves into it.

### 6.4 Seek & resume

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Best version for this display | On / Off | On | Picks the version whose resolution fits the TV. |
| Up/Down seek jump | 15, 30, 60, 90, 120 s | 60 s | Seek buttons and Up/Down during playback. |
| Rewind after a pause | Off · 3 · 5 · 10 · 15 · 30 s | Off | Replays the last seconds when continuing after a user pause. |
| Minimum pause duration | Always · 5 · 10 · 30 s · 1 minute | 10 s | Shown when pause rewind is enabled. Shorter pauses continue at the same position. |
| Rewind when resuming a video | Off · 5 · 10 · 15 · 30 · 60 s | Off | Starts a previously watched video before its saved progress, clamped to the beginning. |
| Mark watched from | 70 · 75 · 80 · 85 · 90 · 95 · 100 % | 90 % | A video counts as watched once playback reaches this point (reported to Plex, Jellyfin, Emby and DLNA and to the Android TV launcher). |
| Discard resume near the end | Off · 2 · 5 · 8 · 10 · 15 · 20 % | 8 % | No resume point is kept in the final percentage of a video. Both defaults follow Kodi: between them (90–92 %) a title is watched but can still be resumed. SmartTube keeps YouTube's own rules. |
| Player controls display time | 3, 5, 8, 15 s | 5 s | How long the OSD stays without a key press (all players, also after a channel change). |
| Network buffer | Small · Medium · Large | Medium | Read-ahead for Media3 (15–30 s / default / 60 s–3 min), MPV (32 MiB·10 s / 64 MiB·20 s / 160 MiB·60 s, 96 MiB on low-RAM devices; only outside the home network) and VLC (0.8 / 1.2 / 3 s). Live timeshift keeps its own values; SmartTube has its own buffer size. Applies to the next playback. |

**Left/Right** in the player: a short press jumps 5 seconds; held, the preview moves faster the longer the key is held, and the player seeks once on release (all players, SmartTube and recordings included). Up/Down keep chapters and the fixed jump.

**Seek & resume** is available under *Settings → Playback* and in Playback settings for seekable videos. Values apply globally to every renderer. The panel summary shows the seek step and only active, available rewind options; pause rewind and saved-progress rewind are independent. A saved point at 24:30 with a 10-second rewind starts at 24:20. Play from the beginning and explicit chapter or time selections retain their chosen start.

Pause rewind runs once when you intentionally continue playback. Seeking during a pause keeps your selected position. Opening the OSD, switching between mini-player and fullscreen, reconnecting, changing renderer, buffering and technical pauses do not trigger another rewind. Music is excluded. Live TV offers pause rewind only when timeshift can actually seek, bounded by the available buffer. Recordings can also resume saved progress with rewind.

Live TV: every channel change shows the OSD with the new channel; while it is only open for that, Up/Down keep changing channels. Started from Live TV or the guide, next/previous channel stays within that view's filtered, sorted list.

### 6.5 Picture profiles

Picture filters (scaling, sharpening, denoise, HDR, color) are set during playback in the player panel ([§7](#7-player-panel-during-playback)). This page holds the renderer output defaults.

| Setting | Options / values | Default | Engines | Shown when / Description |
| --- | --- | --- | --- | --- |
| Profile for player | Media3 · VLC · MPV | Current default player (Media3 when Automatic) | — | Which engine's defaults are edited. Does not change the default player. |
| Motion smoothing (SVP) available | On / Off | Off | MPV, VLC | Off hides SVP in the player. SVP also needs playback performance "Maximum performance". |
| MPV video output | Automatic · Android Surface (direct) · OpenGL (image filters) · Vulkan | Android Surface (direct) | MPV | Direct has no filters; OpenGL and Vulkan allow processing. Vulkan only when the device check passes. |
| MPV video decoder | Automatic (hardware) · MediaCodec (hardware) · Vulkan Video (hardware) · CPU (software) | Automatic (hardware) | MPV | Vulkan Video needs output Automatic or Vulkan and device support. |
| VLC video output | Automatic · Android output (Surface / OpenGL ES) · Vulkan | Automatic | VLC | Vulkan needs Vulkan 1.1+, timeline semaphores and Android presentation. |
| Vulkan checks · selected player | Status + "Recheck device and modules" | — | MPV, VLC | GPU, modules, output, decode profiles, last attempt in this session. |

Media3 uses the normal Android path and has no Vulkan output.

### 6.6 Audio profiles

Audio settings are stored per output profile: **TV**, **HDMI / AVR** and **Headphones**. "Auto (current output)" picks the profile from the active route. Values are defaults for the next playback; the player panel edits the same profile.

| Setting | Options / values | Default | Engines | Shown when / Description |
| --- | --- | --- | --- | --- |
| Passthrough for library & live playback | On / Off | Off | All | Sends Dolby and DTS straight to TV or receiver if the device supports it. This is the "Source default" for Audio output. |
| Profile for player | Media3 · VLC · MPV | Current default player | — | Shows only options the engine supports. |
| Audio profile | Auto (current output) · TV · HDMI / AVR · Headphones | Auto | All | |
| Audio output | Source default · Automatic · PCM · Prefer passthrough | Source default | All | Auto uses passthrough only when no PCM effect is active. Formats the output does not confirm stay on the device (DTS core, local AC3 or PCM). |
| Bitstream format → Allow passthrough | AC3, E-AC3, DTS, DTS-HD, TrueHD: on/off each | All on | M3, MPV | Shown when passthrough is possible and the output confirms a format. DTS-HD on also turns DTS on. VLC switches passthrough for all formats together. |
| Audio conversion | Locally on this device · By the media server | Locally | All | Where unsupported audio is converted. Sources without a transcoder always convert locally. |
| Audio fallback | Automatic · PCM only · Off | Automatic | All | Automatic converts to AC3 (up to 5.1, no Atmos). PCM only avoids AC3; server conversion then requests AAC. |
| Audio delay | −2000 … +2000 ms; Reset to 0 ms | 0 ms | All | Positive: sound later. |
| Channel output | Automatic · Stereo · Mono · Left on both speakers · Right on both speakers · 5.1 · 7.1 | Automatic | M3, MPV | Hidden for VLC. |
| Synthetic upmix | On / Off | Off | M3, MPV | Stereo to a fake 5.1. Shown when the output reports ≥ 6 PCM channels. |
| Keep downmix volume | On / Off | Off | M3, MPV | |
| Night mode | On / Off | Off | All | VLC needs Android DynamicsProcessing; otherwise hidden. |
| Dialogue boost | 0–6 | 0 | All | Lifts the speech band. |
| Volume normalization | On / Off | Off | M3, MPV | Not available through VLC. |
| ReplayGain | Off · Track · Album | Off | MPV | Needs ReplayGain metadata. |
| Equalizer · Apply sound preset | Flat · Speech · TV · Headphones | Flat | All | Preset sets preamp and 10 bands. |
| Preamp | −12 … 0 dB | 0 dB | All | Shown when EQ is on. |
| Frequency band / Band gain | 60 Hz … 16 kHz (10 bands), −12 … +12 dB | 0 dB | All | Shown when EQ is on. |
| Preferred track role | Automatic · Main audio without commentary · Original audio · Commentary · Audio description | Automatic | All | At next stream start; manual choice is kept. |
| Preferred channel count | Automatic · Stereo · Surround | Automatic | All | |
| Reset this audio profile | Action | — | All | |
| Preferred audio language | Automatic + languages | Automatic | All | |

Sound and EQ effects are PCM-only. They stay saved but are suspended during passthrough and DTS core, and active for PCM and local AC3.

**Fallback chain:** when an output does not start, the player steps down by itself, each step after at most about 5 s: passthrough → AC-3 encoding (outputs that take only stereo PCM, with AC-3 encoding on) or PCM (multichannel where the output takes it) → stereo PCM → the source's own fallback (Plex/Jellyfin/Emby: audio conversion on the server or another player such as Media3; YouTube: Media3; live TV: its recovery). A bitstream that failed on an output is remembered for that output for 14 days, also across restarts, so the next title starts directly on the working route; a soundbar or receiver that announces other formats counts as a new output. A short notice names each fallback.

**Night mode by the clock** (Settings › Audio): in a time window (also past midnight, default 22:00–07:00) every player turns night mode on and lifts dialogue to at least the chosen level. The profile itself is not changed. Switching night mode off in the player keeps it off until the window ends. It switches live during playback and is part of backups and the companion sync.

### 6.7 Audio visualization

| Setting | Options / values | Default | Shown when / Description |
| --- | --- | --- | --- |
| Audio visualization | MilkDrop / projectM · Spectrum · Off | MilkDrop / projectM | For radio, music and other audio-only playback. Stays on unless audio is bitstreamed. |
| Preset change interval | 15, 30, 60, 120, 300 s | 60 s | projectM. |
| Transition | 0, 1, 2, 5 s | 2 s | projectM. |
| Detail level | Economy · Balanced · High | Balanced | projectM. |
| Render resolution | Auto, 720p, 1080p, 1440p, 2160p | Auto (1080p) | projectM. 4K only on 4K displays; Low mode caps at 720p. |
| Allow 4K HDR (experimental) | On / Off | Off | projectM with HDR support; HDR interface Automatic and a resolution above 1080p. |
| Presets | All presets · Favorites only | All presets | projectM. |

### 6.8 Photos

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Slideshow interval | Seconds (3–60) | 6 s | |
| Transition | Crossfade · Slide · None | Crossfade | |
| Ken Burns effect | On / Off | Off | Slow pan and zoom. |
| Shuffle | On / Off | Off | |
| Include subfolders | On / Off | Off | Slideshow and browsing include sub-albums. |
| Show photo info | On / Off | Off | Date, camera and exposure. |
| Sort order | Newest first · Oldest first · Name | Newest first | |

### 6.9 Live TV: timeshift, direct recording and reminders

In Playback settings, **Live TV** sits directly below **Subtitles**. It brings together teletext, HbbTV, timeshift and recording; available controls depend on the channel, source and permissions. Back returns to the settings panel and focuses Live TV again. Teletext subtitles remain in the shared subtitle selector.

**Timeshift** is off by default. Its switch is available in the TVHeadend/IPTV settings, Playback settings and under **Live TV** in the player; changes apply immediately. When timeshift is enabled, its buffer size is also available there. Changing the size restarts the local buffer. Changes are disabled during channel changes and recording playback. Buffer sizes are 512 MB, 1 GB, 2 GB and 4 GB. The initial size is chosen from free device storage; existing settings are preserved.

**Teletext** is decoded by the app itself, so it works the same with Media3, MPV and VLC. In the live player's settings panel, *Live TV → Teletext* opens the pages. Teletext subtitles appear under *Subtitles* in the same selector as regular subtitle tracks: *Teletext · Automatic* prefers a page in your subtitle language, alongside available pages such as 150 or 777 with their language and hearing-impaired label where announced. The choice is kept and shown in the settings panel summary. Selecting teletext disables regular subtitles, selecting a regular track disables teletext subtitles, and *Off* disables both. While the subtitle selector is open, the app also looks for further subtitle pages. Optional OSD buttons (off by default): *Teletext* and *Teletext subtitles* (on/off).

The teletext controls use the same neutral buttons, icons and focus outline as the player. Available page links have small red, green, yellow or blue markers. The page controls offer previous/next page and a clickable **Page 100** field: selecting it opens a numeric keypad, so a remote without number keys can enter any page from 100 to 899. Subpage controls appear only when several subpages are available. Separate tools provide **Home 100**, the received-page list, **Transparent: On/Off** and **Close**. Groups wrap on smaller screens and the page uses the remaining space.

Within the controls, the D-pad moves focus. In the reading area, ▲/▼ changes pages and OK returns to the controls. Number, colour, channel and page keys keep their direct shortcuts. Page changes and transparency keep focus on the control being used; closing the keypad or page list returns focus to its opener.

With Timeshift the app reads along the stream the player gets (no extra traffic, subtitles follow a paused picture); otherwise it opens its own connection to the channel only while teletext or its subtitles are on (TVHeadend uses the same tuner). Needs an MPEG-TS stream (TVHeadend profile "pass", IPTV TS). Every channel is checked briefly at the start: teletext entries and buttons only appear when the stream carries teletext. IPTV without Timeshift is not checked (providers often allow a single connection). Subtitles without Timeshift can appear up to the player's buffer (about 1–3 s) early.

**Red button (HbbTV, experimental):** When the channel announces an HbbTV application, the *Live TV* submenu shows *Red button (HbbTV)*; the remote's red key opens it too. The additional OSD button can be enabled and is off by default. Detection works independently of teletext and reads complete programme and application tables (PMT/AIT), including tables spread across several MPEG-TS packets. Without a detected application, the entry and button stay hidden. The TEXT key opens teletext.

The HbbTV application opens full-screen over the live picture with an HbbTV browser identity, the colour, media and Back keys and the basic OIPF objects; when the application plays its own video (or stops the broadcast), the live programme pauses and continues when the application returns to it or closes; where the application shows the live picture in a smaller window of its menus, the picture is scaled into it (all players). Channel data is not available, so not every service works exactly as on a TV. The first time a notice explains that HbbTV content and usage tracking come from the broadcaster over the internet.

**HbbTV controls:** press Back briefly to go back within the broadcaster's service; hold it for about 0.7 seconds to open the app's controls. The touch controls button opens the same toolbar. It offers **Back in service**, **Home**, **Reload**, **Return to service** and **Close HbbTV**, plus the colour buttons requested by the current application. Colour buttons use neutral surfaces with small colour markers. D-pad and OK operate the service while it has focus, and the toolbar while it is open. Back from the toolbar returns to the service. Two quick Back presses are two navigation steps, rather than an exit shortcut.

Loading is shown explicitly. A failed page offers **Retry** and **Close HbbTV**. The page preparation uses a user agent captured on the WebView thread, so loading can safely convert HbbTV documents to HTML and inject the compatibility functions before the broadcaster's scripts run. Changing channel closes the old service; changing renderer or a timeshift URL for the same channel does not. Old page callbacks cannot control a replacement session.

When enabled, the app buffers the current channel locally. Pause, rewind, fast-forward and **Back to live** work with Media3, VLC and MPV; remote rewind/fast-forward keys use the configured seek step. The player shows the delay behind live and playback time relative to the current programme. Rewinding is limited to the already buffered period.

This applies to TVHeadend and IPTV with continuous MPEG-TS streams; HLS (`.m3u8`) plays without timeshift. The buffer keeps 512 MB of storage free and is deleted when playback ends. TVHeadend's HTSP timeshift is not used.

**Direct recording:** **Enable direct recording** enables recording actions in the player and is off by default. In the **Live TV** submenu, **Record current programme** starts the recording; an existing recording offers **Stop recording**. The feature switch remains accessible with the required server permissions even when current EPG information is missing. The recording action requires a running programme with an event ID. Scheduled recordings and recordings confirmed as active by the server are shown separately; the active indicator appears only for a confirmed recording status. IPTV has no recordings/timers; the local timeshift buffer is not a permanent recording.

**Reminders:** future guide entries offer **Remind me**, even without recording permissions. At programme start or 1, 2, 5 or 10 minutes before, the app shows a **Switch over** prompt and a system notification. Lead-time changes apply immediately; reminders survive app restarts.

---

## 7. Player panel (during playback)

The panel opens from the player's settings button. Changes are remembered for the current video automatically; "Save / load configuration" stores them for all videos or all videos of the same width. Rows hide when the running engine cannot apply them.

**Compact OSD on television:** Playback starts and the first OK opens the shared title/artwork, timing and seek-bar display with its button bar collapsed. Seeking uses the same display with the brief position preview. The clock and technical information follow their existing settings.

| Input | Behaviour |
| --- | --- |
| OK while the OSD is hidden | Open compact controls without also pausing. |
| OK on the seek bar | Play/pause; first confirm and resume an active seek preview. |
| Left/Right on the seek bar | Seek with preview and acceleration while held. |
| Down from the seek bar or channel information | Expand the button bar and restore its last-used action, initially Play/Pause. |
| Up from the button bar | Return to compact controls. Up on the seek bar keeps focus there. |
| Back | Dismiss the OSD; another press during its animation only finishes dismissal. Once fully hidden, *Keep playing in the background on Back* decides. |

Closing an expanded bar slides it down for about 250 ms. Information stops at the compact position, remains briefly and then fades; an already compact display fades directly. New input can interrupt dismissal. The configured OSD timeout applies to controls and seek feedback, and paused playback keeps the OSD visible. Closing a settings panel restores the expanded bar and its originating button.

Live TV without a seekable timeline uses channel information as its focus target. Automatic channel information keeps Up/Down available for zapping until OK claims the OSD. Touch controls retain directly accessible buttons; tapping the timeline still seeks to the selected position.

### 7.1 Playback settings menu

| Entry | Options / values | Shown when |
| --- | --- | --- |
| Video | Opens [7.2](#72-video) | Video is playing. |
| Player | Automatic · Media3 · VLC · MPV | Audio-only items (video items choose it under Video). MPV only when available. |
| Quality | Server/stream qualities | More than one quality. |
| Audio | Audio track + [7.6](#76-audio) | |
| Subtitles | Track, Subtitle delay | |
| Seek & resume | Seek step · Pause rewind · Saved-progress rewind | Seekable videos; live TV offers pause rewind with usable timeshift. |
| Save / load configuration | Save for all videos / for this width, load, reset | Video is playing. |
| Skip TV show intros · Skip credits | Off · Show button · Automatic | Episodes with markers. |
| Visualizer | MilkDrop presets | Audio-only playback. |
| Sleep timer | Off · 15–90 min · At the end of this item · after 5–120 min paused · after 30–120 min without input | Stops playback; does not turn off the TV. |
| Tools | A-B repeat · frame step back/forward · bookmarks · screenshot · lyrics · gapless | Video: A-B, frame step, bookmarks, screenshot. Music: A-B, bookmarks, lyrics, gapless. |
| OSD & Info | Controls · Information | The summary lists only the entries currently offered. |

**OSD & Info:** This shared submenu sits directly below *Tools*. **Controls** opens the *OSD buttons* list and sets the controls display time to 3, 5, 8 or 15 seconds (default 5). The duration takes effect immediately and is saved globally for all players. **Information** contains the *Renderer and codec strip* toggle (on by default). *FPS / refresh rate / resolution* and *Stats for Nerds* appear when the current player provides diagnostics; both overlays apply to the current session. Select the playback renderer under *Video*. **Title & artwork** (also under Settings › Playback) hides the header above the timeline in every player; the seek bar keeps its position. On TV, **Controls** also has **Navigation icon** (on by default): a round icon in front of position and duration shows what the remote keys do right now (paused, chapters, buttons or seeking); off keeps only the pause icon.

**Tools:** The settings panel summary lists only the tools currently offered and uses the same availability check as the submenu. Live TV with video, for example, lists only *Screenshot*; bookmarks appear only for an eligible title. The entry is hidden when no tools are offered. Active A-B repeat is indicated within the list. *A-B repeat* loops between two points for every engine. *Frame step* pauses and shows the previous/next frame. *Bookmarks* are kept per title (up to 30); jump to one or delete one or all. *Screenshot* saves the picture on screen as PNG under Pictures/Ambient TV (not for protected content). *Lyrics* show over the visualizer: timed lyrics follow the song with the sung line highlighted, untimed ones scroll along. They come from Plex lyric streams or Jellyfin; *Search online (LRCLIB)* is off by default and then sends artist, title, album and length to lrclib.net. *Gapless playback* (default on) queues the next song in Media3 when both songs play directly; otherwise songs change as before. Bookmarks show as light ticks in the seek bar, next to the chapter marks.

**Tool buttons:** In the player settings (gear) › OSD & Info › OSD buttons, each player can show the tools directly in the action bar (off by default, like Stats for Nerds and FPS): *Screenshot*, *Bookmark* (sets one at the current position), *A-B* (first press A, second B, third off), *Frame step* (back/forward), *Lyrics* (music) and *Tools* (opens the panel). A button only appears where its tool applies. The list groups the buttons offered for the current player under *Playback*, *Picture & sound*, *Live TV*, *YouTube*, *Tools* and *Information*, omitting empty sections. Each row keeps the button's own icon on the left, shows an eye or crossed-out eye on the right, and states *Shown* or *Hidden*. The whole row toggles visibility.

**Frame drop watchdog:** While picture processing runs (shaders, filters, SVP, Media3 effects, CPU deinterlacing), every engine measures dropped frames after a short warm-up. Above 10% in the test window, playback pauses and asks: *Settings*, *Reduce and continue* (one lighter step, kept like your own picture change for this title: SVP, then sharpening, denoise, deblock, grain, deband, heavy scaler; VLC finally drops software processing or a CPU deinterlacer) or *Keep watching anyway* (remembered for this title and filter set).

**Frame drop overlay:** The video panel keeps the slim, smoothly animated bar. Its label shows the difference from the target frame rate, for example **Δ −2.2 FPS · Target 50**: output is 2.2 frames per second below the intended rate. **Δ 0.0 FPS** means output meets the target; a plus sign indicates output above the target during the sample. The bar is full and green at the target, half full and red at 10% below it. Media3 and VLC measure renderer output over actual elapsed time; MPV estimates the deviation from dropped output frames and marks it with **≈**. The target follows video output, including active frame interpolation, a known deinterlacing cadence, and playback speed. A 24 FPS video therefore still targets 24 FPS on a 60 Hz display. Missing readings, a pause, buffering, or a detected seek show **—** with a neutral bar before measurement restarts. Unknown filter target rates also remain **—**.

### 7.2 Video

| Group | Setting | Options / values | Engines | Shown when / Description |
| --- | --- | --- | --- | --- |
| Player | Choose player | Automatic · Media3 · VLC · MPV | — | Shows why the engine was picked (global default, channel, preset, fallback, Dolby Vision protection). |
| Scaling | Picture fit | Fit to screen · Fill screen · Stretch | All | |
| Scaling | Aspect ratio | Auto · 16:9 · 4:3 · 21:9 | All | |
| Scaling | Zoom level | 100 %, 110 %, 125 %, 150 % and current pinch value | All | Selects the actual zoom value; 100 % resets it. |
| Motion | Playback speed | 0.5×, 0.75×, 1×, 1.25×, 1.5×, 2× | All | Not for live TV. |
| Motion | Motion smoothing | Off · Automatic · adaptive protection · Balanced · High quality | MPV, VLC | SVP available on, playback performance Maximum, progressive SDR, not MPV direct output. |
| Motion | Processing resolution | Automatic · Full · Half (faster, softer) | MPV, VLC | Automatic uses half resolution on slow GPUs (ARM Mali): about four times faster, softer motion. |
| Output | Display mode | Auto · video resolution + Hz · Auto · full display resolution + Hz · System default · fixed modes | All | More than one display mode. |
| Output | MPV video output / MPV video decoder · VLC video output | As in [6.5](#65-picture-profiles) | MPV, VLC | Applies to this playback (live: this channel); restart keeps position. Native HDR forces the direct surface. |
| Filters / Scaling / Picture / Output | Engine options | See 7.3 and 7.4 | per engine | |

### 7.3 MPV image options

Need a GPU output (OpenGL or Vulkan). With "Android Surface (direct)" the filter rows are hidden. Shaders, CPU filters and picture adjustments wait for confirmed SDR.

| Setting | Options / values | Default | Shown when |
| --- | --- | --- | --- |
| Upscaling | Built-in: Bilinear, Bicubic, Catmull-Rom, Mitchell, Hermite, Robidoux, RobidouxSharp, Spline16/36/64, Lanczos, Sinc, Ginseng, Gaussian, EWA Lanczos/LanczosSharp/Lanczos4Sharpest/LanczosSoft/Robidoux/RobidouxSharp, Nearest, Oversample. GPU shaders: NNEDI3 ladder, RAVU Lite r2/r3/r4, RAVU Zoom r3, FSRCNNX 8/16, ArtCNN C4F16/C4F32 (+DS/DN), Anime4K S/M (+Denoise), CuNNy Fast DS, NVIDIA NIS, FSR (EASU + RCAS) | Lanczos | Video is upscaled (or size unknown). Shaders only for SDR. |
| Chroma scaler | Built-ins except Oversample, KrigBilateral | Lanczos | Upscaling. |
| Downscaler | Built-ins except Oversample / EWA Lanczos4Sharpest, SSimDownscaler | Mitchell | Video is downscaled. |
| Anti-ringing | 0–100 | 0 | Up- or downscaling. |
| Sigmoid upscaling | On / Off | On | Up- or downscaling. |
| Smooth color bands | Off · Light · Medium · Strong | Medium | GPU output. |
| Sharpening | Off · Standard sharpening: Light, Medium · Shader sharpening: AMD CAS, Adaptive Sharpen | Off | SDR; with NIS/FSR the row is replaced by a note on their integrated sharpening. |
| Denoise · HQDN3D | Off · Light · Medium | Off | SDR. |
| Deblock (GPU / CPU fallback) | Off · Light · Medium · Strong | Off | SDR; MPV uses a pre-scale RGB GPU shader (preserving zero-copy when available) and falls back to FFmpeg CPU processing if the hook cannot load. Media3 uses its existing OpenGL ES effect. VLC has no configurable GPU post-deblock hook. |
| SSimSuperRes | On / Off | Off | SDR; not with NIS/FSR. |
| Brightness · Contrast · Saturation · Gamma | −20 … +20 | 0 | SDR. |
| HDR tone mapping | Auto · BT.2390 · Reinhard · Hable · Möbius · Clip | Auto | HDR input shown on an SDR output. |
| Dithering depth | Automatic · Off · 8-bit · 10-bit | Automatic | GPU output. |
| Colour matrix correction | Off · BT.601 → BT.709 · BT.709 → BT.601 | Off | MPV GPU output, SDR only. Fixes a picture the decoder or driver converted with the wrong matrix (e.g. reddish 4K VP9/AV1 from YouTube); can be switched during playback. |
| Motion smoothing (SVP) | Off · Automatic · Balanced · High quality | Off | See 7.2. |

### 7.4 VLC and Media3 image options

| Engine | Setting | Options / values | Default | Shown when |
| --- | --- | --- | --- | --- |
| VLC | Upscaling | Fast bilinear, Bilinear, Bicubic, Nearest, Area, Bicublin, Gaussian, Sinc, Lanczos, Spline | Bilinear | SDR, upscaling. Used when FFmpeg resizes; Android surface scaling may bypass it. |
| VLC | Image processing | Hardware · standard · Software filters · SDR | Hardware | SDR. Software restarts playback. |
| VLC | Smooth color bands · Denoise · HQDN3D | Off · Light · Medium | Off | Software filters. |
| VLC | Brightness · Contrast · Saturation · Gamma | −20 … +20 | 0 | Software filters. |
| VLC | Motion smoothing (SVP) | Off · Automatic · Balanced · High quality | Off | See 7.2. |
| Media3 | Image processing | On / Off | Off | Confirmed SDR (also H.264 and 8-bit HEVC/VP9/AV1 without colour info); not HDR, Dolby Vision or DRM. Turning on restarts the decoder at the position. |
| Media3 | Upscaling | Bilinear · Bicubic · Catmull-Rom · Lanczos 3 · FSR (EASU + RCAS) · MPV kernels (Mitchell, Hermite, Robidoux, RobidouxSharp, Spline16/36/64, Sinc, Ginseng, Gaussian, EWA Lanczos/Sharp/4Sharpest/Soft, EWA Robidoux/Sharp, Nearest, Oversample) · RAVU Lite r2/r3/r4 · RAVU Zoom r3 · NVIDIA NIS | Bilinear | Image processing on, upscaling. With render resolution Panel/Auto the chain renders at the physical HDMI resolution, so 1080p on a 4K panel is upscaled by the chosen scaler. MPV kernels follow MPV's definitions (blur, windows, sigmoid upscaling); RAVU and NIS are MPV's shaders translated for Media3. Heavy scalers above 4K30 output fall back to Catmull-Rom. |
| Media3 | Sharpening | Off · Light · Medium · Strong · CAS · Adaptive | Off | Unsharp mask, AMD CAS or Adaptive Sharpen. NIS brings its own sharpening. |
| Media3 | Deband · Denoise · Film grain | Off · Light · Medium · Strong | Off | Denoise runs on the source pixels before deband; grain is added after sharpening. |
| Media3 | Brightness · Contrast · Saturation · Gamma | −20 … +20 | 0 | Image processing on. |

**Opening Media3 filters:** **Filters** remains available in the video panel while image processing is off. Choose **Image processing → On** directly in this area to access sharpening, denoise, debanding and film grain. Turning processing off leaves the area open. A device restriction, Low mode or an unsuitable video track instead shows its reason. These restrictions still include the GPU workaround for NVIDIA devices running Android 11 or older, and HDR, Dolby Vision and DRM tracks.

**Media3 filter performance:** Sharpening and film grain are checked against the resolution their shaders actually process. With Bilinear, the display path scales afterwards, so 1080p on a 4K display still counts as 1080p for these filters. An active GPU upscaler makes the output resolution count instead. The existing limit is equivalent to Full HD at 60 FPS; the filter area shows a hint when the configured effects exceed the budget. Matching video and display resolution hides only the upscaler, not sharpening or filter controls.

If the GPU cannot run the chosen Media3 effects (e.g. no highp fragment precision), playback restarts once without them instead of failing.

### 7.5 Deinterlacing

| Setting | Options / values | Default | Engines | Description |
| --- | --- | --- | --- | --- |
| Deinterlacing | Off · Automatic · On | Off | VLC, MPV (GPU output) | Hidden for Media3 and for HDR on VLC. |
| Method (MPV) | Auto · BWDIF · YADIF · W3FDIF · BWDIF 2× · YADIF 2× · W3FDIF 2× · ESTDIF (2×) · NNEDI (2×) · KernelDeint · MCDeint 2× TFF/BFF · IVTC 3:2 | Auto | MPV | CPU filters need copy-back, also with Vulkan. |
| Method (VLC) | Auto · Discard · Mean · Blend · X · YADIF · Bob 2× · Linear 2× · YADIF 2× · Phosphor 2× · IVTC 3:2 | Auto | VLC | |

Methods are grouped by load: automatic, low, balanced, double frame rate, special, film. Low performance mode substitutes a lighter method without changing the saved one.

On NVIDIA SHIELD, interlaced broadcast (1080i H.264, 576i MPEG-2) reopens once with software decoding on MPV's OpenGL and Vulkan outputs: the vendor MediaCodec copy path shows such streams black or with unwoven fields and gives automatic deinterlacing no interlace flag. Renderer and filters stay.

### 7.6 Audio

| Setting | Options / values | Engines | Shown when |
| --- | --- | --- | --- |
| Audio track | Tracks of the item | All | |
| Night mode | On / Off | All | DSP active (not during passthrough or DTS core); VLC only with DynamicsProcessing. |
| Prefer passthrough | On / Off | M3, MPV | Only when the current output confirms an encoded format. Hidden on outputs that confirm none, e.g. a phone speaker. |
| Full profile | All rows from [6.6](#66-audio-profiles) (Output, Sound, Equalizer, Track preferences) | per engine | Same visibility rules as in settings. Live TV shows a flat list. |
| Planned output | passthrough · DTS core · local AC3 · PCM | All | Info line. |

### 7.7 Save / load configuration

| Action | Scope |
| --- | --- |
| Changes are saved automatically for this video | Current title |
| Save for all videos with this width | Source width, any height; also live TV unless it has its own preset |
| Save live TV audio/video for width | Live channels only; takes priority over the width preset |
| Save for all videos | Global defaults |
| Load configuration / Reset this width preset / Reset changes for this video / Reset defaults for all videos | Selected scope |

Live TV, trailers and shared links: changes apply to this playback only unless saved explicitly.

---

## 8. Performance modes

Interface and playback have separate modes (*Look & feel*). Until a side is saved on its own, it reads the shared setting, which is **Auto**.

| Mode | Interface (reduced effects?) | Playback (reduced playback?) |
| --- | --- | --- |
| Auto | Reduced only on a low-end device (low-RAM flag, app heap ≤ 192 MB or < 2 GiB RAM). | Reduced only on a low-end device. |
| Balanced | Full. | Full. No motion smoothing (SVP). |
| Maximum performance | Full. | Full, and motion smoothing (SVP) is allowed. |
| Low | Always reduced. | Always reduced. |

**Reduced interface:** view transitions remain disabled (without changing the saved choice); no blur, soft shadows or spring focus; static Home hero; no Home background on other screens; high-resolution images off; smaller image decodes; screensaver at Economy; projectM throttled; TV menu sounds muted.

**Reduced playback:** heavy video paths use lighter overrides (GPU shaders, CPU denoise/deblock fallback, VLC software filters, Media3 effect chain, 2× deinterlace, spectrum). Saved image settings are kept and come back when leaving Low. Audio DSP stays available.

"Check interface" and "Check playback" run a short hidden measurement and save the result for that side.

---

## 9. App & data

| Page | Setting | Options / values | Default | Description |
| --- | --- | --- | --- | --- |
| Notifications | On-screen duration | Off · Short · Normal · Long | Normal | History keeps the last 20 results in this session. |
| Transfer accounts and settings | Sync devices | Accounts / accounts with settings / menu sounds | — | Sends to a paired device; the receiver confirms. |
| Settings backup | Export without credentials · Export with credentials · Import | — | — | Export uses saved values. Encrypted backups ask for a passphrase. |
| Menu controls | Controller · Remote · Keyboard: one action per key, pressed or held; for controllers also Use controller · Confirm with · Sticks · Dead zone · Repeat speed | On/Off · Bottom/Right button · Small/Medium/Large · Slow/Normal/Fast | Nothing assigned · On · Bottom button · Medium · Normal | See below. |
| Playback controls | Controller · Remote · Keyboard: one action per key in the player, pressed or held | — | Nothing assigned | See below. |
| Game controls | Players · layout per device · Apply layout to | Default (all systems) · System · Emulator · Game | Automatic players | See *Game controls* below. |
| Diagnostics | Write error log | On / Off | Off | Up to about 3 MB. "Download log (ZIP)", "Clear log". Secrets are removed. |
| About this app | Players, media services, licenses | — | — | Exit app (TV). |

**Menu controls and Playback controls:** each page shows the device as a picture (Controller only while one is connected, Remote, Keyboard): select a key, choose Short press or Hold, then its action. **Other actions** keeps the press-to-learn rows for keys the picture does not show. Xbox, PlayStation and Nintendo controllers are recognised by model; the picture can be changed per device.

**Mouse pointer:** Under **Settings → App → Menu controls**, choose **Hide mouse pointer after**: Off, 1, 2, 3 or 5 seconds (default: 2 seconds). This applies to the system mouse/trackpad pointer and the phone remote's pointer across menus, players, games and panels. Moving, clicking or scrolling shows it immediately; held mouse buttons keep it visible until release. While automatic hiding is enabled, keyboard, remote and controller navigation hide an idle pointer immediately while retaining the current focus. Opening a panel or hovering at the same position does not restart the timeout. The preference is included in backups and settings transfers. Cursors drawn inside a game are controlled by the game/core.

**Keys & remote:** Put your own actions on remote or keyboard keys, such as color keys, Channel +/−, Info, Guide, Menu, digits, media or function keys. Choose an action, then press the key briefly or hold it (0.6 s or longer counts as held). OK removes the assignment, Back cancels. The arrow keys, OK, Back, Home, volume and power keep their meaning. **Everywhere** (Menu controls): Refresh, View, Search (the page header actions, the same on every page; without a page search, the global search), Start page, Open sidebar, Open current playback, Live TV, Weather, Settings, Start screensaver. **In the player** (Playback controls; before the keys for everywhere): Play/Pause, Show controls, Jump back/forward (jump distance from Seek & resume), Previous/Next, Chapters, Subtitles, Audio track, Playback settings, Details. Player keys work regardless of which buttons are shown in the action bar. A key already used in the same group is replaced; the note names the previous action. If an action is not possible on the current page, a short note appears. If only holding is assigned, a brief press works as before. Text input keeps its keys. Assignments are part of backups and settings transfer.

**Controller:** Game controllers (Xbox, PlayStation, Nintendo-style and others) operate the whole app. The D-pad and the left stick move the selection like the arrow keys; held, the selection keeps moving and speeds up. The right stick scrolls page by page and, in the player, winds left/right. Default layout in menus: A Confirm, B Back, X Context menu, Y Search, LB/RB Page up/down, Start Sidebar (held: Settings), Select View, Home Start page. In the player: X Play/Pause, Y Subtitles (held: Audio track), LB/RB Previous/Next, LT/RT Rewind/Fast forward, Start Show controls, Select Playback settings, L3 Details, R3 Chapters; A and B as in menus. Every button can be set separately for menus and the player, pressed and held; “As in menus” keeps the menu function in the player. Choices are Confirm, Back, Context menu, Page up/down, Channel +/−, media keys, volume and all actions of Keys & remote. “Confirm with: Right button” swaps A and B (Nintendo style). Labels follow the connected controller (✕ ○ □ △ on PlayStation). Controller buttons previously assigned under Keys & remote are taken over. The layout is part of backups and settings transfer.

**Game controls:** controllers, keyboards and remotes all play as a game pad (A right, B bottom, X top, Y left). Controllers get players 1–4 in the order of their first input; keyboard and remote join player 1; any device can be fixed to a player or left out. Each kind has its own layout: controllers by button position (PlayStation, Xbox and Switch Pro included), keyboard as in RetroArch (arrows, X/Z/S/A, Q/W, Enter, right Shift), remote with arrows, OK = A, Back = B, colour keys, Channel ± as L/R. Game menu: Home or Start + Select on controllers, Esc/F1 on keyboards, Menu or holding Back on remotes. Optionally the D-pad also moves the left analog stick. Hotkeys: rewind (held; remote rewind key, keyboard Backspace) and fast forward on/off (fast-forward key, Space); free to assign on controllers. Layouts are recorded by pressing the key. **Settings → Game controls** shows the console's own controller (each of the 31 systems has its picture; variants such as Mega Drive with 3 or 6 buttons change only the picture) beside the device, with the current mapping listed below each picture. **Apply layout to** decides whether a change counts for all systems, the system, the emulator (core) or the current game; only changed keys are stored, each level inherits from the one above (**Inherit from parent**, **Reset this profile**). **Assign all in order** walks through the console's buttons: press a key for each highlighted button; waiting skips one, waiting twice in a row ends. Controller settings appear only while a controller is connected; paired phones appear as **Phone controller**.

**Games menu and library:** under **Settings → Games → Manage game folders and sources** add a local/USB folder or a folder of an existing file source (SMB, NFS, WebDAV, SFTP; wake, WireGuard and sign-in are shared with it), assign a console or let the app detect it, and choose whether the folder stays visible in Files (**Files + Games**) or only in games (**Games only**). The **Games** menu entry appears once a folder is assigned: All games, Favorites, Recently played and one entry per console, each with its own console icon. Grid, list or rows per console, an A–Z rail, sorting by title, console or last played, displayed titles (automatic, internal ROM title or file name), renaming, and exact names by checksum: **Load game names from Libretro** fetches the name databases RetroArch uses (libretro-database), for all consoles in the library or for single consoles (each row shows how many names its catalog holds), and scans the folders it affects again, or import a No-Intro/Redump DAT file (XML or RetroArch's clrmamepro format) yourself. Games named this way also get their Libretro box art automatically. Disc games keep their file name, as disc images are never hashed. Multi-disc games (M3U/CUE/GDI) appear once. Cards look like the SmartTube cards; a game without a cover shows its title with the console emblem. Home offers **Recently played games**, **Favorite games** and **All games** as rows from the catalog on the device, without network access.

**Touch controls on phones:** games show on-screen controls: D-pad, left stick, D-pad plus analog or two sticks, the face buttons, Start/Select and the shoulder buttons, as the console's layout or a full RetroPad. Size, opacity, position (portrait and landscape), stick dead zone and D-pad diagonals are adjustable; they hide while a controller is used (the gamepad button shows them again) and can be switched off per system in the Players panel. DS/3DS and pointer-based systems support game touch or pointer input; the available console-specific control deck depends on the selected core and layout. Touch and controller work at the same time.

**Game library metadata and artwork:** Selecting a game on Home or in the library opens its detail page with cover/background, description and known game facts. Edit identifies the game, selects alternative or local images and changes individual fields with locks against automatic updates. Game metadata providers offers Libretro without a key, optional ScreenScraper and TheGamesDB, or Off. Application keys can be entered at runtime or included with the existing `PRIVATE_KEYS` build path. Each assigned ROM folder can be scanned, enriched, canceled and removed separately. Removing its assignment deletes unreferenced catalog/metadata records and managed image copies; source ROMs and images remain intact, and overlapping assignments retain shared games. Browsing uses SQLite without listing or waking the ROM source; metadata-only enrichment reuses indexed games. See [provider setup, local sidecars and storage behavior](game-metadata.md).

**Games (libretro):** Game files show in the file browser (device storage, USB, NAS) with a controller icon: NES, SNES, Game Boy/Color/Advance, Mega Drive/Master System/Game Gear, Sega 32X, PC Engine, Neo Geo Pocket, WonderSwan, Lynx, Atari 2600/5200/7800, Virtual Boy, Nintendo 64, DS/DSi, 3DS, GameCube, Wii, Wii U (experimental), PlayStation (CUE/CHD/PBP/M3U), PlayStation 2 (experimental), PSP, Dreamcast, Saturn and Commodore 64/128, VIC-20, Plus/4, PET and CBM-II, also inside ZIP archives. For the first game of a system the app offers a compatible core through the configured Ambient TV signed or original libretro source (the license is shown; cores licensed for non-commercial use only are marked). The core is checked (16 KB memory pages included) and stored read-only. A single uncompressed disc image (ISO, RVZ, WBFS, CHD, CSO and similar, or a GDI with its tracks) for a core that reads the file itself (Dolphin, PPSSPP, Cemu, ARMSX2, Flycast) is read directly from the device or NAS without a copy; if that fails, the app offers a local copy. Other games are copied into the app cache (up to 4 GB, oldest removed first). Games run in the game player: the game menu (Home/Start + Select on controllers, Esc on keyboards, Menu or holding Back on remotes) pauses the game and shows the other players' control bar: Continue, Quick save, Load quick save, Start over (asks first; the moment before is kept as “Before load/restart”), and the panels Picture, Core, Players and Info. **Picture:** filters in five groups (scaling, tube, handheld, signal, effects; those that suit the system come first and are marked; handheld filters appear only for handhelds) or installed shader packs, strength as a slider, an extra effect in front of the filter (colour signal, VHS, colour boost or grain on the original picture; not with shader packs or HDR conversion), picture shape (as the game sets it, 4:3, 8:7, 1:1, 3:2, 16:10, 16:9), whole-number scaling (Off, Always or Automatic: whole numbers only where the border stays small, such as on 4K) and, for GPU cores, the graphics interface. Without a choice, handhelds start with an LCD filter and whole-number scaling, 3D consoles smoothed and 2D consoles sharp. A switch at the top sets whether the picture applies to the system or to this game only; it covers filter, strength, effect, shape and scaling together. Native HDR options depend on the core's negotiated transfer and supported output; PQ sets the matching core option where applicable. **SDR as HDR:** on HDR10 TVs, “Output games as HDR10” shows every other game as HDR10 (10-bit BT.2020/PQ surface, last filter pass encoded to PQ); SDR white gets the chosen SDR brightness, as for video (Auto 203 nits). Switching restarts the game; where the device offers no such surface the picture stays SDR and the panel says so. **Core:** the core choice for this game at the top, the core options below and “Remove core” at the bottom (asks first). **Players:** device assignment and device type per player as selectors, plus the touch or phone controller settings. **Info:** system, core, file, BIOS and core source; HDR and Vulkan details under “Renderer and HDR details”. **Core options** show everything the core offers, with its categories, descriptions and value names in the device language (where the core translates them); options the core currently hides are left out. At the top you choose whether changes apply to this game only or to all games with the core; options set by the graphics interface are left out; each option shows where its value comes from (default, all games, this game only). The game's own values and the values for all games reset separately; changes take effect at once. Leaving the game or the app saves state and in-game memory automatically; the next start continues there. Film or music playback stops when a game starts. For games played before, the detail page and the selection dialog also offer “Start over”: the game begins anew and the automatic state is kept as “Before load/restart”. **Save states** appear like chapters as cards with a preview below the control bar and open with Down: “Automatic” (on leaving), “Before load/restart” (undoes the last load or restart) and numbered own states (up to 50); OK loads, holding twice (or Menu/Info) deletes; states of another core version are marked. Also fast forward (2×) and “Change disc” for multi-disc games. **BIOS files** (e.g. scph5501.bin for PlayStation, lynxboot.img for Lynx, disksys.rom for the Famicom Disk System) show in the file browser under their usual names; opening one takes it over and checks its MD5. If a required file is missing, the game start names it. **Rewind** keeps the last 20 seconds ready (can be switched off). **RetroAchievements:** with an account (Settings → Games; only the token is stored) the game is recognised by its file, unlocked achievements are reported (banner over the game) and listed in the Achievements panel; hardcore starts fresh and blocks loading, rewind and cheats. **Cheats** per game from the libretro cheat database (by file name) or typed in, each switchable. **Play together** with a second Ambient TV device in the same network: hosts are found automatically (same game file and core version), the guest takes over the host's state and plays as player 2 (buttons and both analog sticks; loading, fast forward and cheats are off meanwhile). Controllers vibrate when the game asks (switchable); the Players panel sets the core's device type per player (e.g. analog pad). **Archives:** ZIP, 7z, RAR (up to version 4) and GZ are unpacked completely (discs with CUE/M3U and tracks too); the file browser shows the system of games, for ZIP and 7z after a quick look inside. **Several cores per system:** e.g. NES (Nestopia, FCEUmm, Mesen), SNES (Snes9x, Snes9x 2010, bsnes), Game Boy (Gambatte, SameBoy, mGBA), GBA (mGBA, gpSP), Mega Drive (Genesis Plus GX, PicoDrive), N64 (Mupen64Plus-Next, ParaLLEl N64), PlayStation (PCSX ReARMed, SwanStation, Beetle PSX HW), DS (melonDS DS, NooDS), 3DS (Citra 2018, Panda3DS), Saturn (Beetle Saturn, Yaba Sanshiro, Yabause, Ymir), C64 (VICE x64sc, x64, SuperCPU64); preferred core per system in Settings → Games, per game in the Core panel. **Vulkan:** for GPU cores (Mupen64Plus-Next, ParaLLEl N64, Beetle PSX HW) the Picture panel chooses OpenGL ES or Vulkan; with Vulkan they render through ParaLLEl-RDP or their Vulkan renderer. If Vulkan fails on the device, the game restarts with OpenGL ES by itself. **Core source:** the signed Ambient TV catalog offers three public profiles (Default, Optimized, A57 on ARM64), automatic selection or the separately identified original libretro Buildbot origin. Core versions are pinned in cores/cores.json, signed manifests and SHA-256 are checked, and availability depends on the core, ABI and qualified release assets. The catalog registers 60 cores across 41 systems; available binaries depend on the published release and architecture. Unsigned Buildbot downloads require explicit confirmation; manual core imports are user-initiated and are not signed Ambient TV releases. Some cores exist only for 64-bit devices: GameCube, Wii, Wii U and 3DS need arm64 or x86_64, PlayStation 2 and Panda3DS arm64, Ymir arm64 or x86_64; on 32-bit TVs (armeabi-v7a) these systems cannot be played and the game start says so. For CBM-II the build server only offers an older build (February 2025). **Settings → Games** lists every core with origin and date: load or reload it from the libretro build server, remove it and set its options for all games (once a game has run with it; games with their own values keep them). **Restore previous core** brings back the version before the last update; a new core that fails to load falls back to it by itself. **Shader packs:** optional signed packs of further picture filters, downloaded only on request (signature and checksums are checked) and removable; without the pack the built-in filter is used. Also the BIOS status per system (“Add firmware” and missing files open the file browser, removing asks first), further system files (removable after asking), the game cache and the rewind switch. In the file browser, opening a core file (<core>_libretro_android.so, zipped too) installs the core; in a folder with BIOS or core files, “Take over game data” copies the folder with its subfolders into app storage to stay: cores are checked and installed, BIOS files checked by MD5, further files (from a RetroArch “system” folder, say) go to the cores' system folder; games and media stay where they are. Everything is local; no RomM server is needed (RomM games, see 4.12, keep their data on the server instead). Frontend: LibretroDroid as forked by the Argosy launcher (GPL-3.0), pinned to a reviewed commit and extended with core options v2.

**Connection state:** VPN, waking and service startup no longer show a focus-taking status card. Progress appears in the **network icon** and the **network panel** (see 3.9); only a failed attempt becomes a regular notice, and **Try again** reconnects just the affected services. The panel's technical details show packet counts and the remaining wait time.

---

### 9.1 Storage location

**Settings › Storage location** moves large, rebuildable data to an external drive (USB stick, USB disk, SD card) when internal storage runs low.

| Setting | Options / values | Default | Description |
| --- | --- | --- | --- |
| Drive | Internal storage · connected drives (with free space) | Internal | No drive connected: the page says so. |
| What to move | Caches and databases (images, programme guide, browse cache, audio tags, IPTV) · Game library and ROM cache | — | The game library holds the scraped metadata; on the drive, games are not read in and scraped again after a reinstall. |
| Data on the drive | Use the existing data · Overwrite with the current data | — | Shown when the drive already holds Ambient TV data. |
| Apply and restart | Action | — | The app restarts and moves the data before anything opens it. |

With the **All files access** permission the data lives in an `AmbientTV` folder that survives a reinstall and can be used on another device; without it, in the app's folder on the drive (removed on uninstall). Covers, cores, save games, watch progress, settings and sign-ins stay internal. A missing drive starts the app from internal storage and leaves the drive's data untouched; removing it during use shows a warning.

## 10. Setup

| Requirement | Value |
| --- | --- |
| Android | minSdk 29, targetSdk 37, compileSdk 37.1 |
| Device | Android TV / Leanback and/or phone/tablet |
| Network | LAN to media servers; internet for SmartTube, Plex link, TMDB |
| Local network permission | Android may ask for local servers, SMB/NFS, WOL, UPnP receiver |
| Camera | Only for "Scan QR code" during phone pairing |

On first launch a setup screen offers Plex, Jellyfin, Emby, TVHeadend, SmartTube (with or without sign-in) and Files. Radio can be enabled later without a login. More systems can be added later under *Media sources & accounts*. Plex, Jellyfin, Emby and TVHeadend appear in menu, Home and search only after the server accepted address and sign-in; a later HTTP 401 hides the system until a sign-in succeeds again.

---

## 11. Navigation and controls

### 11.1 Android TV

- Sidebar with system order (configurable), Home, Search, Settings
- Android TV system search and voice search ("search for … in Ambient TV") find movies and shows from Plex, Jellyfin and Emby; a hit connects (and wakes) the server first and opens the title. Servers known to be offline are skipped
- An offline server stays in the menu with a red dot on its icon; its overview and libraries retain saved content with **Retry**. Playback requires confirmed access to the corresponding service.
- D-Pad: focus groups, scroll positions in settings subpages
- Content focus and scroll positions belong to the current app session. After a cold start, each overview begins at the first item of its first populated row, including SmartTube subscriptions, Home, libraries, Live TV, files, DLNA and photos. This also applies when the UI starts anew while a background service has kept the process alive. Rotation, returning from playback and ordinary returns to the still-open app preserve the position. Detail pages use the entry rules described below.
- Vertical wrap in panels, dialogs and long lists: past the last row focus continues at the first, past the first at the last. It only applies when nothing else is reachable that way — where something sits above the list (a header, filter chips), Up still leads there
- Settings Back: subpage → overview/search → area → leave hub
- Mini-player and background playback stay while browsing (optional visible background video)
- Back leads back to running playback: after leaving fullscreen with Back, the next Back on the page opens the menu, and Back in that menu (or selecting the mini-player) reopens the player in the view it came from. Moving with the D-pad or opening another page ends this.
- Leaving the app (Home, another app, TV off, screen off): a video pauses at once and stops after 30 seconds with its position saved; back earlier, it waits paused. Live TV and timeshift stop at once. Music and audiobooks keep playing on a phone, and on a TV until standby. Closing the app from recents stops everything. File pickers, installation and sign-in opened by the app itself stop nothing.

### 11.1a Android TV home screen

Movies and episodes in progress from Plex, Jellyfin and Emby appear in the launcher's **Continue watching** row (Watch Next) and are updated when playback stops; finished titles disappear. When Home loads, the app reconciles the row with each server's continue-watching list, so titles finished or started on another device follow (only with the Continue watching row enabled and the server reachable; titles just stopped here take precedence for a minute). The app also publishes the channels **Continue watching**, **Recently added** and **Live TV** (recently watched channels, then the live row with the current programme; only from enabled Live TV rows on Home), refreshed when Home loads. The first channel with content is offered automatically, others are added through the launcher's "customize channels". While a server is offline or asleep, or live TV is still loading, the channels keep their last content. Selecting an entry verifies access before opening the title (Continue watching starts playback) or playing the channel. If access fails, a connection dialog remains over the current view. **Retry** checks the service again and wakes it only when needed, then resumes the requested start. Cancel discards it. Channels follow the row settings: enabled rows only, their own title (when there is exactly one such row) and poster or landscape display. Posters are served by the app itself, so no server credentials reach the launcher. Turn it off under Settings › Home › **Show on the home screen**. The launcher decides which rows are visible; Google TV no longer shows other apps' channels.

### 11.1b Receiving from other apps (DLNA renderer)

Settings › Devices & network › UPnP receiver › **Offer as player in the network** (off by default) makes the app announce itself in the home network as a UPnP/DLNA player ("Media Renderer"). Apps such as BubbleUPnP, Web Video Caster, LocalCast or VLC then list it as a target and send videos or music; the app plays them with the configured player (MPV/VLC/Media3) and its picture and audio settings. The sender controls play, pause, seeking, stop and volume and sees position and state live. Direct HTTP(S) media URLs are supported (MP4, MKV, WebM, TS, HLS/m3u8, DASH, MP3, FLAC and more), also without a file extension when the sender names the type; DRM content and images are not.

For HLS and DASH proxy URLs without a matching extension, Media3 receives the format from the sender's metadata. If Media3 fails while initializing a received source, the partially created player is released and the usual playback error handling remains available: Retry/Back, or the existing renderer fallback when Automatic is selected.

Security: the service only answers devices in the same local subnet (not over VPN tunnels or mobile data), events only go back to the subscribing sender (at most four subscriptions per device), and requests are bounded in size and time. Pause, seeking, stop and volume are only accepted from the device that started the playback (or an allowed one), volume only while that playback runs. In the background nothing new starts or switches; the running playback stays controllable. Before the first playback the TV asks ("Play", "Always from this sender", "Decline"; declined after one minute without an answer). A permission belongs to the sending app at its address: if another device later gets the same IP address, the TV asks again. Allowed devices can be forgotten in Settings and are cleared when the feature is switched off. The renderer is reachable while the app is open or plays something it received; in the background it signs off. Received items do not appear in history or in Continue watching.

Chrome's Google Cast button cannot reach this app (Google Cast is tied to certified devices and each website's own receiver app); sender apps with DLNA support are the way to send from a browser or phone.

### 11.2 Phone

- Bottom navigation: Home, Systems, Search, Settings
- Systems → **Manage menu**: the same order and names as on television (single column in portrait)
- Settings: area tabs instead of a left column
- Video: landscape fullscreen; portrait with navigation; optional fullscreen toggle when rotation is locked
- Touch timeline: drag = preview, release = seek
- Pinch video with two fingers: zooms around the finger midpoint and snaps when the picture width or height fills the available player area. Drag the enlarged image with one or two fingers to pan within its edges; a transient zoom indicator shows the scale. Keep spreading or closing your fingers to leave the snap. Available with Media3, VLC and MPV, including SmartTube and TVHeadend.

Pinch zoom ranges from 50 to 800 percent and preserves the original aspect ratio. Recognizing a zoom gesture therefore changes a forced picture format to Auto and converts Stretch/Crop to Fit with the appropriate zoom. Filling one dimension may crop the other dimension at the screen edges. Snaps use the actual player area, including portrait and split-window layouts. Resizing the player area resets gesture-created zoom to Fit. The video panel shows custom percentages too. Music and open settings panels do not respond to pinch zoom; taps and double taps retain their existing actions. On phones, swiping left over the picture plays the next video and swiping right the previous one, only when such an item exists (not for live TV).

### 11.3 Media selection

When picking items in Plex/Jellyfin/Emby: detail page, play immediately, or chooser. SmartTube has its own setting in view customization.

**Detail navigation with the D-pad:** Down from the hero enters the content row. For shows and seasons, the initial target is the next episode to resume or watch; when a show lists several seasons, the corresponding season is selected. Collections start at the next unwatched movie, with titles already in progress taking priority. Other rows start at their first reachable item (item 0). Each visited row remembers its own item, and that position takes priority over the suggested entry when returning. Positions survive leaving and reopening a detail page until a new app session starts, separated by media source and sign-in. Background loading does not pull focus away from a row already being used. The additional season strip remains reachable with Up from the episode row.

Right from the last item returns focus to the first reachable item in that same row (item 0). This applies to posters, episodes, collections, the season strip, cast, and the movie rows for individual actors. The cast row also starts at actor 0 on first entry, then uses its remembered position. Disabled entries are skipped. The wrap stays within the row even when its beginning is offscreen, without moving to the page's top action bar.

Shows with a single season display its episodes directly. While the final row type is still unknown, a neutral loading state is shown; a temporary season row is not displayed from cached data either. Shows, seasons and collections without their own playable file do not display a misleading “No playback source found” message. An individual movie or episode without a source still shows it.

### 11.3a Picture settings per title

Picture and filter settings (upscaler, sharpening, deband, denoise, SVP, deinterlacing, video output/decoder) are remembered per title when they differ from the defaults and applied immediately the next time that title plays (MPV, VLC, Media3). The last 200 titles are kept; live TV and trailers are not. **Save as default** still applies to every title without its own values.
The **audio delay** and the **subtitle delay** (subtitle panel, MPV and VLC) set in the player are per title too; the default delay lives in Settings › Audio. A line in the video panel shows whether the title has saved values, and **Reset this title to the defaults** removes them.

### 11.4 Sleep timer

Existing sleep timers are a **player session feature**, not a permanent settings page.

When a fixed-duration or "without input" timer runs out, playback **pauses** first and asks: **Keep watching** (timer off), **Restart timer** or **Stop now**. Without an answer playback stops after 60 seconds. Pressing play outside the dialog counts as keep watching. "Paused" and "end of item" timers stop without asking.

---

## 12. Phone, tablet and TV together

On the TV, **Settings → Devices & network → Pair phone → Pair phone** opens a two-minute invitation with a QR code, an eight-character code and the time left; **Create new code** restarts it. On the phone, **Pair a TV** (the **Remote** tab or Settings → Phone & TV) guides through three steps: 1. start pairing on the TV (a discovered TV is shown), 2. scan the QR code – or use **Can’t scan? Enter the code** to pick the discovered TV and type its code; an invitation link is under **More options**, 3. compare the codes on both devices and confirm. The TV then closes its pairing dialog, both devices report “Paired with …”, and the phone offers the remote or a settings transfer. If the comparison is cancelled, the TV creates a new code automatically. Five wrong codes end the pairing window. An old entry of the same TV (same name and address, e.g. after a reinstall) is replaced when pairing again. The phone’s **Phone & TV** overview shows the connection status and one card per paired TV with **Connect**/**Remote** and **Transfer data**; the card opens the detail page with actions, connection (VPN, port, Wake-on-LAN) and **Unpair**. The bottom phone output bar appears only while that TV is paired and connected.

Both apps must remain open on the same IPv4 Wi-Fi/Ethernet subnet. The receiver is disabled until explicitly enabled through pairing. Closed-app wake-up, Internet/VPN companion access, automatic handoff of an existing playback session and automatic local fallback are not implemented.

Playback sends semantic references for Plex/Jellyfin/Emby library items, YouTube/trailers, Live TV, DLNA and SMB/NFS. Configure the corresponding source on the TV; library playback requires the same active media server. The TV selects its media version, uses its own credentials and reports progress to its own source. Library references do not transmit credentials or resolved stream URLs. Local phone files are not portable.

Android **Share → Ambient TV → Send to [device name]** accepts exactly one YouTube link or direct HTTP(S) media link. Supported extensions: MP4/M4V, MKV, WebM, MOV, AVI, TS/M2TS, MPG/MPEG, OGV, HLS/M3U8, DASH/MPD, MP3, M4A, AAC, FLAC, OGG/OGA, Opus, WAV and WebA. Actual playback depends on reachability, codecs and the renderer. DRM, website extraction, extensionless links and local `content://`/`file://` files are not supported. The explicitly shared URL, including any query parameters, crosses the encrypted companion connection. The TV does not add credentials from its configured media servers. Shared links live in a bounded, process-local store, not a library or persistent history. HTTP media transport itself is unencrypted; prefer HTTPS.

The phone also publishes **Send to [device name]** Android **Direct Share** targets for paired TVs. Selecting one connects that specific stored TV and starts the content without another target picker. Android/the launcher controls suggestion visibility, order and count; the regular app share entry remains the fallback. The app rechecks saved pairing and certificate pin, resolves the current LAN endpoint and sends the start command once. It never falls back to another device or automatically replays failed commands. Leaving the phone app cancels any pending send. Forgetting a TV on the phone removes its shortcut; stale shortcut intents cannot restore a removed pairing. Opening a launcher shortcut without shared content only opens the device panel.

The invitation pins the full TV certificate before TLS 1.2/1.3. The phone proves possession of its Android-Keystore private key by signing a fresh challenge bound to both identities. Both confirmations are required before trust is persisted. Per-session nonces and sequence numbers reject repeated commands. Pairing identities are excluded from settings backups. Forgetting a phone on the TV immediately closes its connections and revokes access.

Connection, disconnection, remote start requests and revocation use the existing non-focusable notification overlay and history, respecting notification duration settings. Rejected attempts are rate-limited. The phone output bar stays hidden unless a TV is paired and currently connected. While it is visible it provides TV play/pause, stop and seek controls. Unsaved TV settings block remote playback starts.

Validation commands: `:app:testDebugUnitTest --tests 'com.ambient.tv.companion.*'`; the Android security audit uses a separate `-PAUDIT_APP_SUFFIX=.companionaudit` debug application, `:app:assembleDebugAndroidTest` and instrumentation argument `-e companion true`. It exercises real Keystore/TLS pairing, two-sided consent, revocation and media-source mapping with two isolated instances on one Android device. The two-device playback acceptance procedure is listed in [engineering validation](ENGINEERING_VALIDATION.md).

### Remote control and settings transfer

**Phone controller in game settings:** A paired handset appears on the TV under **Settings → Game controls** as its own input device, even while offline. Under **Players**, select automatic assignment, a fixed player 1–4, or disabled. In the visual controls editor select **Phone controller**, choose a RetroPad target or menu action, and tap the phone illustration to assign the physical touch key. Global mappings inherit through device, system, core and game overrides. Changes take effect while playing; these existing game-input settings are included in backup/TV sync. The trusted Companion pairing is still required and the handset gamepad remains a full page, never a dialog.

**Gamepad on phone:** From the paired TV's Remote page, open **Gamepad**. It is a standalone full-screen handset page (no dialog or bottom navigation), with a D-pad, face/shoulder buttons and optional twin analog sticks. When Libretro runs on the TV, its game/system determines the starting touch layout; the Layout button cycles the alternatives. Touch presses and sticks go over the authenticated Companion connection straight to the TV's Libretro RetroPad, not through the TV's menu key dispatcher. Up to four phones can claim distinct player ports, avoiding local physical controllers' occupied ports. Game menu opens or resumes the TV game's OSD. Pausing or losing the connection releases held controls; a deadman timer also clears stale presses. **Special controls:** In the same standalone Gamepad page choose Touch/Stylus, Mouse or Lightgun instead of standard Pad. The touch surface supports up to four simultaneous contacts; select full-frame or top/bottom/left/right calibration for composite screens (DS/3DS/Wii U default to the lower half). Mouse movement is relative and taps click; Lightgun has trigger and off-screen Reload. Optional Motion toggles foreground accelerometer (g) and gyro (rad/s) sampling and forwards sensor values to the assigned Libretro port. No controller dialog, no video streaming or ROM transfer is involved. The running core must support the selected Libretro input device and configured player device type. A touch pointer is **not** a complete Wii Remote/Nunchuk motion or infrared emulation, and Wii U GamePad/DS secondary video is **not** streamed to the phone. When switching Touch/Mouse/Lightgun, the TV selects the matching Libretro device type only if the running core explicitly advertises it, and restores the chosen core device type afterward. The handset stores layout, mode, screen region and motion toggle per paired TV and emulated system in the existing backup/sync settings. Motion sensors are unregistered when the phone app enters the background. The small **RTT p95** readout covers queued input-to-TV-reply latency, **not** touch-to-screen/frame input latency. Verify each core on actual hardware.



The connected-device panel offers a D-pad, touchpad, text input and account/settings transfer. Remote input is restricted to this app's windows, with one controller at a time and a local TV stop action. Senders cannot operate pairing or import consent dialogs.

Choose accounts only or accounts plus settings, using the current configuration or an existing backup file. Credentials require explicit opt-in. The TV must approve locally: add accounts without overwriting, or explicitly allow replacement. Device-specific display/audio/player settings require separate opt-in. Local files, VPN, pairing identities and history are excluded. Stop playback and save pending settings before applying. An encrypted local recovery backup can restore the previous configuration. Notifications cover transfer, acceptance, rejection and errors. Transfers are limited to 512 KiB, with a two-minute approval window; this is not continuous sync. Update both apps.

---

## 13. Backup and restore

Under **App & data › Backup**:

- **Export without credentials** (default): no Plex tokens, no TVHeadend password; file-source passwords only when exporting with credentials. Before saving, an optional passphrase can be set (entered twice, show/hide toggle); leave it empty for a plain JSON file as before
- **Export with credentials:** only when needed; the file is encrypted with a passphrase (at least 8 characters, AES-256-GCM, PBKDF2) that import asks for. Without the passphrase the backup cannot be restored. Companion transfers stay TLS-protected.
- Encrypted files are a small JSON envelope (`"format":"ambient-tv-encrypted-backup"`, version 1, PBKDF2-HMAC-SHA256 with 310 000 iterations, random 16-byte salt and 12-byte IV, AES-256-GCM). Import detects plain vs. encrypted files automatically and asks for the passphrase; a wrong passphrase or a damaged file shows an error and the dialog stays open for another try.
- Import restores settings and server profiles (schema up to current **87**), including weather places, display switches and the separately selected radar/satellite providers
- Monogram system status, six menu/TV chips, Home rows and views are included in ordinary backups; Telegram API ID/hash only in passphrase-encrypted **credentials** exports. Telegram login/2FA, native session and downloaded private media are never portable; sign in again on a new device.
- IPTV playlists and the OpenSubtitles key and account are only part of backups **with credentials** (playlist addresses often carry the provider account); a backup without credentials leaves the device's own unchanged. Timeshift size, timeshift/direct-recording switches (since schema 59), reminder lead time and reminder automatic switching are backed up; scheduled reminders stay on the device.
- File sources and WOL are backed up; **local folder permissions (SAF) are not portable** and must be granted again on a new device
- OAuth sessions and device IDs are not meant as a “portable login” — re-sign in accounts if needed

### Settings coverage

The same saved configuration supplies file backups and Companion transfers. The transfer mode and the separate device-settings choice determine which parts the receiver applies.

| Settings | File backup | Share settings |
|---|---|---|
| Weather locations, units, radar/satellite providers, sidebar/header/screensaver display | Included | Included in preferences/settings mode |
| Radio activation and favorites (recent listening remains local) | Included | Included in preferences/settings mode |
| Accent styles and motion, clock, subtitle appearance, OSD, Home layout, settings level, browse filter bar | Included | Included in preferences/settings mode |
| Continue-watching sources, watched/resume thresholds, gapless music, lyrics, phone auto-PiP, launcher integration | Included | Included in preferences/settings mode |
| ProjectM preset names, shuffle and favorite bundled presets | Included | Included in preferences/settings mode |
| Live-TV reminder automatic switching and automatic update checking | Included | Included in preferences/settings mode |
| UI resolution, image-cache budget and 1080p card-image limit; display/audio/player tuning | Included | Only with device settings selected |
| TVHeadend's separate HTSP port | Included | With the selected TVHeadend account |
| Remembered title/season/series/collection video profiles | Included | Accounts plus settings, with device settings selected; server IDs are mapped to the receiver and unselected accounts keep their profiles |
| Per-source library/EPG sorting, filters and views; hidden server libraries and photo screensaver source | Included | Kept on the receiver because they refer to its configured sources |

Older backups without the new schema-80 settings preserve the receiver's choices. Missing values remain distinct from explicit `false`, automatic/zero and an empty selection. Imported settings levels and image-cache budgets update their running UI/cache; automatic update checking does not start a request during import. Cached artwork, weather data, downloaded media, pairing identities, receiver permissions, trusted senders and HbbTV consent stay local.

Developers adding a preference must extend the backup mapping or document its local-state exception. `SettingsPreferenceCoverageTest` inventories mutable preferences independently of the export model, and the Companion classification test covers the nested schema-80 groups. Round-trip tests assert the restored preferences themselves, so a field omitted from both exports cannot silently pass.

Under **App & data › Diagnostics** (error log for release builds):

- **Write error log** (off by default): app warnings and errors, failed server calls (HTTP ≥ 400 and transport errors with method, host, path, duration — no query string), Media3/VLC/MPV playback errors, error notices and crashes. Rotating files in app storage, at most about 3 MB.
- **View log:** In-app log viewer on TV and phones, using the existing rotating diagnostic files. Shows up to the latest 2,000 entries with text search, severity filters, source tags, timestamp/thread details, and copy. While open it checks for file changes at most every 2.5 seconds; file IO/parsing run off the UI thread. Browsing an older entry freezes the list until the user refreshes. Past entries remain readable when logging is disabled; logs are device-local and excluded from backups and TV sync.
- **Download log (ZIP):** `device.txt` (app/Android version, device), `app.log` and `logcat.txt` (the app's own system log lines, including player output). Without a document picker (common on Android TV) the ZIP is saved to `Android/data/<app>/files/Download/`.
- Tokens, passwords, API keys, Authorization headers, cookies and `user:password@` in URLs are removed before writing; server addresses and paths stay for troubleshooting. **Clear log** deletes all files.

---

## 14. Development and build

### 14.1 Project layout (short)

- `app/` – Android app (Kotlin, Jetpack Compose, Hilt)
- `native/` / `scripts/build_mpv_android.sh` – MPV JNI
- `scripts/build_projectm_android.sh` – projectM
- `scripts/fetch_smarttube_engine.sh` – YouTube/SmartTube pins
- `smarttube_wrappers/` – host wrappers for SmartTube modules
- `gradle/external-versions.properties` – pinned external engines
- `build.sh` – main entrypoint for APK and native

### 14.2 Build requirements

- JDK **17**
- Android SDK / NDK (for native engines)
- Network access for dependencies and optional engine fetches
- Optional: `keystore.properties` for signed release artifacts (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`)

### 14.3 `./build.sh` (selection)

```bash
./build.sh debug          # MPV (if needed) + debug APK
./build.sh release        # release APK
./build.sh release-arm    # arm64-v8a + armeabi-v7a
./build.sh universal      # universal release APK (all ABIs)
./build.sh arm64          # arm64-v8a
./build.sh armv7          # armeabi-v7a
./build.sh x86            # x86 (emulator)
./build.sh x86_64         # x86_64 (emulator)
./build.sh all            # all Android artifacts
./build.sh mpv            # native MPV libraries only
./build.sh deps-check     # check Maven catalog pins (stable releases)
./build.sh deps-update    # update Maven catalog pins only
./build.sh deps-update media3 # optional single pin
./build.sh libs-check     # check updates for pinned engines
./build.sh libs-update    # update library pins (no build)
./build.sh cores-check    # check all emulator core pins
./build.sh cores-update   # update core pins only
./build.sh cores-update ppsspp # optional core selection
./build.sh cores-update --full # build every ABI/profile, not only arm64/optimized
./build.sh gen-keystore   # create keystore/release.jks
```

Native engines are built for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.  
Typical output under `dist/` (e.g. `ambient-tv-full-arm64-<version>.apk`, `ambient-tv-full-x86_64-<version>.apk`). Pre-release suffixes such as `beta`, `alpha` or `rc` keep the suffix and insert the build number before it (`ambient-tv-full-arm64-1.0.270-beta.apk`).

Environment variables include: `SKIP_MPV_NATIVE=1`, `REBUILD_MPV=1`, `MPV_ANDROID_REF`, `ADB_DEVICE` for `*-adb` modes.

A change to the MPV JNI shim (`native/ambientmpv/ambientmpv.c`) triggers a native MPV rebuild on the next build. libmpv logs to Logcat (`AmbientMPV`) at `warn` with credentials redacted; for verbose diagnostics run `adb shell setprop debug.ambienttv.mpv.log v` before starting playback (levels: `no`, `fatal`, `error`, `warn`, `info`, `status`, `v`, `debug`, `trace`). MPV playback state is event-driven: the JNI shim exposes a wakeup pipe and observed properties (pause, buffering, seeking, end, duration, codecs, decoder, track count); a waiter thread wakes the UI thread only when mpv has events.

External libraries: see [`EXTERNAL_LIBRARIES.md`](../EXTERNAL_LIBRARIES.md).

### 14.4 Tests

Unit tests live under `app/src/test/`. See [engineering validation](ENGINEERING_VALIDATION.md) for developer test procedures.

**Baseline profile:** `scripts/capture_baseline_profile.sh SERIAL` records on an Android 13+ device which app code runs while navigating and adds it to `app/src/main/baseline-prof.txt`. It uses the `profileCapture` build type (release code without obfuscation, not debuggable, installed beside the app). With `audit` instead of manual use, the UI performance audit drives the Home and library layouts. The profile is compiled at install time, in-app updates included.

---

### 14.5 Releases and versioning

Full and Modular have separate APK filenames and update manifests. Install Modular libraries under **Settings → Systems → System libraries** and restart to load them. The network panel's **Updates** page gathers available package updates. See [APK updates](app-updates.md) and [system libraries](system-modules.md#updates-all-downloadable-parts).

Pushing a `v*` tag runs `.github/workflows/release.yml`: it builds MPV natively via `build.sh`, the four signed release APKs (`arm64`, `armv7`, `x86`, `x86_64`) and the debug APKs (`…-debug.apk`), and attaches all of them plus `SHA256SUMS.txt` to one GitHub Release. Tags containing `alpha`, `beta` or `rc` become prereleases.

Required repository secrets: `AMBIENT_TV_KEYSTORE_BASE64` (base64 of the release keystore), `AMBIENT_TV_KEYSTORE_PASSWORD`, `AMBIENT_TV_KEY_ALIAS`, `AMBIENT_TV_KEY_PASSWORD`.

Versioning lives in `version.properties`:
- Local `./build.sh` APK builds reserve one `VERSION_CODE` per invocation and persist it (including both README version markers) only after all requested APKs and release packaging succeed. Direct Gradle/Android Studio artifact builds retain their existing configuration-time increment. Sync, tests-only, `clean` and CI (`CI` set) leave it unchanged; `-PversionCode=N` overrides. The file is not committed automatically.
- `VERSION_NAME` is used for local builds. Release builds take it from the tag without the leading `v` (`v1.0.0-beta` → `1.0.0-beta`) via `-PversionName` / `ORG_GRADLE_PROJECT_versionName`. APK file names use that value; a pre-release suffix (`beta`, `alpha`, `rc`, …) stays at the end and the current build number is inserted before it (`1.0-beta` → `1.0.270-beta`).
- On each counted build the version between the `<!-- version:start/end -->` and `<!-- version-badge:start/end -->` markers in both READMEs is rewritten.

## 15. Limits and notes

- **Failure reasons in notices:** connection tests, sign-ins (Plex, Jellyfin, Emby, YouTube), server connection notices and partial Home load failures name the concrete cause, e.g. “login rejected (HTTP 401)”, “no connection to 192.168.1.5:32400”, “HTTPS/certificate error”, “address not found”, “access to the local network is not allowed”. Tokens, passwords and URL parameters are stripped from error texts; details are also logged to logcat.

- No guarantee for every codec/bitstream/filter scenario on every device
- Files: no NFS Kerberos, no NFSv4.1+, NAS discovery via mDNS only; music folders support folder artwork, but not embedded covers
- Performance Low changes effective video/visual paths but does not permanently erase saved image profiles
- Third-party logos and upstream components have their own licenses (`third_party_licenses/`, About page)
- Trademarks: Plex, Jellyfin, Emby, YouTube, SmartTube, etc. belong to their respective owners; the app display name is in `branding.properties`

---

## 16. Current playback and gaming features

### Statistics and playback controls
- In **Playback settings → OSD & Info**, configure statistics cards independently; the same controls are available from the playback panel where supported. Cards cover FPS/refresh rate/resolution, frame drops, Nerd statistics, hardware/CPU, threads, game core, pacing and frame transport. Only metrics actually supplied by the active renderer or system are shown.
- Choose activation, detail level, individual metrics, edge position and priority. Automatic placement keeps playback/game cards on the left and hardware/transport on the right; six edge anchors, no centre anchor. Joined display, measured-size placement, panel avoidance and paging help keep statistics readable.
- Graph modes: Off, Single, Multiple, Automatic and On issues; choose available metrics, history window, height, smoothing and scaling. Missing samples are gaps, not zeros. Frame cadence deficit and actual dropped frames are separate. Three numbered configuration profiles are available; not all transient session state is saved.
- Playback output changes preserve subtitle choice and intended play/pause state where possible. Unavailable controls are disabled rather than invoking unsupported actions. Gaming has separate rewind/forward history navigation and optional Speed up during gameplay; fast-forward history requires a previously rewound position.
- SmartTube offers extended frame-rate and desired-quality selection; actual formats depend on the stream, renderer and device. A planned playback can target supported future SmartTube/Monogram live streams, Plex/Jellyfin/Emby films and episodes, and local/RomM games (experimental scheduling options where applicable). A reminder is not proof that the source is available.

### Game library, cores and picture processing
- Incremental ROM scans expose games as they are found, including NAS folders with shared Wake-on-LAN. Metadata enrichment, cancellation, clean title suggestions and system assignment are separate from source files. A–Z navigation includes #; game grids offer cover and landscape layouts. Catalog and installed resource management is available in Games settings.
- Select an emulator and build in game details/core settings. The only public signed Ambient TV profiles are Default (`baseline`), Optimized (`optimized`) and A57 (`optimized-a57`, ARM64 only). Original libretro Buildbot is a separate origin, not a fourth performance profile. Automatic selection and explicit defaults are distinct from a per-game choice; automatic A57 fallback is Optimized, then Default. JIT, PGO, LTO and renderer experiments are internal qualification mechanisms, not extra public profiles. Save states are shared across build variants, but compatibility is not guaranteed; keep an independent save before switching.
- Optional signed shader packs add RetroArch upscalers and advanced native Slang graphs, including supported multipass and LUT dependencies. Download/check/update/remove in Games playback settings; a missing pack falls back safely, without silently pretending the selected effect is active. Supported transfer-specific variants include SDR, PQ (HDR10), HLG and linear scRGB. They are not universally available for every shader or core.
- Frame transport offers Automatic / Prefer direct / Compatible, with experimental shared software framebuffers. Compatible Vulkan sources can use direct native presentation/Slang and deferred GLES bridge allocation or copying; screenshots, pause, secondary consumers and incompatible sources may still require materialization. Telemetry describes actual source transport and bridge copies, not a guarantee of zero copies through the full pipeline.
- Native HDR/FP16 handling includes negotiated PQ and linear scRGB paths, HLG output where supported, and finite linear scRGB OpenEXR HALF export. HDR capability depends on the core's actual frame format, renderer, swapchain and display; SDR-to-HDR is a separate conversion. See [frame transport audit](audits/2026-11-29-libretro-zero-copy.md) and [shader pack guide](OPTIONAL_RETROARCH_UPSCALERS.md).

### Video GPU paths and compatibility
- Experimental MPV/VLC Vulkan hardware-buffer transport and GPU processing extend eligible YUV input, motion smoothing (SVP), deinterlacing (BWDIF) and HDR handling. HDR10+ dynamic metadata, Dolby Vision base/enhancement-layer paths (FEL where supported), AV1 Profile 10 RPU handling and local playback recovery have been extended. These are conditional paths, not a blanket promise of Dolby Vision certification or support for every profile, stream, decoder or TV.
- Unsupported combinations use the documented fallback or report failure. Compatibility and performance depend on the decoder, GPU, stream metadata and firmware. See [MPV frame transport](mpv-frame-transport.md) and [VLC experimental integration](../native/vlc-aar/experimental/README.md).

### Settings, downloads and releases
- Current settings backup schema is **87**. Statistics card placement, activation, levels, metrics, options and profiles have explicit backup fields. Older imports leave absent values unchanged. Downloaded shader/core binaries and caches are local resources, not settings payloads; check availability after restoring. Developer coverage requirements are described in [engineering validation](ENGINEERING_VALIDATION.md).
- Signed public core releases follow the three-profile contract (Default, Optimized, A57); internal experimental artifacts are not public profile releases. Workflows plan the supported catalog and validate profiles, with incremental builds and reuse of unchanged assets. Release titles include dates; actual availability requires successful release qualification. The shader workflow publishes a dated release only for changed content, retaining one complete V4 archive (`shader-pack.zip`) per release and its signed manifest metadata for inexpensive update checks. Installation is explicit, not performed during game launch.
- Moonlight/Sunshine game streaming is part of the app (see 4.13).

## See also

- [DOCUMENTATION.de.md](DOCUMENTATION.de.md) – Deutsch
- [docs/README.md](README.md) – index
- [README.md](../README.md) · [README.de.md](../README.de.md) – GitHub overview

**Wake-on-LAN on opening a system:** In **Settings → Network → Wake-on-LAN**, Plex, Jellyfin, Emby and TVHeadend can independently enable **Wake on open**, without enabling automatic WOL at startup. This option defaults to off. An offline system always offers **Retry** on Home and in its source view, even if automatic WOL is disabled. It checks the service and machine first; only a machine that remains unreachable is woken when a valid MAC is available. Services sharing the same host/MAC are associated with the same physical machine; after waking, they are rechecked without waking other machines. Files and DLNA keep their own on-browse wake settings.
