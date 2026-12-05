# System-wide D-pad focus audit and implementation plan

## Reproduction and evidence
- Offline/locked detail: move from the reconnect action to the network icon, then Down; the reconnect card is no longer reachable reliably. DetailScreen registers detail:retry but does not pass onDown to PageUtilityBar.
- Playback settings: the pinned Simple/Advanced/Expert selector beside Back is difficult to reach; Right from body to scrollbar to Back is the existing intentional shortcut, not an adequate route to the leading footer control.
- Static findings: nested tvModalFocus owners in RightSidePanel and its body; generic right fallback moves to footer then up to eight further Right moves; InteractiveScrollbar forwards Right to actions; normal/lazy panels have different footer return and wrap semantics; vertical footer routes are unspecified; dynamically removed rows/scrollbars and opt-in exact scrollbar return require verification.
- Existing RightSideLazyPanelFocusTest and ScrollListFocusAudit explicitly require the old scrollbar-to-Back route. CompactPlaybackFooterTest lacks physical D-pad coverage.

## Target contract
Panel body, scrollbar, footer and popup each own their relevant key gestures. Body Up/Down traverses enabled rows. In the multi-action playback settings root, Up stops at the first row and a fresh Down at the last row reaches the leading footer action. Footer Up restores the last valid body target or a visible fallback; adjacent footer actions move directly Left/Right without a scrollbar detour. Scrollbar remains reachable laterally, scrolls vertically, and returns Left to its origin only while the saved viewport is unchanged (otherwise visible content). Right stops at the scrollbar edge in multi-action panels and selector popups. Existing single-action panels deliberately retain the tested scrollbar-to-Back shortcut and list wrapping; their footer Up now returns directly to content. No-overflow panels must retain reachable footer actions. Keep explicit browse A-Z/grid and confirmation-dialog shortcuts where appropriate; do not globally remove them. Preserve touch, pointer, keyboard, text editing, sliders, popup dismissal and held-key behavior.

## Work packages
- [x] Implement offline detail utility Down, including error state, busy/WOL, retry, and network panel return; add tests for both icon slots.
- [x] Introduce explicit contextual scrollbar edge policy; retain existing browse/dialog defaults.
- [x] Define panel footer entry/return, direct adjacent controls, and vertical boundary behavior; handle no overflow and disabled/dynamic rows.
- [x] Harmonize normal/lazy panel return ownership, avoid duplicate control registration and cancel superseded explicit boundary requests. Keep tested single-action shortcuts.
- [x] Statically audit dropdown trigger/popup, dynamic settings-level changes and focus restoration; isolate inherited focus contexts.
- [x] Trace shared panel/scrollbar integration and all PageUtilityBar call sites (static source audit). Cross-system UI/device regression execution remains pending.
- [x] Add regression coverage for new focus contracts, viewport lifetime, held/canceled keys, popup isolation, empty/non-scrollable panels, WOL and header fallback. Existing single-action shortcut assertions retained. Added Android instrumentation scenario; execution remains pending.
- [ ] Audit every change, run focused tests then full CI, review integration and fix findings. Device validation separate from host tests.

## Acceptance
Every visible enabled control is reachable without an accidental detour or focus escape. One key gesture produces at most one navigation transition; a held key does not accidentally activate or close a control. No global key listeners or polling introduced. Preserve existing behavior outside explicitly targeted contexts. Do not mark validation complete without actual test results.

## Deep audit follow-up
Source review covered the shared player panel host (Media3/MPV/VLC and provider surfaces), Spotify, radio/Telegram/YouTube/TVHeadend navigation usage, standalone gaming and Moonlight drawers, network status, ProjectM lazy presets, view options, photo/weather drawers, AppDialog, browse list/grid wrappers and independent UI-resolution popup windows. This is a call-path/source review, not a claim that each UI was exercised.

| Finding | Resolution |
| --- | --- |
| Snapshot-flow invalidation and focus callback ordering could restore a stale row or clear a newly focused leaf | Capture identity and viewport synchronously on body exit; guard saved group restoration; clear detached owners. Remove scroll collectors from panel focus memory. |
| A later key could be superseded by a delayed Down-boundary request | Cancel pending explicit boundary navigation on other key-downs, including keys handled by descendants. Multi-action top boundary stops instead of asynchronous wrap. |
| Empty bodies or vanished settings could fall back to Back or an invisible container | Prefer the leading footer action when present; never intentionally force Back when a safe selectable control exists. |
| Nested panels and popups could inherit unrelated browse, dialog or footer requesters | Reset navigation locals at the panel chrome/popup boundary; ensure registered controls belong to the owning View; keep player navigation and lifecycle ownership. |
| Non-scrollable panels could invoke scrolling against an unattached ScrollState | Use a non-scrollable modal focus route without scroll callbacks. |
| Generic icon actions lacked exact return registration | Register common icon controls; explicit registration is idempotent. |
| Error cards in YouTube, Telegram, gaming, ROMM, Moonlight and radio lacked an explicit Down target | Bind existing retry/Back actions to the utility rail; Spotify already binds its error action. Make PageUtilityBar Down callbacks return whether the request was accepted so failed direct requests fall through to ordinary search. |
| Single-action footer Up was still geometric and held/canceled lateral gestures could jump | Explicit Up-to-content for both normal and lazy panels; preserve the tested lateral shortcut; cancel superseded footer wraps and ignore canceled releases. |

### Validation
- Isolated Kotlin smoke test of the exact PanelReturnOrigin class (copied to a temporary local compiler harness): eight assertions passed for capture ordering, viewport mismatch, unmarked focus and detachment. This does not compile or exercise Compose.
- Added host-side tests in CompactPlaybackFooterTest, RightSideLazyPanelFocusTest, PanelFocusRescueTest, LockedDetailPreviewTest, and PageUtilityBarFocusTest.
- Extended ScrollListFocusAudit with a real D-pad multi-action playback footer scenario.
- No local Android SDK/Gradle checkout or connected device is available; GitHub Actions builds and Android tests are the remaining validation gate. Earlier workflow attempts were canceled by new commits, not proof of failure or success on the final head.
- Do not merge until the latest CI is checked and any failing focus tests are resolved.
