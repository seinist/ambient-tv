#!/usr/bin/env python3
"""Build a non-published melonDS GLES candidate from the current core catalog."""
from pathlib import Path
import argparse
import json
import os
import subprocess
import tempfile

from core_build_policy import validate_catalog
from core_melonds_gles import prepare_engine, prepare_core_wrapper

ROOT = Path(__file__).resolve().parents[1]


def run(*args, **kwargs):
    subprocess.run([str(x) for x in args], check=True, **kwargs)


def checkout(destination, repo, revision):
    destination.mkdir()
    run("git", "-C", destination, "init", "-q")
    run("git", "-C", destination, "-c", "core.hooksPath=/dev/null", "fetch",
        "--depth", "1", repo, revision, timeout=300,
        env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
    run("git", "-C", destination, "-c", "core.hooksPath=/dev/null", "checkout", "--detach", "FETCH_HEAD")


def build(work, abi, ndk, prepare_only=False):
    catalog = json.loads((ROOT / "cores/cores.json").read_text())
    _, entries, _ = validate_catalog(catalog)
    core = next(c for c in entries if c["core"] == "melondsds")
    engine = core["melonds_engine"]
    if abi not in core["abis"]:
        raise ValueError(f"Unsupported melonDS ABI: {abi}")
    wrapper = work / "wrapper"
    source = work / "engine"
    checkout(wrapper, core["repo"], core["commit"])
    checkout(source, engine["repo"], engine["commit"])
    prepare_engine(source, engine["commit"])
    prepare_core_wrapper(wrapper, core["commit"])
    if prepare_only:
        print("PASS both catalog source revisions accepted the complete GLES candidate patcher")
        return
    toolchain = ndk / "build/cmake/android.toolchain.cmake"
    if not toolchain.is_file():
        raise ValueError("Android NDK toolchain is missing")
    build_dir = work / "build"
    run("cmake", "-S", wrapper, "-B", build_dir, "-G", "Ninja",
        "-DCMAKE_TOOLCHAIN_FILE=" + str(toolchain),
        "-DANDROID_ABI=" + abi, "-DANDROID_PLATFORM=android-29",
        "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON", "-DCMAKE_BUILD_TYPE=Release",
        "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON",
        "-DFETCHCONTENT_SOURCE_DIR_MELONDS=" + str(source),
        "-DMELONDS_REPOSITORY_URL=" + engine["repo"],
        "-DMELONDS_REPOSITORY_TAG=" + engine["commit"],
        "-DAMBIENT_GLES_RASTER_ONLY=ON", "-DENABLE_OPENGL=ON",
        "-DOPENGL_PROFILE=OpenGLES32", "-DENABLE_COMPUTE_RENDERER=OFF",
        *core.get("abi_args", {}).get(abi, "").split())
    commands = json.loads((build_dir / "compile_commands.json").read_text())
    for name in ("GPU3D_OpenGL.cpp", "GPU2D_OpenGL.cpp", "GPU_OpenGL.cpp",
                 "OpenGLSupport.cpp", "opengl.cpp"):
        selected = [c for c in commands if Path(c["file"]).name == name
                    and ("engine" in Path(c["file"]).parts or "wrapper" in Path(c["file"]).parts)]
        if not selected or not all("AMBIENT_GLES_RASTER_ONLY" in c.get("command", "") and
                                   "HAVE_OPENGLES32" in c.get("command", "") for c in selected):
            raise RuntimeError(f"GLES compile evidence missing: {name}")
    if any(Path(c["file"]).name == "GPU3D_Compute.cpp" for c in commands):
        raise RuntimeError("Unexpected desktop compute renderer in GLES candidate")
    run("cmake", "--build", build_dir, "--target", "melondsds_libretro", "--parallel", str(min(4, os.cpu_count() or 1)))
    outputs = list(build_dir.rglob("melondsds_libretro_android.so"))
    if len(outputs) != 1:
        raise RuntimeError(f"Expected one built candidate library, got {outputs}")
    host_tools = list((ndk / "toolchains/llvm/prebuilt").glob("*/bin/llvm-nm"))
    if len(host_tools) != 1:
        raise RuntimeError("Could not identify NDK llvm-nm")
    symbols = subprocess.check_output([str(host_tools[0]), "-D", "--defined-only", str(outputs[0])], text=True)
    for symbol in ("retro_init", "retro_load_game", "retro_run", "retro_unload_game"):
        if not any(line.split()[-1:] == [symbol] for line in symbols.splitlines()):
            raise RuntimeError(f"Missing libretro ABI export: {symbol}")
    print("PASS experimental GLES candidate compiled and linked:", outputs[0])
    # Never publish this candidate as a regular core; device validation is separate.


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--abi", default="arm64-v8a")
    parser.add_argument("--ndk", type=Path, default=Path(os.environ.get("ANDROID_NDK_HOME", "")))
    parser.add_argument("--prepare-only", action="store_true")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="ambient-melonds-gles-") as directory:
        build(Path(directory), args.abi, args.ndk.resolve(), args.prepare_only)


if __name__ == "__main__":
    main()
