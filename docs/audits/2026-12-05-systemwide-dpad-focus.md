# System-wide D-pad focus audit and implementation plan

## Reproduction and evidence
- Offline/locked detail: move from the reconnect action to the network icon, then Down; the reconnect card is no longer reachable reliably. DetailScreen registers detail:retry but does not pass onDown to PageUtilityBar.
- Playback settings: the pinned Simple/Advanced/Expert selector beside Back is difficult to reach; Right from body to scrollbar to Back is the existing intentional shortcut, not an adequate route to the leading footer control.
- Static findings: nested tvModalFocus owners in RightSidePanel and its body; generic right fallback moves to footer then up to eight further Right moves; InteractiveScrollbar forwards Right to actions; normal/lazy panels have different footer return and wrap semantics; vertical footer routes are unspecified; dynamically removed rows/scrollbars and opt-in exact scrollbar return require verification.
- Existing RightSideLazyPanelFocusTest and ScrollListFocusAudit explicitly require the old scrollbar-to-Back route. CompactPlaybackFooterTest lacks physical D-pad coverage.

## Target contract
Panel body, scrollbar, footer and popup each own their relevant key gestures. Body Up/Down traverses enabled rows; a fresh Down at the last row reaches the leading footer action, or Back if alone. Footer Up restores the last valid body target or a visible fallback. Footer Left/Right moves directly between actual adjacent actions, with no scrollbar detour. Scrollbar remains reachable laterally, scrolls vertically, returns Left to origin (or visible content after paging), and Right stays at the edge for panels. No-overflow panels must retain reachable footer actions. Keep explicit browse A-Z/grid and confirmation-dialog shortcuts where appropriate; do not globally remove them. Preserve touch, pointer, keyboard, text editing, sliders, popup dismissal and held-key behavior.

## Work packages
- [ ] Fix offline detail utility Down, including error state, busy/WOL, retry, and network panel return; test both icon slots.
- [ ] Introduce explicit contextual scrollbar edge policy; retain existing browse/dialog defaults.
- [ ] Define panel footer entry/return, direct adjacent controls, and vertical boundary behavior; handle no overflow and disabled/dynamic rows.
- [ ] Harmonize normal/lazy panel owners; avoid duplicate key dispatch and asynchronous focus stealing.
- [ ] Audit dropdown trigger/popup, dynamic settings-level changes and focus restoration; preserve nested dialog isolation.
- [ ] Audit Media3/MPV/VLC, SmartTube, TVHeadend, games, Moonlight, network, ProjectM, photos, weather, view options, settings and browse grids.
- [ ] Update existing intentional shortcut tests only where policy changes; add physical D-pad regressions (with/without scrollbar, both directions, repeated keys, popup selection, dynamic content, empty body, nested panel, WOL).
- [ ] Audit every change, run focused tests then full CI, review integration and fix findings. Device validation separate from host tests.

## Acceptance
Every visible enabled control is reachable without an accidental detour or focus escape. One key gesture produces at most one navigation transition; a held key does not accidentally activate or close a control. No global key listeners or polling introduced. Preserve existing behavior outside explicitly targeted contexts. Do not mark validation complete without actual test results.
