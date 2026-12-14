# Ambient TV game picture filters

## Built-in selection

The existing eight native/picture options and fifteen compact original GLES
presets are joined by eight authentic Libretro filter families. All appear in
**Picture > Filter > Pixel & scaling**, including software cores such as SNES.
The system defaults are unchanged. Selections use stable `GameSettings` keys,
with the existing global/system/game precedence, backup and TV sync.

| Added filter | Key | GLES algorithm and presentation |
| --- | --- | --- |
| ScaleFX | `scalefx` | Five algorithm passes; two floating-point metric targets; 3x result and nearest presentation |
| SABR v3 | `sabr` | Edge interpolation at the game viewport size |
| xBR Level 2 | `xbr-lv2` | Edge interpolation at the game viewport size |
| xBRZ Freescale | `xbrz-freescale` | Edge interpolation at the game viewport size |
| 2xSaL | `2xsal` | 2x algorithm output followed by linear presentation |
| Super 2xSaI | `super-2xsai` | 2x algorithm output followed by nearest presentation |
| SuperEagle | `super-eagle` | 2x algorithm output followed by nearest presentation |
| ScaleHQ 2x | `scalehq2x` | 2x algorithm output followed by nearest presentation |

Every new GLES chain first copies the actual game image to a tightly sized
nearest-filtered source texture. This normalizes hardware framebuffer padding,
flipping, crop and rotation before the algorithms inspect neighbouring pixels.
It also makes ScaleFX's original-image reference refer to the picture **after**
any selected effect or HDR-to-SDR conversion. ScaleFX's software-source chain
uses seven GLES passes, eight with the optional prefix. Fixed 2x filters use
three; the other single-pass algorithms use two including the source copy.
Hardware sources also receive a renderer-owned 1x content-boundary copy when the
chain does not already declare an effective original pass. This protects older
neighbourhood filters too. At most nine passes are supported; intermediate
allocation limits still apply.

These are pinned upstream algorithms, with default parameters and preserved
copyright notices. They are separate from `GameRetroShaders`, whose fifteen
compact effects remain original approximations with five intensity steps.
The eight imported algorithms have no ineffective intensity slider: a strength
saved for a previous compact effect does not change them or block native Slang.

The selected GLES configuration is cached and only the selected chain is
compiled. Upstream originals and manifests are outside APK assets; generated
Kotlin strings are bundled once. No filter download or extra native runtime is
required. This source footprint is not a measurement of final APK size.

## Source provenance and reproduction

- GLSL: `libretro/glsl-shaders`, revision
  `a35069864b4bf30f8c8e740d57206543fb7e745e`.
- Slang: `libretro/slang-shaders`, revision
  `02bf134555c4595bd6b69be89feaff923da83754`.
- Super 2xSaI has no corresponding GLSL source in that pin; its Slang interface
  is adapted to GLES 100 while retaining its algorithm and license notice.
- The complete GLES source list, hashes and adaptation notes are in
  `third_party_assets/game_shaders/`. Generate/check with
  `python3 scripts/import_game_upscalers.py --check --validate`.
- Native Slang assets, hashes and packaged license texts are under
  `app/src/main/assets/games/slang/upstream/`. Check with
  `python3 scripts/check_game_slang.py`.

The GLES adapter changes API declarations, required precision and equivalent
GLES 100 syntax, not the filter algorithms. Slang uses the official presets,
including their own final interpolation where specified. Therefore exact
pixel-for-pixel output parity across the two APIs is not claimed.

## Switching, intermediate targets and colour

Programs and intermediate framebuffers are rebuilt together **before** a new
chain is drawn. Changing filters while paused does not depend on another core
frame arriving and does not reallocate or erase the retained source image.
Intermediate passes cannot accidentally render into the window and colour the
black side bars. Window clearing resets scissor and colour-write state inherited
from a hardware core.

GLES 2 supports bounded RGBA8 multipass chains. ScaleFX's signed metric buffers
need GLES 3 floating-point render targets; these use RGBA32F with high-precision
sampling. Unsupported formats, incomplete framebuffers, shader compile errors
or excessive intermediate allocations fall back safely. HDR-to-SDR conversion
must remain present in that fallback. Each GLES intermediate chain is capped at
128 MiB; an atomic replacement can briefly retain the old and new chains together.

The renderer distinguishes two input contracts: ordinary/RetroArch GLSL chains
read the preceding pass as their main texture, whereas native CUT2/CUT3 passes
read the original colour image plus preceding edge data. A prefix changes the
effective original colour image to its output. Mixing these contracts corrupts
colours and becomes particularly visible with SDR-to-HDR output.

