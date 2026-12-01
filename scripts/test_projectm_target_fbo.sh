#!/usr/bin/env bash
# Build the pinned, patched projectM on Mesa GLES3 and check the Ambient TV target-FBO and
# 10-bit (HDR) composite path through the public C API.
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
pin="$(sed -n 's/^PROJECTM_COMMIT=//p' "$root/gradle/external-versions.properties")"
[[ "$pin" =~ ^[0-9a-f]{40}$ ]]
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
src="$work/source"
git init -q "$src"
git -C "$src" remote add origin https://github.com/projectM-visualizer/projectm.git
git -C "$src" fetch -q --depth 1 origin "$pin"
git -C "$src" checkout -q --detach FETCH_HEAD
test "$(git -C "$src" rev-parse HEAD)" = "$pin"
git -C "$src" submodule update --init --recursive --depth 1
for patch in "$root"/native/ambientprojectm/patches/*.patch; do
    git -C "$src" apply --check "$patch"
    git -C "$src" apply "$patch"
done
cp "$root/native/ambientprojectm/tests/target_fbo_test.cpp" "$src/src/libprojectM/ambient_target_fbo_test.cpp"
cat >> "$src/src/libprojectM/CMakeLists.txt" <<'CMAKE'

add_executable(ambient_target_fbo_test ambient_target_fbo_test.cpp)
target_compile_definitions(ambient_target_fbo_test PRIVATE USE_GLES PROJECTM_STATIC_DEFINE)
target_link_libraries(ambient_target_fbo_test PRIVATE projectM EGL)
CMAKE
export EGL_PLATFORM=surfaceless LIBGL_ALWAYS_SOFTWARE=1
cmake -S "$src" -B "$work/build" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_CXX_FLAGS="-DAMBIENT_PROJECTM_DIRECT_CLASSIC_COMPOSITE=1" \
    -DENABLE_GLES=ON -DBUILD_SHARED_LIBS=OFF -DENABLE_PLAYLIST=OFF \
    -DENABLE_SYSTEM_PROJECTM_EVAL=OFF -DENABLE_INSTALL=OFF \
    -DENABLE_SDL_UI=OFF -DBUILD_TESTING=OFF
cmake --build "$work/build" --target ambient_target_fbo_test --parallel 4
"$work/build/src/libprojectM/ambient_target_fbo_test"
if [[ -n "${KEEP_DIR:-}" ]]; then cp "$work/build/src/libprojectM/ambient_target_fbo_test" "$KEEP_DIR/"; fi
