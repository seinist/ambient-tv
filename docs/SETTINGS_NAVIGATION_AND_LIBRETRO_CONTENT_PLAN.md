# Settings navigation and downloadable game content

Status: implementation proposal. No runtime changes in this planning PR.

Baseline: main at `e3c380243ab39d68618fe48ed1988ddd8eaf2b2d`. Static audit of the existing navigation, library and core paths plus upstream catalogue research on 2026-12-19. Hardware reproduction and archive inspection are implementation tasks.

## 1. User experience

The Settings panel must always communicate the current destination, its parent and what Back will do. Pressing Back after opening a deeper view must return to the exact triggering row and its former viewport. This applies to Android TV remote, gamepad, keyboard and Android phone system/gesture Back. Keep the current Ambient TV design, sidebar, responsive headers and Simple/Advanced/Expert levels.

Example (German labels illustrative):

- Einstellungen › Spiele
- Einstellungen › Spiele › Systeme
- Einstellungen › Spiele › Systeme › Super Nintendo
- Einstellungen › Spiele › Systeme › Super Nintendo › Snes9x

Back from Snes9x selects Snes9x in Super Nintendo's emulator list; Back selects Super Nintendo in Systeme, with the original list position and expanded “Weitere Systeme”; Back selects Systeme in Spiele. The next Back reaches the Settings index according to the actual entry path. From a search result or shortcut, return via its recorded origin, including the original search result/query or caller.

Keep a short breadcrumb in the existing persistent header, independent of scrolling. Use a clearly visible current-page title, with parent path in smaller type. On narrow screens abbreviate middle ancestors and expose the full path through an accessible path action when necessary. Do not duplicate every heading and make each crumb a D-pad stop. Optional ancestor jump uses the same pop-to operation and restores the originating row. Preserve normal scroll bars and existing description field. Touch does not open the keyboard or force TV focus; it returns to the original scroll position.

## 2. Source audit

All paths below are under `app/src/main/java/com/ambient/tv/`.

| Path | Observed behavior / risk | Required change |
| --- | --- | --- |
| `ui/settings/SettingsNavigation.kt`, `SettingsHub.kt` | `SettingsViewEntry` records area/page/search/add/direct/area-open but no opener identity, subpage, tab, fold or scroll. `sameView` collapses pages by category. `restoreView` sets `lastPage` from the leaving category and clears landing. A cross-category link may have opened a specific row in a parent page. | Restore a concrete origin snapshot and treat a meaningful subdestination as part of the address. Distinguish menu cursor changes from opening a view. |
| `SettingsHub.kt` | `popHistory` parks focus, restores the view and waits one frame. In a restored category it requests panel focus; the category entry effect may also request focus. TV area-menu branches can bypass history, and nested Back is checked before menu ownership. | Single owner of the transition and focus request. Integrate panel/rail navigation and only consume Back for the active nested owner. |
| `SettingsIndexedList.kt`, `SettingsItemIndex` | Stable keyed list positions and reveal-tab/fold logic already exist for search. They are not used to store and restore the row that opened a destination. | Extend this infrastructure for stable row/child keys, visibility and return, reuse it for search. |
| `GamesSettingsPage.kt` | Page enum, selected system/core IDs, three special parent variables and `gamesSettingsParent` infer parent rather than record each transition. Search jumps directly to a page. Generic CORE outside a system falls back to SYSTEMS; ALL_CORES currently renders inline controls, so this is a structural hazard rather than a reproduced ALL_CORES-to-CORE route. | Record actual transitions and arguments, including shared pages opened from multiple sections. |
| `GamesSettingsPage.kt` | `GamingSettingsFocusMemory` is an in-memory page-to-key map. Requesters are registered only for composed rows. Return tries after one frame, then requests general content focus. “assigned:”/“other:” keys change when the system's group changes. | Persist stable system identity, restore group/viewport, then await registration of that row; conditional fallback. |
| `ui/games/GameLibraryScreen.kt` | Embedded manager has its own HOME/ADD/SOURCES/FOLDER state, system/DAT pickers, metadata UI and folder navigation; `handleBack` infers the hierarchy and `LaunchedEffect` requests generic Settings focus when these flags change. | Include the embedded manager in the same nested route/return model, with source, path and folder IDs. |
| `ui/mymedia/MyMediaSettings.kt`, `ui/moonlight/MoonlightSettings.kt` | Independent saveable page variables and writes to the shared mutable `SettingsNestedBackState.onBack`. Disposal unconditionally clears the callback. My Media uses inferred parents; Moonlight returns to root. Neither captures the opening row as part of the route. | Migrate owners and keep original row/address. Conditional unregister so a disposed owner cannot clear its successor's callback. |
| `ui/common/SettingsPresentation.kt` | Common `SettingsNavigationRow` accepts a modifier and click, but has no common stable destination/return key. | Offer shared registration and navigation semantics without changing visual styling. |
| `ui/settings/SettingsNetwork.kt` and source/account link pages | Cross-page links and NAS editors use different focus paths; the NAS editor already stores its explicit opener. | Reuse explicit opener semantics in the common return system. |

