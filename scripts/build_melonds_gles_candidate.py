#!/usr/bin/env python3
"""Build a non-published melonDS GLES candidate from the current core catalog."""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import shlex
import shutil
import subprocess
import tempfile

from core_build_policy import validate_catalog, verify_elf_abi, REQUIRED_EXPORTS, dynamic_dependencies
from core_build_policy import file_digest as digest
from check_elf_pages import load_alignments, MIN_ALIGN
from core_melonds_gles import prepare_engine, prepare_core_wrapper
from core_melonds_vulkan import compile_raster, compile_wrapper_screen
from core_melonds_vulkan_wrapper import prepare_native_wrapper, prepare_native_engine

ROOT = Path(__file__).resolve().parents[1]
MAX_MANIFEST_BYTES = 256 * 1024


def run(*args, **kwargs):
    subprocess.run([str(x) for x in args], check=True, **kwargs)


def checkout(destination, repo, revision):
    if not re.fullmatch(r"[0-9a-fA-F]{40}", revision):
        raise ValueError("Candidate requires a full upstream commit SHA")
    destination.mkdir()
    # Catalog pins are SHA-1 object IDs, independent of the host Git default.
    run("git", "-C", destination, "init", "-q", "--object-format=sha1")
    run("git", "-C", destination, "-c", "core.hooksPath=/dev/null", "fetch",
        "--depth", "1", repo, revision, timeout=300,
        env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
    fetched = subprocess.check_output(["git", "-C", str(destination), "rev-parse",
                                       "--verify", "FETCH_HEAD^{commit}"], text=True).strip()
    if fetched != revision.lower():
        raise ValueError("Fetched candidate commit does not match the catalog pin")
    run("git", "-C", destination, "-c", "core.hooksPath=/dev/null", "checkout", "--detach", fetched)


def validate_shaders(work, source, wrapper):
    """Compile and link the actual engine raster shaders before Android build."""
    shader_dir = source / "src/OpenGL_shaders"
    driver = ROOT / "scripts/native_melonds/translate_gles_shader.cpp"
    translator = work / "translate-gles"
    run("c++", "-std=c++17", "-Wall", "-Wextra", "-Werror", driver, "-o", translator)
    programs = [
        ("2DLayerPre", "2DLayerPre", ("oColor",)),
        ("2DSpritePre", "2DSpritePre", ("oColor",)),
        ("2DSprite", "2DSprite", ("oColor", "oFlags")),
        ("2DCompositor", "2DCompositor", ("oColor",)),
        ("FinalPass", "FinalPass", ("oTopColor", "oBottomColor")),
        ("Capture", "Capture", ("oColor",)),
        ("CaptureDownscale", "CaptureDownscale", ("oColor",)),
        ("3DClear", "3DClear", ("oColor", "oAttr")),
        ("3DClearBitmap", "3DClearBitmap", ("oColor", "oAttr")),
        ("3DRender", "3DRender", ("oColor", "oAttr")),
        ("3DFinalPass", "3DFinalPassEdge", ("oColor",)),
        ("3DFinalPass", "3DFinalPassFog", ("oColor",)),
    ]
    reviewed = {v+"VS.glsl" for v, _, _ in programs} | {f+"FS.glsl" for _, f, _ in programs}
    if {p.name for p in shader_dir.glob("*.glsl")} != reviewed:
        raise ValueError("Upstream raster shader catalog changed; update program bindings")
    count = 0
    failures = []
    for v, f, outputs in programs:
        for mode in ("normal", "wbuffer") if v == "3DRender" else ("normal",):
            vertex = work / f"{f}-{mode}.vert"
            fragment = work / f"{f}-{mode}.frag"
            for target, name, bindings in ((vertex, v+"VS.glsl", ()), (fragment, f+"FS.glsl", outputs)):
                target.write_bytes(subprocess.check_output([str(translator),
                    str(shader_dir / name), mode, *bindings]))
            result = subprocess.run(["glslangValidator", "-l", str(vertex), str(fragment)])
            if result.returncode:
                failures.append(f"{f}-{mode}")
            else:
                count += 1
    # The libretro compositor has its own embedded shader pair. Exercise
    # the exact fragment binding used in the patched wrapper too.
    vertex, fragment = work / "wrapper-screen.vert", work / "wrapper-screen.frag"
    for target, name, bindings in ((vertex, "melondsds.vert", ()), (fragment, "melondsds.frag", ("oColor",))):
        target.write_bytes(subprocess.check_output([str(translator),
            str(wrapper / "src/libretro/glsl" / name), "normal", *bindings]))
    if subprocess.run(["glslangValidator", "-l", str(vertex), str(fragment)]).returncode:
        failures.append("wrapper-screen")
    if failures:
        raise RuntimeError("GLES shader compilation failed: " + ", ".join(failures))
    print(f"PASS {count} engine GLSL ES program pairs plus the libretro compositor")


def install_native_headers(source, native, headers):
    """Keep a single physical file for shared GLES/Vulkan declarations.

    A second copy bypasses #pragma once, notably when the upstream
    Texcache includes the engine-root VRAM header before the Vulkan port.
    Check identical contents rather than silently accepting a stale copy.
    """
    for header in sorted(headers.glob("ambient_*.h")):
        shared = source / "src" / header.name
        if shared.exists():
            if shared.read_bytes() != header.read_bytes():
                raise ValueError(f"Shared renderer header differs: {header.name}")
            continue
        shutil.copy2(header, native / header.name)


def candidate_recipe(root, core, abi):
    paths = [root / "scripts/build_melonds_gles_candidate.py",
             root / "scripts/core_build_policy.py",
             root / "scripts/check_elf_pages.py",
             root / "scripts/core_melonds_gles.py",
             root / "scripts/core_melonds_vulkan.py",
             root / "scripts/core_melonds_vulkan_wrapper.py",
             root / "scripts/native_melonds/translate_gles_shader.cpp",
             *sorted((root / "scripts/native_melonds").glob("ambient_*.h"))]
    return {"core_sha256": hashlib.sha256(json.dumps(core, sort_keys=True,
                separators=(",", ":")).encode()).hexdigest(),
            "abi_args": shlex.split(core.get("abi_args", {}).get(abi, "")),
            "args": shlex.split(core.get("args", "")),
            "recipe_sha256": {str(path.relative_to(root)): digest(path) for path in paths}}


def verify_linkage(library, nm, readelf=None):
    # A libretro entry point must be callable, not just a dynamic symbol
    # with a matching name. POSIX nm output works with GNU and NDK LLVM nm.
    lines = subprocess.check_output([str(nm), "-D", "--defined-only", "--format=posix",
                                     str(library)], text=True).splitlines()
    callable_exports = set()
    for line in lines:
        fields = line.split()
        if len(fields) < 2 or fields[1] not in ("T", "W"):
            continue
        name = fields[0]
        # dlsym can resolve the unversioned name or its default version,
        # not a symbol exported solely under a non-default version.
        if "@" in name and "@@" not in name:
            continue
        callable_exports.add(name.split("@", 1)[0])
    # nm's T/W class describes section/binding, not the ELF symbol type.
    # Require STT_FUNC as well, including on the Linux ROM smoke path.
    symbol_reader = readelf if readelf is not None else shutil.which("readelf")
    if symbol_reader is None:
        raise ValueError("Host readelf is required for libretro ABI verification")
    symbols = subprocess.check_output([str(symbol_reader), "--dyn-syms", "--wide",
                                       str(library)], text=True).splitlines()
    function_exports = set()
    for line in symbols:
        fields = line.split()
        if (len(fields) < 8 or not fields[0].endswith(":") or fields[3] != "FUNC"
                or fields[4] not in ("GLOBAL", "WEAK")
                or fields[5] not in ("DEFAULT", "PROTECTED") or not fields[6].isdigit()):
            continue
        name = fields[7]
        if "@" in name and "@@" not in name:
            continue
        function_exports.add(name.split("@", 1)[0])
    missing = REQUIRED_EXPORTS - (callable_exports & function_exports)
    if missing:
        raise ValueError(f"Missing libretro ABI exports: {sorted(missing)}")
    if readelf is not None:
        dynamic_dependencies(str(readelf), library)


def candidate_nm(ndk):
    tools = list((ndk / "toolchains/llvm/prebuilt").glob("*/bin/llvm-nm"))
    if len(tools) != 1 or not tools[0].is_file() or not tools[0].with_name("llvm-readelf").is_file():
        raise ValueError("Could not identify NDK llvm-nm and llvm-readelf")
    return tools[0]


def candidate_elf_evidence(library, abi):
    identity = verify_elf_abi(library, abi)
    alignments = load_alignments(library)
    if not alignments or any(value < MIN_ALIGN for value in alignments):
        raise ValueError("Candidate does not support 16 KiB Android pages")
    return {**identity, "load_alignments": alignments}


def require_empty_output(output):
    if output.is_symlink() or (output.exists() and
                               (not output.is_dir() or any(output.iterdir()))):
        raise ValueError("Candidate output must be a new or empty directory")


def retain_candidate(output, built_library, abi, validate_vulkan, core, root=ROOT):
    """Expose the unpublished artifact only after both files are complete."""
    require_empty_output(output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".melonds-candidate-", dir=output.parent) as work:
        staging = Path(work) / "artifact"
        staging.mkdir()
        library = staging / "melondsds_libretro_android.so"
        shutil.copy2(built_library, library)
        manifest = {"candidate": "melonds-vulkan-raster" if validate_vulkan else "melonds-gles32-raster",
                    "publishable": False, "abi": abi, "native_vulkan_candidate": validate_vulkan,
                    "wrapper": {"repo": core["repo"], "commit": core["commit"]},
                    "engine": core["melonds_engine"], "library": library.name,
                    "sha256": digest(library), **candidate_recipe(root, core, abi)}
        manifest["elf"] = candidate_elf_evidence(library, abi)
        encoded = (json.dumps(manifest, indent=2, allow_nan=False) + "\n").encode("utf-8")
        if len(encoded) > MAX_MANIFEST_BYTES:
            raise ValueError("Candidate manifest exceeds 256 KiB")
        (staging / "candidate.json").write_bytes(encoded)
        read_candidate_manifest(staging / "candidate.json")
        # Same filesystem: replace only a missing or empty directory. If
        # another writer adds content, rename fails instead of deleting it.
        require_empty_output(output)
        os.replace(staging, output)


def read_candidate_manifest(descriptor):
    def unique_keys(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"Duplicate candidate manifest key: {key}")
            result[key] = value
        return result

    def reject_constant(value):
        raise ValueError(f"Invalid candidate manifest constant: {value}")

    # Candidate provenance has only integer, string, Boolean and container
    # fields. Bound the metadata read independently of the library size.
    with descriptor.open("rb") as stream:
        raw = stream.read(MAX_MANIFEST_BYTES + 1)
    if len(raw) > MAX_MANIFEST_BYTES:
        raise ValueError("Candidate manifest exceeds 256 KiB")
    # Python's parser recursion limit is version-dependent (newer versions
    # accept deeply nested arrays). Enforce a fixed schema-independent bound
    # before decoding; brackets in quoted or escaped strings are not structure.
    depth = 0
    quoted = escaped = False
    for byte in raw:
        if quoted:
            if escaped:
                escaped = False
            elif byte == 92:  # backslash
                escaped = True
            elif byte == 34:  # quote
                quoted = False
        elif byte == 34:
            quoted = True
        elif byte in (91, 123):  # [ {
            depth += 1
            if depth > 64:
                raise ValueError("Candidate manifest nesting exceeds 64 containers")
        elif byte in (93, 125):  # ] }
            depth -= 1
            if depth < 0:
                raise ValueError("Invalid candidate manifest nesting")
    try:
        manifest = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_keys,
                              parse_constant=reject_constant, parse_float=reject_constant)
    except RecursionError as exc:
        raise ValueError("Candidate manifest nesting exceeds parser limit") from exc
    if not isinstance(manifest, dict):
        raise ValueError("Candidate manifest must be a JSON object")
    return manifest


