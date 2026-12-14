# Optional RetroArch upscalers and shader packs

This guide describes the main-branch implementation after the integration of the original #568 shader work. It describes supported code paths, not a certification of device performance.

## Package formats and installation

- One signed complete optional game shader package (format V4), preserving stable selection keys. It includes the earlier GLES effects, GLES upscalers, intermediate scaling and native Slang programs, plus authenticated transfer-specific native graphs, multipass dependencies and bounded LUTs. Earlier archive formats are not published.
- Settings → Playback → Games: check availability/update, explicitly install or update, or remove. The app downloads the single fixed archive `shader-pack.zip` and requires its signed V4 metadata. The same ZIP can be installed offline from local storage, USB or NAS via the file browser or the shader settings import action. Its filename may differ; the signed embedded manifest and every resource are verified before atomic replacement. No detached files are required. The installed manifest is verified and the content revision is compared with separately published signed metadata; opening a game never triggers an archive download.
- The [shader releases](https://github.com/seinist/ambient-tv/releases) retain one complete archive per content revision. [game-shaders.yml](../.github/workflows/game-shaders.yml) verifies the archive and signed manifest, skips unchanged content and publishes a dated release only for a changed revision. The original mixed release is normalized to its complete historical V4 package. The app checks the newest published shader release independently of core and APK releases.
- Installation atomically replaces the pack. In-use native snapshots are independent of replacement/removal. Missing, invalid or unsupported content uses the safe verified fallback and the panel reports the effective effect. Pack binaries are not exported with settings; selection keys are portable.

## Picture processing

The catalog extends the original pixel-art upscalers (including MMPX, DDT, OmniScale Legacy, Sharp Shimmerless and CleanEdge), classical scaling and FSR/NIS-class processing, and supported advanced RetroArch native graphs. Exact preset availability is determined by the signed catalog and the runtime capabilities, not the format number alone. SDR, PQ, HLG and linear scRGB graph variants are explicit and transfer-specific; do not treat HDR samples as SDR or claim that every shader runs in every transfer.

V4 validates signed source hashes, allowed paths, pass/LUT dependencies, transfer selection and size limits. Arbitrary downloaded native binaries or arbitrary user-supplied RetroArch preset imports are not part of this package protocol. Source adaptations, dependencies and licensing are recorded in the source catalog. Native Slang dispatch and GLES fallback depend on core/image compatibility; HDR conversion is distinct from native HDR processing.

## Validation

The [package-check workflow](../.github/workflows/game-shader-pack-check.yml) checks package generation and source compilation. GPU performance, HDR colour, multipass behaviour and fallback vary across Android TV hardware; see [HDR acceptance criteria](LIBRETRO_HDR_DEVICE_ACCEPTANCE.md). A merged code path does not prove that a new signed release has already been published.

See [game picture filters](LIBRETRO_GAME_SHADERS.md) and the [frame transport audit](audits/2026-11-29-libretro-zero-copy.md).