Existing tests `SettingsViewHistoryTest`, `SettingsNavigationTest`, `GamesSettingsNavigationTest` largely validate enum routes and parent mapping. Keep compatible route aliases; add tests asserting actual origin, viewport and rendered focus, rather than considering parent enums sufficient evidence.

## 3. Navigation architecture

Build on SettingsHub's existing saveable history and the common browse focus infrastructure (`ui/common/BrowseFocusReturn.kt`). Use one settings-scoped controller, not an additional competing NavHost or BackHandler.

Suggested model (names illustrative):

- Destination: area, category, nested destination IDs and bounded typed entity arguments; current view mode (index, search, catalogue, page) and origin (sidebar, shortcut, external caller).
- Return snapshot: stable opener key and optional child key, list anchor key/index/offset, selected tab, relevant expanded groups and search query; focus region (rail, header, content). Store per history entry, not only per category. Stable untranslated keys use system/core/folder/source/profile IDs; never persist FocusRequester objects.
- Push on actual activation, capturing the opener before changing state. Highlight/focus movement alone never pushes history. Avoid dropping a route merely because the same category was visited through a different subpage. Keep bounded saveable/sanitized state, migrate old history encoding and reject invalid/removed destinations. Direct-entry parents are synthesized only where required by declared shortcut behavior; the final exit returns to its caller.
- Back precedence: active modal/editor first (respect existing unsaved-changes confirmation), deepest active nested route next, then its actual history entry, then rail/areas, then caller. For rail-only movement, retain existing D-pad behavior and avoid replaying sibling page selection. Header Back, remote Back/Escape, system Back and on-screen controls invoke the same operation. Android predictive Back commits once; cancellation changes nothing. External SAF/pairing screens and playback shortcuts preserve return intent.
- Ownership: use a scoped registration/token or centralized stack; a child may consume Back only while active and only unregister its own registration. Do not allow nested callbacks or focus jobs to survive a route transition. Handle repeated Back while transitioning in order; one committed press pops one level, no double pop.
- Focus: save the *activated* row (touch activation may occur without focus). On return, suppress competing automatic focus repair, reveal its tab/fold/group, resolve the new keyed index, restore scroll and wait for actual layout/registration. Request focus once mounted, with a bounded cancellation-aware retry and route generation guard. Reuse browse focus slot/registry concepts where appropriate, avoid unbounded frame polling or eager composition. For system rows changing groups, resolve by entity ID and reveal the new group. If an item disappeared or became hidden/disabled, focus the nearest enabled sibling or its group header, then the page's defined initial target. Never jump to the app sidebar unless Back actually reaches it.
- Lifecycle: preserve saveable route, opener, list and relevant UI state through rotation, process recreation and external Settings links, without keeping hidden pages composed or creating a large state bundle. Do not retain credentials or draft passwords in navigation history. Breadcrumb derives from the same route stack, including search/deep-link entry; use localized labels.
- Migrate navigation links through common SettingsNavigationRow and stable item keys; nested reusable sections, dialogs and embedded library need sub-row identities as well as lazy-list item keys.

### Migration order