def verify_candidate(output, abi, validate_vulkan, core, root=ROOT):
    if output.is_symlink() or not output.is_dir():
        raise ValueError("Invalid candidate directory")
    if {path.name for path in output.iterdir()} != {"candidate.json", "melondsds_libretro_android.so"}:
        raise ValueError("Unexpected files in unpublished candidate directory")
    descriptor = output / "candidate.json"
    if descriptor.is_symlink() or not descriptor.is_file():
        raise ValueError("Invalid candidate manifest")
    manifest = read_candidate_manifest(descriptor)
    mode = "melonds-vulkan-raster" if validate_vulkan else "melonds-gles32-raster"
    expected = {"candidate": mode, "publishable": False, "abi": abi,
                "native_vulkan_candidate": validate_vulkan,
                "wrapper": {"repo": core["repo"], "commit": core["commit"]},
                "engine": core["melonds_engine"], "library": "melondsds_libretro_android.so",
                **candidate_recipe(root, core, abi)}
    # Accept only the manifest schema produced by retain_candidate. Unknown
    # claims must not survive verification, and JSON booleans must not
    # compare equal to integer provenance values.
    if (manifest.keys() != expected.keys() | {"sha256", "elf"}
            or any(json.dumps(manifest[key], sort_keys=True) != json.dumps(value, sort_keys=True)
                   for key, value in expected.items())):
        raise ValueError("Candidate provenance or non-publication contract mismatch")
    library = output / manifest["library"]
    if not library.is_file() or library.is_symlink() or digest(library) != manifest.get("sha256"):
        raise ValueError("Candidate library integrity mismatch")
    # Python equality treats True == 1; compare the canonical JSON
    # representations to require the actual integer ELF evidence types.
    if json.dumps(manifest.get("elf"), sort_keys=True) != json.dumps(
            candidate_elf_evidence(library, abi), sort_keys=True):
        raise ValueError("Candidate ELF identity mismatch")
    return manifest