HDR-to-SDR conversion precedes filtering and uses nearest sampling for pixel-art
algorithms. It runs only when the native source handshake and the current frame
confirm the requested transfer; an old menu selection cannot reinterpret SDR.
SDR-to-HDR10 encoding runs only after the last picture pass. That window pass is
always opaque; intermediate alpha is preserved for classification data. Native
Slang output remains SDR-only. The television HDR signal and visual behaviour depend on the Android GPU and display. See [HDR acceptance criteria](LIBRETRO_HDR_DEVICE_ACCEPTANCE.md).

## Native Vulkan Slang

Seventeen fixed presets are available to the existing opt-in native Vulkan WSI
path: the nine compact original effects and the eight authentic upscalers.
Only Vulkan cores with an SDR source/target and an eligible selection use it.
Software cores use the normal GLES path. External signed GLSL packs, additional
GLES effects and adjusted compact-effect intensity retain GLES presentation.
The filtered Vulkan path requires an opaque swapchain: librashader clears unused
output pixels to transparent black, so an alpha-composited surface would expose
underlying layers in the side bars. The raw native path also requires opaque
composition because core alpha is not a window transparency contract. Devices
without opaque support retain GLES.

The app copies the complete fixed dependency list for a selected preset into
private storage. Native code receives no arbitrary user preset path. Assets are
verified against packaged bytes; CI checks the pinned hashes, declared passes,
shader dependencies and source budgets. Native allocation estimates also bound
large source/viewport combinations before the shader runtime allocates them.

The already integrated, pinned Vulkan-only librashader runtime is built for all
four Android ABIs with 16-KiB ELF alignment. `SKIP_LIBRASHADER_NATIVE=1` still
produces a GLES-only APK and excludes that library. Nothing in this change adds
a second native shader runtime or promotes native HDR-through-Slang support.

## Verification

- GLES validation compiles and links all actual imported programs and every
  final program wrapped by the production SDR-to-HDR10 encoder.
- Slang validation compiles both stages of every bundled source to SPIR-V.
  The pinned host librashader C API also parses all seventeen presets.
- Mesa/EGL host regressions exercise the real patched production renderer:
  paused filter switches, black borders, source retention, framebuffer failure,
  floating metrics, earlier-pass references and padded/flipped hardware frames.
- A separate colour regression compares production SDR/HDR filtering against
  a numerical BT.2020/ST2084 reference at several SDR white levels.
- Kotlin tests cover selected filter dispatch, composition with effects/HDR,
  stable settings keys, scope precedence and the serialized settings map.
- Android CI compiles the app and native library for the supported ABIs.

These host and CI gates do not measure Shield/Philips/phone performance or
validate TV HDR signalling. Device checks should include repeated paused/live
filter changes, 4:3/integer-scaled side bars, 720p/1080p/4K output, background and
resume, and the filters with and without HDR enabled.

The follow-up [gaming HDR and Vulkan audit](LIBRETRO_GAMING_HDR_AUDIT.md) covers
all 31 built-ins and five optional pack filters, source packing, HDR input/output,
Vulkan aspect and synchronization, and the device-specific compatibility criteria.

## Signed optional packs

The signed optional game shader channel publishes only the complete V4 archive `shader-pack.zip`, containing GLES effects and scaling stages, native Slang programs and verified transfer-specific multipass graphs and LUTs. V1 limits (512 KiB compressed, 256 KiB extracted, 16 KiB per shader, 32 presets) do not describe the advanced format: V4 permits up to 8 MiB compressed, 16 MiB extracted and 64 presets, subject to the additional graph and path validation in the store.

The user explicitly checks, downloads, updates or removes the pack under Settings → Playback → Games. The publisher retains [dated shader releases](https://github.com/seinist/ambient-tv/releases) through [game-shaders.yml](../.github/workflows/game-shaders.yml), one complete archive per changed signed content revision. The app selects the newest published shader release; identical manifests do not create new versions. The signed manifest and signature are published separately for low-cost update checks; the archive must match the authenticated offer. No older archive generation is published or selected by the download channel. Install a complete V4 ZIP offline from the file browser (device, USB or NAS), also accessible through the shader settings import action. The embedded manifest and signature are sufficient; invalid archives cannot replace an installed pack. Installation replaces the same pack ID atomically; it does not install a separate copy for each release revision.

Native Slang supports eligible external graphs; a Vulkan core does not automatically require a GLES bridge. Unsupported sources, graph variants or missing files use verified fallback processing, with explicit transfer handling. Native PQ/HLG/scRGB variants are conditional, not universal. Pack selections travel with game settings; downloaded files remain local. See [optional RetroArch upscalers](OPTIONAL_RETROARCH_UPSCALERS.md) for the current format and update procedure.

Performance and HDR colour depend on the GPU, display and active transfer path. See [HDR acceptance criteria](LIBRETRO_HDR_DEVICE_ACCEPTANCE.md).
