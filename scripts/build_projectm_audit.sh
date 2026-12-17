#!/usr/bin/env bash
# Host build of the pinned, patched projectM on Mesa GLES3 for the preset audit and the
# optimizer's pixel comparison (docs/projectm-presets.md). Deterministic: a fixed 60 fps clock
# and fixed random seeds, so the same preset renders the same pixels on every run.
#   scripts/build_projectm_audit.sh <work-dir>   ->  <work-dir>/preset_audit, <work-dir>/preset_render_hash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="$(mkdir -p "${1:?usage: $0 <work-dir>}" && cd "$1" && pwd)"
pin="$(sed -n 's/^PROJECTM_COMMIT=//p' "$root/gradle/external-versions.properties")"
[[ "$pin" =~ ^[0-9a-f]{40}$ ]]
src="$work/projectm-source"
if [[ ! -d "$src/.git" ]]; then
    git init -q "$src"
    git -C "$src" remote add origin https://github.com/projectM-visualizer/projectm.git
fi
git -C "$src" fetch -q --depth 1 origin "$pin"
git -C "$src" checkout -q --force --detach FETCH_HEAD
git -C "$src" clean -qfdx
git -C "$src" submodule update -q --init --recursive --depth 1
for patch in "$root"/native/ambientprojectm/patches/*.patch; do
    git -C "$src" apply "$patch"
done
python3 - "$src/src/libprojectM" <<'PY'
import sys
from pathlib import Path
lib = Path(sys.argv[1])
def edit(name, old, new, count=1):
    path = lib / name
    text = path.read_text()
    assert text.count(old) == count, f"{name}: {old!r}"
    path.write_text(text.replace(old, new))
# A fixed 60 fps clock per instance instead of the wall clock.
edit("TimeKeeper.hpp", "    int m_presetFrameB{};", "    int m_presetFrameB{};\n    long m_ambientFrames{};")
edit("TimeKeeper.cpp", "    auto currentTime = std::chrono::high_resolution_clock::now();\n\n"
     "    double currentFrameTime = std::chrono::duration<double>(currentTime - m_startTime).count();",
     "    double currentFrameTime = ++m_ambientFrames / 60.0;")
edit("MilkdropPreset/PresetState.cpp", "std::mt19937 randomGenerator(randomDevice());", "std::mt19937 randomGenerator(12345u);")
edit("Renderer/TextureManager.cpp", "std::default_random_engine rndEngine(rndDevice());", "std::default_random_engine rndEngine(12345u);")
# Name the failure: projectM's exceptions keep their message outside what().
edit("ProjectM.cpp", "        PresetSwitchFailedEvent(\"\", ex.what());",
     "        std::string reason = ex.what();\n"
     "        if (auto* e = dynamic_cast<const Renderer::ShaderException*>(&ex)) reason = \"shader: \" + e->message();\n"
     "        else if (auto* e = dynamic_cast<const MilkdropPreset::MilkdropCompileException*>(&ex)) reason = \"code: \" + e->message();\n"
     "        else if (auto* e = dynamic_cast<const MilkdropPreset::MilkdropPresetLoadException*>(&ex)) reason = \"load: \" + e->message();\n"
     "        PresetSwitchFailedEvent(\"\", reason);")
edit("ProjectM.cpp", "namespace libprojectM {", "#include \"MilkdropPreset/MilkdropPresetExceptions.hpp\"\n#include \"Renderer/Shader.hpp\"\n\nnamespace libprojectM {")
edit("Renderer/MilkdropNoise.cpp", "static_cast<uint32_t>(std::chrono::system_clock::now().time_since_epoch().count())", "12345u", count=2)
PY
cmake -S "$src" -B "$work/projectm-build" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_CXX_FLAGS_RELEASE="-O2 -DNDEBUG -DAMBIENT_PROJECTM_DIRECT_CLASSIC_COMPOSITE=1" \
    -DENABLE_GLES=ON -DBUILD_SHARED_LIBS=OFF -DENABLE_PLAYLIST=OFF -DENABLE_SYSTEM_PROJECTM_EVAL=OFF \
    -DENABLE_INSTALL=OFF -DENABLE_SDL_UI=OFF -DBUILD_TESTING=OFF >/dev/null
cmake --build "$work/projectm-build" --parallel "$(nproc)" >/dev/null
libraries=("$work/projectm-build/src/libprojectM/libprojectM-4.a")
while IFS= read -r library; do libraries+=("$library"); done < <(find "$work/projectm-build" -name '*.a' ! -name 'libprojectM-4.a' | sort)
for tool in preset_audit preset_render_hash; do
    g++ -O2 -std=c++17 -I "$src/src/api/include" -I "$work/projectm-build/src/api/include" \
        "$root/native/ambientprojectm/tests/$tool.cpp" -o "$work/$tool" "${libraries[@]}" -lEGL -lGLESv2 -lpthread
done
echo "Built $work/preset_audit and $work/preset_render_hash"