def compile_definitions(command):
    """Read explicit compiler macro definitions, including later undefines."""
    args = command.get("arguments")
    if args is None:
        args = shlex.split(command["command"])
    definitions = {}
    i = 0
    while i < len(args):
        arg = args[i]
        i += 1
        if not arg.startswith(("-D", "-U")):
            continue
        option, value = arg[:2], arg[2:]
        if not value:
            if i == len(args):
                raise ValueError("Incomplete compiler macro option")
            value = args[i]
            i += 1
        name, _, definition = value.partition("=")
        if option == "-U":
            definitions.pop(name, None)
        else:
            definitions[name] = definition if "=" in value else "1"
    return definitions


def verify_compile_evidence(commands, source, wrapper, validate_vulkan):
    by_source = {}
    for command in commands:
        path = (Path(command["directory"]) / command["file"]).resolve()
        by_source.setdefault(path, []).append(command)
    expected_sources = [source / "src" / name for name in
        ("GPU3D_OpenGL.cpp", "GPU2D_OpenGL.cpp", "GPU_OpenGL.cpp", "OpenGLSupport.cpp")]
    expected_sources.append(wrapper / "src/libretro/render/opengl.cpp")
    required = ("AMBIENT_GLES_RASTER_ONLY", "HAVE_OPENGLES32")
    for path in expected_sources:
        selected = by_source.get(path.resolve(), ())
        if not selected or any(
                any(definitions.get(name) != "1" for name in required)
                for definitions in map(compile_definitions, selected)):
            raise RuntimeError(f"GLES compile evidence missing: {path.name}")
    native = source / "src/ambient_vulkan_candidate/renderer.cpp"
    if validate_vulkan:
        # The generated renderer alone does not establish that the real
        # engine and wrapper integration units participate in this build.
        for path in (native, source / "src/GPU.cpp",
                     wrapper / "src/libretro/render/render.cpp",
                     wrapper / "src/libretro/core/core.cpp"):
            if path.resolve() not in by_source:
                raise RuntimeError(f"Native Vulkan callback compilation missing: {path.name}")
    if not validate_vulkan and native.resolve() in by_source:
        raise RuntimeError("Unexpected native Vulkan callback compilation in GLES-only candidate")
    if any(path.name == "GPU3D_Compute.cpp" for path in by_source):
        raise RuntimeError("Unexpected desktop compute renderer in GLES candidate")