1. Pure reducer/serialization/restore policy and tests. Introduce a reusable route-aware header and return coordinator in Hub.
2. Games: all entries in GamesSettingsPage, systems/other systems, system/core lists including shared core settings, play/achievements, storage/shaders/system files/BIOS/cache, metadata and embedded folder/database manager. Retain the same focus path across installation, index refresh, reassignment, deletion, folded sections and scan result changes.
3. Other Settings: My Media root/library/source picker/unrecognized/Kodi; Moonlight root/hosts/profile quality/display; network/WOL/VPN/NAS, source setup/accounts cross-links, input/controller/key mappings, appearance/merged and folded playback pages, modules/updater/storage, backup/restore, diagnostics/log viewer, notifications and About. Inventory all `LocalSettingsNestedBack`, `LocalOpenSettingsPage`, navigation rows, header Back, local subpage enums, BackHandlers and exits into external routes. Classify modal versus destination and migrate real destination hops; keep simple value pickers modal. Audit master-detail TV and phone layouts separately. Include OSD Settings links and game detail links that open global Settings.
4. Integration audit: focus race conditions, route cancellation, invalidated keys, deep links, search, settings-level changes and caller restoration. Preserve localized headers and compact layouts; no blanket reset to first item.

## 4. RetroArch content downloader

### Verified upstream availability

