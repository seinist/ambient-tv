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


## Follow-up implementation
- Joined mode fixes the width of edge groups and removes inter-card gaps. Manual anchors, side preferences and priority remain independent. It does not create one single composable for a group; renderer and popup windows remain separate.
- Graph configuration now has Off, Single, Multiple, Automatic and On issues, persistent metric choices, window, height, smoothing and scaling for the graph-capable cards. A single hardware sampling loop populates the selected histories. Frame drops and actual cadence deficit have separate histories, with missing target data represented as gaps. Small graph viewports fall back to the latest numerical value rather than drawing a clipped chart.
- Shared measured content pagination keeps titles visible, packs rows and entire graph children by measured height and shows page count. Very short or fully covered viewports still cannot guarantee readable statistics; TV/phone testing remains essential.
- Dedicated Moonlight card uses the existing stream metric subscription, with stable per-metric filtering and graph issue policy on PR #494 (commit 695c0bcdac9b8a0180ffaf552f800c8f18e83e54). The contract file is identical in both branches. The host can show the stream card without polling hardware. Moonlight needs both PRs for the full behavior.
- Added deterministic tests for joined placement, measured pagination, graph selection and backup persistence. No Android execution has been verified for the final branch.
- Device verification and successful CI remain release gates. Profiles remain three numbered persistent slots; FPS/Nerds/transport/threads do not gain additional independent graph telemetry, and manual session visibility is not fully captured by profiles.


## Additional history sources
- FPS: renderer-reported FPS (can fall back to source cadence), physical refresh rate, source rate if exposed, actual SVP state target (not measured interpolated FPS). No parsing or guessing of SVP state.
- Nerd stats: raw typed bitrate, estimated bandwidth, cache rate, total input bytes, buffer seconds, absolute A/V offset when provided.
- Game transport: bridge copy count per frame and GLES draws per second; no fabricated GPU transfer duration/upload throughput.
- CPU: per-core load and GHz; threads use TID plus process start ticks to isolate reuse, with observed thread count and top 6/64 individual histories according to detail. Hardware polling shared; graph intervals sample existing data. Group selectors rather than persisted per-thread IDs.
- Generic numeric units and bounded 120-second histories; missing observations are gaps. Added unit/identity/expiry tests. Android compile and device validation still pending.
