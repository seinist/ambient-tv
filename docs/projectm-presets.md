# projectM presets: audit and Android policy

The visualizer bundles a MilkDrop preset pack (`PROJECTM_PRESET_PACK`, default `cream`, pinned in
`gradle/external-versions.properties`). Not every preset of a desktop pack suits a TV: some do not
load or compile on OpenGL ES, a few draw nothing, and some cost many times the typical frame.

## What the app does with the audit

`native/ambientprojectm/preset-policy/<pack>.tsv` lists, per preset of the pinned pack revision:

- `exclude`: left out of the APK because it cannot load on any device: its equations do not
  compile in projectm-eval (`failed`), or it crashed or hung the renderer (`crash<signal>`,
  `hang`). Driver-specific results exclude nothing: a shader Mesa rejects (`shadererror`) or a
  preset that stays dark on llvmpipe may well work on a TV's GPU (a dark llvmpipe preset showed
  an image on Mesa's softpipe).
- `heavy`: frame time at least twice the pack's median. The preset stays in the APK and in
  the browser; the automatic rotation skips it while the visualizer runs constrained (24 fps
  saver, economy quality, or the adaptive resolution has stepped down; `ProjectMBrowser.constrained`).

- optimized (`<pack>-optimized.txt`): the per-pixel code of these presets is the same for every
  vertex of the warp mesh. `scripts/projectm_preset_optimizer.py` moves it to the end of the
  per-frame code, so projectM evaluates it once a frame instead of 1617 times (49×33 mesh), on the
  CPU that also feeds the TV's GPU. Only provably equal code moves (pure assignments whose inputs
  are the same for every vertex; nothing carried between vertices, no rand, memory, loops or
  registers), and only presets whose optimized form renders **pixel-identical** frames to the
  original on the deterministic audit build are listed. The list carries the optimizer's SHA-256;
  any change to the optimizer refuses the build until the list is verified again.

`scripts/build_projectm_android.sh` applies the policy when it copies the pack into the assets
(`scripts/projectm_preset_policy.py apply`), writing `index.txt` and `heavy.txt`. It refuses a
policy made for another pack revision. Packs without a policy are bundled whole.

## Running the audit (after a pack update)

The audit renders every preset with the pinned, patched projectM on Mesa's software GLES3
(llvmpipe, surfaceless EGL) at 480×270 with the app's default mesh (48×32), fed with a
deterministic beat. llvmpipe runs the GPU work on the CPU, so the times rank presets; they are
not a TV's frame times.

```bash
bash scripts/build_projectm_audit.sh /tmp/pm          # preset_audit and preset_render_hash
python3 scripts/projectm_preset_audit.py /tmp/pm/preset_audit <pack-checkout> <texture-pack>/textures audit.tsv
python3 scripts/projectm_preset_policy.py classify --audit audit.tsv \
    --pack cream --commit <PROJECTM_PRESETS_CREAM_COMMIT> --out native/ambientprojectm/preset-policy/cream.tsv
```

Verifying the optimizer (deterministic build: fixed 60 fps clock, fixed seeds):

```bash
bash scripts/build_projectm_audit.sh /tmp/pm          # preset_audit and preset_render_hash
python3 scripts/projectm_preset_optimizer.py <pack-checkout> /tmp/opt > optimized.txt
python3 scripts/projectm_preset_audit.py /tmp/pm/preset_render_hash <pack-checkout> <textures> orig.tsv \
    --only optimized.txt --size 160x90 --frames 180
python3 scripts/projectm_preset_audit.py /tmp/pm/preset_render_hash /tmp/opt <textures> opt.tsv \
    --only optimized.txt --size 160x90 --frames 180
python3 scripts/projectm_preset_policy.py verified --original orig.tsv --optimized opt.tsv \
    --pack cream --commit <PROJECTM_PRESETS_CREAM_COMMIT> --out native/ambientprojectm/preset-policy/cream-optimized.txt
```

## Shader translation

projectM translates each preset's HLSL warp and composite shaders to GLSL on the CPU at every
load (about 1.5 ms per shader on a desktop CPU, several times that on a TV). Patch
`0010-glsl-translation-cache` keeps the latest 24 translations, keyed by every input of the
translation (GLSL version, sampler and texture-size declarations, preprocessed source). The
background prewarmer translates the next preset first, so the visible preset switch skips the
HLSL parser and GLSL generator; the driver compile was already cached (patches 0004 and 0009).
Bundling pre-translated GLSL instead would add several megabytes per pack to the APK.

The audit is resumable and crash-tolerant; a full pack takes about 1.5 hours on two cores.
`scripts/projectm_preset_features.py` extracts the static cost features (per-vertex and per-point
code, shape instances, shader size, texture samples, blur levels, 3D noise) to explain the ranking.