The official Libretro content directory is [buildbot.libretro.com/assets/cores/](https://buildbot.libretro.com/assets/cores/). At review time the listing contained 56 directories, including engine content, console homebrew, demos, media and utilities. The actual downloadable game/data packages use that directory; no separate stable “Meta Packages” API was established. The following entries were verified from upstream directory listings (listed sizes only, not verified archive lengths or contents):

| Upstream package | Ambient system/core already defined | Target content layout to validate |
| --- | --- | --- |
| [DOOM](https://buildbot.libretro.com/assets/cores/DOOM/) / Doom (Shareware).zip (~1.9 MB), prboom.wad (~143 KB) | doom / prboom | Shareware IWAD plus the version-compatible prboom.wad (engine data, not a second game) |
| [Quake](https://buildbot.libretro.com/assets/cores/Quake/) / Quake (Shareware).zip (~8 MB); optional quake-colored-lighting-pack.zip | quake / tyrquake | id1/pak0.pak, optional separately reviewed lighting add-on |
| [Quake II](https://buildbot.libretro.com/assets/cores/Quake%20II/) / Quake II (Demo).zip (~35 MB) | quake2 / vitaquake2 | baseq2/pak0.pak and required companion data |

Upstream engine requirements: [PrBoom](https://docs.libretro.com/library/prboom/), [TyrQuake](https://docs.libretro.com/library/tyrquake/), [vitaQuake II](https://docs.libretro.com/library/vitaquake2/). The engine source license does not convey rights to the game data. Offer only individually verified redistributable/shareware/demo/free packages within their terms. No automatic acquisition of commercial full versions or BIOS files; offer import of the user's own legally obtained game data. Preserve edition and attribution, show license information. Do not mirror redistribution-restricted archives in Ambient releases. No artwork or files copied by this proposal.

### Mandatory coverage of every existing core

Full coverage is part of this PR's implementation scope. Doom and Quake are examples, not the scope boundary or the completion criterion. Resolve candidate packages for **every** core in the generated and shipped Ambient core inventory, including alternate/optimized cores, standalone and no-content engines, console emulators, and support-data-only packages. Reconcile `GameSystems.kt` with the actual supported core manifest, source channel, platform and ABI availability. A registered core alone does not establish that it has a downloadable package, that a binary is installed, or that its content can be launched. Treat a source-specific package as compatible only with the verified builds that accept its layout and data version.

There are two official upstream inputs:

- [Content Downloader](https://buildbot.libretro.com/assets/cores/): game files, demos, homebrew, engine data and optional extras.
- [Core System Files Downloader](https://buildbot.libretro.com/assets/system/): system/engine resources, bundled game data, runtime databases/assets and packages that may require separately obtained ROMs.

The second catalogue is mandatory too. There is no assumption that a package named after an engine contains a complete playable title. Classify each archive by inspected content and license before making installation available. Deduplicate editions appearing in both catalogues and shared dependencies by identity and verified digest, retaining distinct content versions, engine variants and language editions.

Additional verified directory entries as of 2026-12-19 (existence only; no archive was downloaded or launched):

| Upstream content | Registry mapping | Recipe/validation requirement |
| --- | --- | --- |
| [Tomb Raider](https://buildbot.libretro.com/assets/cores/Tomb%20Raider/) / Tomb Raider (Demo).zip | tombraider / openlara | Preserve original level, texture, cutscene and audio tree; use verified demo launch entry (e.g. DATA/TITLE.PHD if present and supported), OpenLara's real feature constraints. |
| [Cave Story](https://buildbot.libretro.com/assets/cores/Cave%20Story/) / english package; NXEngine (Cave Story).zip in system | cavestory / nxengine | Version-matched data tree and expected entry; distinguish game data from native executable code; no arbitrary execution. |
| [Wolfenstein 3D](https://buildbot.libretro.com/assets/cores/Wolfenstein%203D/) / shareware Wolfenstein 3D and Spear of Destiny, ecwolf.pk3; ECWolf.zip in system | wolf3d / ecwolf | Keep corresponding game data together, give support data precise ownership/version, validate entry per edition. |
| [ScummVM](https://buildbot.libretro.com/assets/cores/ScummVM/) / Mystery House; ScummVM.zip in system | scummvm / scummvm | Inspect game directory, detect supported game ID and generate validated .scummvm launcher if needed. Separate engine data, themes and game files. |
| [Cannonball](https://buildbot.libretro.com/assets/cores/Cannonball/) / CannonBall.zip; system package explicitly labelled ROMs required | cannonball / cannonball | Prepare launcher and resources, verify required user ROMs; no assumption that a complete OutRun game is included. |
| [Rick Dangerous](https://buildbot.libretro.com/assets/cores/Rick%20Dangerous/) / Rick Dangerous.zip; XRick system package | rickdangerous / xrick | Inspect supported data layout and choose explicit entry or no-content start as appropriate. |
| [DOS](https://buildbot.libretro.com/assets/cores/DOS/) / Commander Keen 1/4, Raptor, Wolfenstein 3D | dos / dosbox_pure | Inspect each archive, preserve DOSBox Pure content/container rules and edition/rights; no host executable launch. |
| [TIC-80](https://buildbot.libretro.com/assets/cores/TIC-80/) / carts and ZIP files | tic80 / tic80 | Inspect raw cartridges and archives, choose the verified loadable cart; per-title license and attribution. |

System resources explicitly listed upstream include Dolphin, PPSSPP, FinalBurn Neo hiscore, MAME 2003-Plus, PrBoom, ECWolf, NXEngine, ScummVM and XRick. Also inspect blueMSX, LRPS2, MAME 2003, QEMU, DirkSimple and Dinothawr: map only if the corresponding core is actually shipped and compatible, otherwise record the precise no-match reason. Verify blueMSX databases, Dolphin/PPSSPP assets, arcade hiscore/sample resources and ScummVM engine files as **support** packages when applicable. Avoid overwriting any Ambient-patched/bundled resource or user-installed BIOS; resolve precedence by core build, version, path ownership and verified digest. No system data creates a phantom game entry.

#### Entire upstream inventory: first-pass classification

The following lists cover all 56 content roots visible in the official index at review time. Grouping is a candidate mapping to be verified against the actual core manifest and each archive; it is not a statement of working launches.

| Upstream roots | Registry candidates / investigation |
| --- | --- |
| Arcade; Atari - 2600; Bandai - WonderSwan Color; Coleco - Colecovision; GCE - Vectrex; Mattel - Intellivision; SNK - Neo Geo Pocket | arcade, a2600, wswan, colecovision, vectrex, intellivision, ngp; verify each actual ROM/BIOS and core variant |
| NEC - PC Engine - TurboGrafx 16; NEC - PC Engine SuperGrafx | pce; verify selected core and SuperGrafx content |
| Nintendo - GameBoy; Nintendo - GameBoy Advance; Nintendo - Nintendo Entertainment System; Nintendo - Super Nintendo Entertainment System; Nintendo - Nintendo 64; Nintendo - Nintendo 3DS; Nintendo - Nintendo Virtual Boy; Nintendo - Pokemon Mini; Nintendo - GameCube - Wii | gb, gba, nes, snes, n64, n3ds, vb, pokemini, gamecube/wii; exact core, content and ABI compatibility |
| Sega - Dreamcast; Sega - Game Gear; Sega - Master System - Mark III; Sega - Mega Drive - Genesis; Sega - Saturn | dreamcast, megadrive variants, saturn; verify subplatform and disc/firmware requirements |
| Sony - PlayStation; Sony - PlayStation Portable | psx, psp; validate disc descriptor/companion files and optional resources |
| Cannonball; Cave Story; DOOM; DOS; Quake; Quake II; Rick Dangerous; ScummVM; Tomb Raider; Wolfenstein 3D | Existing engine mappings above and earlier table; explicit title/dependency recipes |
| TIC-80; WASM-4 | tic80, wasm4; cartridges and verified archive entrypoints |
| Arduous; ChaiLove; CHIP-8; Dinothawr; EasyRPG; Handheld Electronic Game; Jump 'n Bump; LowResNX; Lutro; MicroW8; PocketCDG; PuzzleScript; Super Bros War; Uzebox; VaporSpec; Vircon32 | No direct matching system ID established in the inspected registry; check actual core inventory and aliases/subsystems. If supported by an existing core, integrate in this PR. Otherwise record unsupported reason; do not make unsupported promises or fetch a foreign core automatically. |
| Images; Utilities; Video | Classify as non-game/test/utility content where appropriate. Expose through relevant verified supported core or support-data view when applicable, never as playable library games without matching capability. |

Maintain a machine-readable reconciliation report in CI, generated from both catalogues and Ambient's core inventory. For **each core** report supported content package IDs, required/optional resources, no package found, genuinely unsupported, or specific unresolved review reason. For **each discovered package** report compatible core IDs, launch mode (single file, archive-as-content, disc descriptor + companions, engine directory, no-content, user-ROM-required, support only), completeness, trust/license and validation result. Unknown upstream additions or changed packages trigger explicit inventory review, including when a new Ambient core is released. Missing mappings for eligible existing cores fail the content coverage check; avoid silently skipping packages due to unfamiliar filenames/paths. Unsupported and rights-blocked items are recorded with reason and excluded from installable offers. Updates may add new supported packages without app releases where generic validated recipes suffice; new launch behavior requires tested code changes.

Definition of done for the full feature: all eligible known packages for current supported cores resolved, correctly integrated and covered by recipe/install/launch tests; all other inventory entries accounted for with precise reasons. The initial reference packages can validate the infrastructure early, but the complete inventory and coverage review must occur in the same implementation effort.

### UI proposal

Add **Spiele- & Core-Pakete / Game & core content** as a visible optional entry in the existing Games library (and shortcut in Spiele settings / Library). A browsable catalogue uses Ambient's existing game cards, filters by platform/system/engine and supports search plus Installed/Available/Updates. Distinguish complete freeware/homebrew, shareware/demo, required engine/system data, optional add-ons and packages requiring user-owned game data. Surface required/optional resources in each compatible core's detail page, with Installed/Required/Available/Update state and shared install/uninstall ownership. Link completed playable packages into the existing games library. Reuse current detail views, progress/error surfaces, focus/Back model and existing per-game metadata/cover handling. Detail shows edition, source, download/extracted size, required core/data, platform support, license and free space. A single Install action with explicit download summary obtains compatible missing dependencies, imports the title and enables Play. Show incompatible/missing core honestly, allow cancel/retry and retain progress across views. Localize de/en and existing supported locales using current localization workflow.

Integrate this as a separate content channel with the same interaction conventions as cores and shaders. Content downloads must never silently replace the user's optimized core builds. No network or bulk install on opening the library, app boot or scanning a NAS.

### Integration with current code

- `games/GameSystems.kt` already defines prboom/tyrquake/vitaquake2, Wolfenstein, Cave Story, ScummVM, OpenLara and more. Its extension/entry recognition excludes engine support files such as prboom.wad. Use those system IDs, core compatibility and renderer capability rules. Do not add a competing emulator layer.
- `games/GameCoreManager.kt`, core manifest verification and `GameCoreResolver.kt`: resolve missing dependencies through existing signed Ambient core channels and selected source/ABI. Do not enable unsupported renderer, snapshots, rewind, netplay or achievements for these engines. Core installs follow normal explicit user action and source policy.
- `games/GameRomPreparer.kt` already stages directory-content games and maps id1/baseq2/baseq3/mission-pack roots. A package recipe supplies its precise launch entry and companion tree. Use the existing staging rules, check alternate source and existing user-data paths. Extend only where tested fixtures demonstrate a missing layout. Never select arbitrary .exe or first archive member as executable.
- `games/GameDataImporter.kt` manages BIOS/system files and is not a game-package installer (its wanted predicate excludes playable game files). Reuse validated system-file operations only for explicit dependencies. Keep game payloads in dedicated managed persistent storage separate from temporary ROM cache and saves/system data (`GameStorage.kt`).
- `games/library/GameLibraryRepository.kt` already indexes configured Files sources/folders, publishes library changes, and has a scan lock. Implement a bounded internal managed source or equivalent first-class repository input that does not require user SAF permissions. Preserve source/entry identity across updates and register/import through library transaction and scan APIs. If reusing addFolder, account for its existing-source check, duplicate constraints, 200-folder limit and portable preferences. Prefer one managed source with system-scoped folders and package registry, not one user Files source/folder for every package. Keep managed storage out of ordinary media scans, WOL, and user NAS settings. Preserve Favorites, history, metadata ID, manual overrides, save keys and backup/sync boundaries; never sync package bytes in app preferences.
- `games/GamePackageUpdates.kt` currently checks core/shader offers; add independent optional content updates, without expanding frequent startup work. Use package version/digest for idempotent install/update and explicit uninstall, with saves retained by default. Import full games separately with user-driven migration from demo saves only when compatible.

### Catalogue trust and transfer design

Generate a curated versioned content manifest from both allowlisted upstream directories in CI, rather than interpreting arbitrary upstream HTML as trusted install instructions on TVs. Use a bounded parser for real h5ai directory listings (verified HTML tables), strictly canonical HTTPS URL allowlist, no external redirects, parent links or recursive unrestricted crawl. Do not rely on an undocumented .index endpoint. Verify upstream download bytes in CI, inspect archive layout and licensing per package and pin hash, sizes, safe extraction recipe and license/source evidence; signed Ambient manifest distributed through an independent content channel using existing verification primitives. Quarantine unexpected changed hashes for review. Cache the last verified catalogue for offline browsing; transfers require explicit action and fresh or valid cached signed metadata.

Suggested manifest fields: schema version, package ID/version, localized title/edition/type, upstream URL, SHA-256, compressed/unpacked bounds, license and attribution URL, system ID, accepted core IDs or minimum supported build, dependency IDs/digests, launch path, allowed extracted entries and file digests, optional add-on compatibility. Distinguish packages that are playable from support payloads. Validate IDs, paths, all dependencies, duplicates, cycles, bounds and signature before presenting installable offers. Reject unknown versions rather than quietly treating them as trusted.

Transfer on IO with bounded concurrency, progress and cancellation, foreground continuation when needed, atomic staging on the target filesystem, quota/free-space check and cleanup of interrupted/orphaned downloads. Use existing archive guards (`GameArchivePaths`, `GameArchivePreflight`, `GameArchiveExtractionBudget`); check actual output bytes, member CRC/digest, counts, depth, compression ratio, path traversal/absolute paths, symlink/hardlink, conflicting names and nested archive bounds. Reject executable code delivery as content; specifically permitted data such as Cave Story's Doukutsu.exe must be validated and consumed by the engine as data only. Do not run external programs. Separate content vs dependency ownership and avoid overwriting user BIOS/ROM files. Transactionally expose only verified complete packages; coordinate uninstall/update with active GameRomPreparer leases, scan lock and save ownership. Failed update leaves previous playable version and user saves intact.

### Rollout

Phase A: build complete catalogue/core reconciliation and shared installer. Use representative packages covering single-file, cartridge, archive-as-content, multi-file directory (Tomb Raider, Cave Story, Quake, ScummVM), user-ROM-required (Cannonball) and support-only (Dolphin/PPSSPP etc.) to prove the shared model. Inspect actual archive contents, pin bytes, license, recognition, working core build and launch before enabling each entry.

Phase B: implement and validate every eligible package across both official catalogues for all present cores, including alternatives. Resolve every candidate from the inventory. Test offline launch when all dependencies are local. This is mandatory before the implementation PR is ready; any genuine unsupported or rights-blocked entry has a recorded reason.

Phase C: independent content manifest publication and update UI; storage management, repair, resume, download error recovery, safe uninstall and backup/restore. Add repository documentation and release notes.

## 5. Acceptance and validation

| Scenario | Expected result |
| --- | --- |
| TV: Settings > Games > Systems > Other systems > selected long-list system > selected core | Every Back restores exact initiating row, scroll and expansion. Header names current system/core. |
| Same settings page reached from two different parent rows, cross-link, storage/library or search | Each visit has its own return snapshot. Direct shortcut returns to correct caller. |
| Embedded folder manager, source picker, nested NAS path, metadata/DAT picker, return from SAF | Back closes only current modal/folder/subpage; restores exact opener. |
| My Media and Moonlight nested paths, accounts/WOL and settings-level-dependent tabs/folds | No stale child callback; correct location, no unexpected app exit. |
| User toggles focus/scroll rapidly, long list refreshes, core finishes installing, folder disappears, language changes | Exact stable row when present; nearest defined fallback otherwise. No broken focus or duplicate pop. |
| TV remote, gamepad, keyboard Back/Escape, visible Back, phone Back/swipe, rotation, process recreation | Same logical route behavior; phone scroll preserved, no forced keyboard; retain TV focus without flicker. |
| Fresh install of each eligible official game/data package across supported cores, missing/present compatible core, user-ROM dependency, offline relaunch | Install verifies data and dependencies; playable content appears once with correct title/edition and engine and launches with existing renderer options. Support packages appear only in the relevant core's data management; missing user ROMs are identified. |
| Low storage, network interruption, bad signature/digest, traversal, expansion bomb, duplicate path, incorrect layout, missing core, update in active session | Clear actionable error, cancellation/rollback and no partially indexed game. |
| Reinstall, update, uninstall, save/favorite/metadata retention and user's existing ROM library | Stable IDs, no duplicate library rows, no unrelated file changes or deleted saves. |

Tests: pure Kotlin reducer/codec/history/return fallback and catalogue/recipe/dependency policy; Compose/Robolectric tests asserting real restored semantics/focus plus scroll in lazy lists; Android instrumentation covering D-pad, system Back and nested pages; fixture-based archive/install/storage/scan/launch integration tests and native/core ABI availability checks. Test Android TV and phone (portrait/landscape), with at least one lower-end TV SoC. Include cancelled gestures, focus race, stale owner, missing row and state restoration. Test each eligible supported package/engine combination with licensed test content on a device; a successful JVM test is not runtime launch validation. Run affected tests while implementing and full PR checks, localization, integration audit and relevant native verification at the end. Measure settings entry/Back latency and no extra network activity or hidden-view allocations on low-end devices.

Implementation checklist (separate logical commits):

- [ ] Central navigation history, explicit opener capture, route-aware header and migration.
- [ ] Games settings and embedded manager complete, including shortcut/search/rail behavior.
- [ ] Remaining settings nested routes, external callers and focus regression audit.
- [ ] Signed content manifest/ingestion, archive verification and package installer.
- [ ] Full two-catalogue inventory and per-core reconciliation; all eligible playable/support/optional/user-ROM-dependent packages implemented and validated, including Tomb Raider and all other engines. CI coverage gate with explicit reasons for unavailable items.
- [ ] Game library, catalogue/details, update/storage and metadata/ownership integration.
- [ ] Full tests, device validation outcomes and final deep audit; resolve all relevant findings.

This document is the plan for future implementation. The planning PR does not modify Settings behavior, download any game archives or execute engines.
