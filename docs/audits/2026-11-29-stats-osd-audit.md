# Statistics OSD integration audit — 2026-11-29

## Scope and changes
- Playback FPS, frame-drop, Nerd statistics, game core, pacing, transport, hardware, CPU core and thread cards share edge-oriented measured-size placement.
- Automatic default anchors are left for playback/game and right for hardware/transport. Six edge anchors preserve the old numeric corner mapping. No screen-centre anchor.
- Measured sizes, rather than activation preferences, reserve space. Owner checks prevent an outgoing renderer from clearing a replacement card.
- Overflow card pages and paginated detail rows; explicit metric IDs, per-card detail levels, persistent position/activation/metric selections and portable backup support.
- Unified backend and game panel entry ordering.
- Static review found and addressed legacy detail defaults, pacing automatic-mode visibility, empty transport cards and coincident page timers. Added layout and backup regression tests.

## Validation status
The Android build and tests have not been executed locally. CI for the final revision must be verified before merge. Added tests are not evidence of passing tests. Physical TV and phone checks remain necessary for popup coordinate conversion, drawer transitions, small viewport overflow and renderer replacement.

## Remaining scope / risks
- Full parity for independent card graph settings, refresh intervals, profiles, manual fine offsets/reordering, combined display, animation and per-card avoidance overrides is not implemented.
- Dedicated Moonlight integration must be coordinated with its own pending PR. External occupied-area reservation needs runtime verification.
- Very tall single cards and hardware media/graph content can still exceed available height; row pagination is not yet universal. Title-only cards can still occur for unsupported selected hardware/game metrics.
- Verify exact menu placement in all dedicated systems and preference migration with real existing configurations.
- No merge until outstanding scope and integration/CI review are resolved.
