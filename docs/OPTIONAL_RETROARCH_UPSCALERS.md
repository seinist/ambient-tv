# Optional RetroArch upscalers (stacked on PR #568)

Phase 1: the existing signed optional game shader channel gains a backwards-compatible V2
archive. V1 clients continue to receive shader-pack.zip; V2 clients prefer shader-pack-v2.zip.
The same pack ID and old preset IDs preserve existing selections. V2 adds MMPX, DDT,
OmniScale Legacy, Sharp Shimmerless and CleanEdge as external GLES programs. No new shader source is
added to the APK. The application still includes its existing default and pinned filters.

V2 is deliberately limited to one RetroArch vertex/fragment program, a normalized input
pass, an optional 2x/3x intermediate target and a final resolve. The manifest authenticates
format, scale, sampling flags and source hash. The existing bounded archive, atomic store,
explicit download and verified fallback remain in use. The release builder validates and
links each program with glslangValidator before signing. An independent PR workflow builds
and checks both archive formats using an ephemeral P-256 key, without publishing anything.
CleanEdge uses the pinned scale-mode defaults, with an explicit ES100 transpose and rounding
adaptation. Its included source dependency is recorded in the catalog. Existing V1 fragments are unchanged.
The source catalog records exact upstream URLs and Git blob identities. Adaptations are
GLES precision/API and opaque alpha fixes; Sharp Shimmerless preserves the source formula
with normalized input dimensions. MMPX uses a nearest viewport resolve; this differs from
the current Slang preset's bicubic presentation. OmniScale Legacy runs at viewport size
rather than the upstream fixed-scale preset.

## Remaining work, do not mark ready yet
- Compile/link, render fixtures, Android CI and device performance verification.
- Expand the signed schema to verified dependency closures (Slang multipass and LUTs,
  neural feature textures); implement immutable versioned storage with in-use leases,
  strict path/size/pass/geometry budgets and native Slang dispatch, without modifying
  #568's source transport or silently bypassing a selected filter.
- Migrate additional bundled shaders only after safe fallback and stable keys are in place.
- VectorScale, Bandlimit Pixel, FSR/NIS, HQx, remaining ScaleNx/xBR variants,
  classical interpolation, and ArtCNN/CuNNy NVL/NNEDI3 remain to be integrated.
- New presets currently use the existing GLES SDR/fallback path. Native PQ/HLG/scRGB
  processing needs algorithm-specific verification; never reinterpret an HDR source as SDR.
- GPL/other license texts and any shader-specific legal issues must be audited before release.
- Keep this PR based on feat/libretro-direct-frame-transport until #568 is ready. Merge
  this change into that branch, not main, after reconciling its final head and validating CI.

FSR 1.0 EASU (without RCAS) and Jinc2 are also included in the GLES pack. The full FSR chain remains open.

## Phase 2: signed native Slang (V3)
V3 preserves all V1/V2 selections and adds a signed closure of one viewport program,
or one fixed 2x/3x source pass plus a viewport resolve. No downloaded preset, include,
history, LUT, custom framebuffer format, native code or arbitrary paths are accepted.
Android materializes an immutable, verified, bounded process-lifetime snapshot of the
selected SDR chain and constructs its descriptor itself. Missing or unsupported
native chains continue through the existing authenticated GLES fallback. Native geometry
classification uses the generated fixed-scale filenames. No change to #568's core transport.
MMPX, CleanEdge, OmniScale Legacy and Sharp Shimmerless have native variants; FSR EASU and
Jinc2 join the GLES catalog. The package check builds V1/V2/V3 and compiles native stages.
Native variants are SDR-only until transfer-specific adaptation and verification.
DDT's current upstream Slang implementation differs algorithmically from the old GLES
port and is intentionally not paired yet. General multipass, neural feature/LUT support,
HDR, device verification and packaging existing built-ins remain open.
