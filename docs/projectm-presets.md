# projectM presets: audit and Android policy

The visualizer bundles a MilkDrop preset pack (`PROJECTM_PRESET_PACK`, default `cream`, pinned in
`gradle/external-versions.properties`). Not every preset of a desktop pack suits a TV: some do not
load or compile on OpenGL ES, a few draw nothing, and some cost many times the typical frame.

## What the app does with the audit

`native/ambientprojectm/preset-policy/<pack>.tsv` lists, per preset of the pinned pack revision:

- `exclude`: left out of the APK. It failed to load or compile on GLES (`failed`, `glerror`),
  crashed or hung the renderer (`crash<signal>`, `hang`), or still drew nothing after six seconds
  of music (`blank`).
- `heavy`: frame time at least 2.5 times the pack's median. The preset stays in the APK and in
  the browser; the automatic rotation skips it while the visualizer runs constrained (24 fps
  saver, economy quality, or the adaptive resolution has stepped down; `ProjectMBrowser.constrained`).

`scripts/build_projectm_android.sh` applies the policy when it copies the pack into the assets
(`scripts/projectm_preset_policy.py apply`), writing `index.txt` and `heavy.txt`. It refuses a
policy made for another pack revision. Packs without a policy are bundled whole.

## Running the audit (after a pack update)

The audit renders every preset with the pinned, patched projectM on Mesa's software GLES3
(llvmpipe, surfaceless EGL) at 480×270 with the app's default mesh (48×32), fed with a
deterministic beat. llvmpipe runs the GPU work on the CPU, so the times rank presets; they are
not a TV's frame times.

```bash
# Build projectM with the patches (see scripts/test_projectm_classic_composite.sh), then:
g++ -O2 -std=c++17 -I <src>/src/api/include -I <build>/src/api/include \
    native/ambientprojectm/tests/preset_audit.cpp -o preset_audit <build>/**/*.a -lEGL -lGLESv2
python3 scripts/projectm_preset_audit.py ./preset_audit <pack-checkout> <texture-pack>/textures audit.tsv
# Presets still dark after the short render, again for six seconds:
python3 scripts/projectm_preset_audit.py ./preset_audit <pack-checkout> <texture-pack>/textures long.tsv \
    --size 160x90 --frames 360 --only <dark-list>
python3 scripts/projectm_preset_policy.py classify --audit audit.tsv --long-audit long.tsv \
    --pack cream --commit <PROJECTM_PRESETS_CREAM_COMMIT> --out native/ambientprojectm/preset-policy/cream.tsv
```

The audit is resumable and crash-tolerant; a full pack takes about 1.5 hours on two cores.
`scripts/projectm_preset_features.py` extracts the static cost features (per-vertex and per-point
code, shape instances, shader size, texture samples, blur levels, 3D noise) to explain the ranking.