def candidate_build_environment(abi, ndk, host_smoke):
    """Resolve local build tools without fetching either upstream repository."""
    if host_smoke:
        nm = shutil.which("nm")
        if nm is None or shutil.which("readelf") is None:
            raise RuntimeError("Host nm and readelf are required")
        # Keep networking at the Android default: the pinned wrapper includes
        # <Net_PCap.h> unconditionally, which melonDS only exports with networking.
        return ["-DENABLE_JIT=OFF"], nm
    if ndk is None:
        raise ValueError("Android NDK toolchain is missing")
    toolchain = ndk / "build/cmake/android.toolchain.cmake"
    if not toolchain.is_file():
        raise ValueError("Android NDK toolchain is missing")
    return ["-DCMAKE_TOOLCHAIN_FILE=" + str(toolchain),
            "-DANDROID_ABI=" + abi, "-DANDROID_PLATFORM=android-29",
            "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
            # As in cores-build-shard.yml: the NDK only defaults 64-bit ABIs to
            # 16 KiB, but every published core (incl. armeabi-v7a) must use it.
            "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384",
            "-DCMAKE_MODULE_LINKER_FLAGS=-Wl,-z,max-page-size=16384"], candidate_nm(ndk)


def build(work, abi, ndk, prepare_only=False, output=None, validate_vulkan=False, host_smoke=False):
    if prepare_only and output is not None:
        raise ValueError("Preparation does not produce a candidate artifact")
    if host_smoke and (prepare_only or output is not None):
        raise ValueError("Host smoke is a test, not an artifact or preparation mode")
    if host_smoke and not validate_vulkan:
        raise ValueError("Host smoke requires the native Vulkan candidate")
    if output is not None:
        require_empty_output(output)
    catalog = json.loads((ROOT / "cores/cores.json").read_text())
    _, entries, _ = validate_catalog(catalog)
    core = next(c for c in entries if c["core"] == "melondsds")
    engine = core["melonds_engine"]
    if abi not in core["abis"]:
        raise ValueError(f"Unsupported melonDS ABI: {abi}")
    # Validate local build tools before fetching and patching upstream sources.
    # Preparation only needs shader tooling, and host smoke needs no Android NDK.
    if not prepare_only:
        platform_args, nm = candidate_build_environment(abi, ndk, host_smoke)
    wrapper = work / "wrapper"
    # Upstream adds FETCHCONTENT_BASE_DIR/melonds-src/cmake to its module
    # search path. Keep the locally patched checkout at that exact location.
    dependencies = work / "deps"
    dependencies.mkdir()
    source = dependencies / "melonds-src"
    checkout(wrapper, core["repo"], core["commit"])
    checkout(source, engine["repo"], engine["commit"])
    # Compile original engine shaders before GLES modifies any source.
    # This candidate compiles the native renderer and its 2D/3D callbacks against the real
    # upstream GPU/Texcache ABI and exposes only the unpublished candidate mode.
    if validate_vulkan:
        vulkan = work / "vulkan-shaders"
        compile_raster(source, vulkan)
        compile_wrapper_screen(wrapper, vulkan)
    prepare_engine(source, engine["commit"])
    if validate_vulkan:
        prepare_native_engine(source)
        native = source / "src/ambient_vulkan_candidate"
        native.mkdir()
        install_native_headers(source, native, ROOT / "scripts/native_melonds")
        shutil.copy2(vulkan / "raster_abi.h", native / "raster_abi.h")
        shutil.copy2(vulkan / "wrapper_abi.h", native / "wrapper_abi.h")
        (native / "renderer.cpp").write_text(
            '#include "ambient_melonds_renderer.h"\n'
            '#include "ambient_vulkan_presentation.h"\n'
            'namespace ambient::melonds::vk {\n'
            'std::unique_ptr<::melonDS::Renderer> makeNativeRenderer(\n'
            '    ::melonDS::NDS& nds,EmulatorQueue queue,\n'
            '    unsigned scale,bool better) {\n'
            '    return std::make_unique<EmulatorRenderer>(nds,queue,scale,better);\n'
            '}\n}\n')
        cmake = source / "src/CMakeLists.txt"
        cmake.write_text(cmake.read_text() + "\n"
            "target_sources(core PRIVATE ambient_vulkan_candidate/renderer.cpp)\n"
            "target_include_directories(core PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})\n"
            "target_link_libraries(core PRIVATE vulkan)\n")
    prepare_core_wrapper(wrapper, core["commit"])
    if validate_vulkan:
        prepare_native_wrapper(wrapper)
    validate_shaders(work, source, wrapper)
    if prepare_only:
        print("PASS both catalog source revisions accepted the complete GLES candidate patcher")
        return
    build_dir = work / "build"
    run("cmake", "-S", wrapper, "-B", build_dir, "-G", "Ninja",
        *platform_args, "-DCMAKE_BUILD_TYPE=Release",
        "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON",
        "-DFETCHCONTENT_BASE_DIR=" + str(dependencies),
        "-DFETCHCONTENT_SOURCE_DIR_MELONDS=" + str(source),
        "-DMELONDS_REPOSITORY_URL=" + engine["repo"],
        "-DMELONDS_REPOSITORY_TAG=" + engine["commit"],
        "-DAMBIENT_GLES_RASTER_ONLY=ON", "-DENABLE_OPENGL=ON",
        "-DOPENGL_PROFILE=OpenGLES32", "-DENABLE_COMPUTE_RENDERER=OFF",
        *shlex.split(core.get("args", "")),
        *shlex.split(core.get("abi_args", {}).get(abi, "")))
    commands = json.loads((build_dir / "compile_commands.json").read_text())
    verify_compile_evidence(commands, source, wrapper, validate_vulkan)
    run("cmake", "--build", build_dir, "--target", "melondsds_libretro", "--parallel", str(min(4, os.cpu_count() or 1)))
    outputs = list(build_dir.rglob("melondsds_libretro.so" if host_smoke else "melondsds_libretro_android.so"))
    if len(outputs) != 1:
        raise RuntimeError(f"Expected one built candidate library, got {outputs}")
    if host_smoke:
        verify_linkage(outputs[0], nm)
    else:
        candidate_elf_evidence(outputs[0], abi)
        verify_linkage(outputs[0], nm, nm.with_name("llvm-readelf"))
    print("PASS experimental GPU candidate compiled and linked:", outputs[0])
    if host_smoke:
        smoke = work / "libretro-smoke"
        run("c++", "-std=c++17", "-Wall", "-Wextra", "-Werror",
            "-I", dependencies / "libretro-common-src/include",
            ROOT / "scripts/native_melonds/ambient_libretro_smoke.cpp",
            "-lvulkan", "-ldl", "-o", smoke)
        run(smoke, outputs[0], wrapper / "test/nds/tests_sys_mem_regions.nds", work)
    # Never publish this candidate as a regular core; device validation is separate.
    if output is not None:
        retain_candidate(output, outputs[0], abi, validate_vulkan, core)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--abi", default="arm64-v8a")
    parser.add_argument("--ndk", type=Path, default=Path(os.environ.get("ANDROID_NDK_HOME", "")))
    parser.add_argument("--prepare-only", action="store_true")
    parser.add_argument("--validate-vulkan", action="store_true", help="Build the unpublished native Vulkan candidate and its experimental core option")
    parser.add_argument("--output", type=Path, help="Retain unpublished candidate and provenance for device testing")
    parser.add_argument("--verify-output", type=Path, help="Verify an unpublished Android candidate against the current catalog and recipe")
    parser.add_argument("--host-smoke", action="store_true", help="Run the real unpublished native core against a Vulkan test frontend")
    args = parser.parse_args()
    if args.verify_output:
        if args.host_smoke or args.prepare_only or args.output:
            parser.error("--verify-output cannot be combined with build modes")
        _, entries, _ = validate_catalog(json.loads((ROOT / "cores/cores.json").read_text()))
        core = next(c for c in entries if c["core"] == "melondsds")
        if args.abi not in core["abis"]:
            parser.error("Unsupported melonDS ABI")
        manifest = verify_candidate(args.verify_output, args.abi, args.validate_vulkan, core)
        nm = candidate_nm(args.ndk.resolve())
        verify_linkage(args.verify_output / manifest["library"], nm, nm.with_name("llvm-readelf"))
        print("PASS unpublished Android candidate provenance, library integrity and libretro linkage")
        return
    if args.prepare_only and args.output:
        parser.error("--prepare-only cannot be combined with --output")
    if args.host_smoke and (args.prepare_only or args.output):
        parser.error("--host-smoke is a test, not a publication or preparation mode")
    with tempfile.TemporaryDirectory(prefix="ambient-melonds-gles-") as directory:
        build(Path(directory), args.abi, args.ndk.resolve(), args.prepare_only,
              args.output.absolute() if args.output else None, args.validate_vulkan or args.host_smoke, args.host_smoke)


if __name__ == "__main__":
    main()
