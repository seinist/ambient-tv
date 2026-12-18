"""Reproducible Libretro build experiments; never publish an unvalidated candidate."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from core_acceleration_audit import AUDITED, audit_acceleration, compiler_commands, compile_source
from core_link_evidence import target_commands
from core_hotpath_patches import (prepare_hotpaths, replace_once, patched_sources, SUPPORTED as HOTPATH_CORES,
                                  BSNES_ARM_SWAP_OLD, BSNES_ARM_SWAP_NEW, BSNES_ARM_INIT_OLD,
                                  BSNES_ARM_CALL_OLD, BSNES_ARM_CALL_NEW)
from core_hotpath_remaining import prepare_remaining
from core_vulkan_frame_contract import prepare_vulkan_frame_contract
import subprocess
import struct
import sys

PROFILES = {
    "baseline": ((), ()),
    "o3": (("-O3",), ()),
    "thinlto": (("-flto=thin",), ("-flto=thin",)),
    "o3-thinlto": (("-O3", "-flto=thin"), ("-flto=thin",)),
    "tune-a57": (("-mtune=cortex-a57",), ()),
    "picodrive-sh2": ((), ()),
    "snes9x2010-threaded": ((), ()),
    "core-hotpaths": ((), ()),
    "optimized": (("-O3", "-flto=thin"), ("-flto=thin",)),
    "optimized-a57": (("-O3", "-flto=thin", "-mtune=cortex-a57"), ("-flto=thin",)),
    "yabause-arm64-jit": (("-O3",), ()),
    "citra-arm64-jit": (("-O3",), ()),
    "pgo-generate": (("-O3", "-fprofile-instr-generate", "-flto=thin"), ("-fprofile-instr-generate", "-flto=thin")),
    "pgo-use": (("-O3", "-fprofile-instr-use=ambient.profdata", "-Werror=profile-instr-out-of-date", "-flto=thin"), ("-fprofile-instr-use=ambient.profdata", "-flto=thin")),
}
PUBLIC_EXPERIMENTS = {"optimized", "optimized-a57"}
# Documented exceptions to the -O3 contract of the optimized profiles: upstream pins this level
# for runtime stability (ScummVM: some engines crash at -O2 and above under Clang). These cores
# keep the level for compiles and, through the link driver, for ThinLTO code generation.
UPSTREAM_STABILITY_LEVELS = {"scummvm": "-O1"}
# Same limit as GameCoreManager (MAX_CORE_BINARY) and core_release_snapshot.
MAX_CORE_BINARY_BYTES = 128 * 1024 * 1024
# These source corrections run even without an optimization profile.
COMPATIBILITY_HOTPATH_CORES = {"noods", "o2em", "pokemini", "sameboy", "pcsx_rearmed", "prosystem", "swanstation", "mednafen_psx_hw", "nestopia", "freeintv", "handy", "vecx", "race", "gambatte", "gearcoleco"}
PGO_PROFILES = {"pgo-generate", "pgo-use"}
ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"}
REQUIRED_EXPORTS = {
    "retro_init", "retro_deinit", "retro_api_version", "retro_get_system_info",
    "retro_get_system_av_info", "retro_set_environment", "retro_set_video_refresh",
    "retro_set_audio_sample", "retro_set_audio_sample_batch", "retro_set_input_poll",
    "retro_set_input_state", "retro_set_controller_port_device", "retro_reset",
    "retro_run", "retro_serialize_size", "retro_serialize", "retro_unserialize",
    "retro_cheat_reset", "retro_cheat_set", "retro_load_game",
    "retro_load_game_special", "retro_unload_game", "retro_get_region",
    "retro_get_memory_data", "retro_get_memory_size",
}


def selection(raw, available, label):
    if not raw.strip():
        return list(available)
    values = [part.strip() for part in raw.split(",")]
    if any(not value or value not in available for value in values):
        raise ValueError(f"Unknown or empty {label}: {raw}")
    if len(set(values)) != len(values):
        raise ValueError(f"Duplicate {label}: {raw}")
    return values


def validate_update_ref(ref):
    if ref == "HEAD":
        return
    if (not isinstance(ref, str) or not re.fullmatch(r"refs/heads/[A-Za-z0-9._/-]+", ref)
            or ".." in ref or "//" in ref or ref.endswith(("/", "."))
            or any(part.startswith(".") or part.endswith(".lock") for part in ref.split("/"))):
        raise ValueError(f"Invalid core update ref: {ref}")


CATALOG_FIELDS = frozenset({"abis", "cores", "comment"})
RECIPE_FIELDS = frozenset({"core", "repo", "commit", "build", "jni", "args",
                           "env", "cppflags", "melonds_engine", "abis",
                           "abi_args", "extended", "update_ref"})
MATRIX_RECIPE_FIELDS = RECIPE_FIELDS - {"abis", "abi_args", "extended", "update_ref", "melonds_engine"}


def unique_catalog_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"Duplicate core catalog JSON field: {key}")
        result[key] = value
    return result


def validate_catalog(catalog):
    if not isinstance(catalog, dict) or not isinstance(catalog.get("abis"), list) or not isinstance(catalog.get("cores"), list):
        raise ValueError("Invalid core catalog structure")
    if set(catalog) - CATALOG_FIELDS or ("comment" in catalog and not isinstance(catalog["comment"], str)):
        raise ValueError("Unknown or invalid core catalog field")
    declared_abis = catalog["abis"]
    if (not declared_abis or any(not isinstance(abi, str) for abi in declared_abis)
            or len(set(declared_abis)) != len(declared_abis) or not set(declared_abis) <= ABIS):
        raise ValueError("Invalid ABI catalog")
    entries = catalog["cores"]
    if any(not isinstance(entry, dict) or not {"core", "repo", "commit", "build"} <= entry.keys() for entry in entries):
        raise ValueError("Incomplete core catalog entry")
    ids = [entry["core"] for entry in entries]
    if not ids or any(not isinstance(core, str) for core in ids) or len(set(ids)) != len(ids):
        raise ValueError("Empty or duplicate core catalog")
    for entry in entries:
        if set(entry) - RECIPE_FIELDS:
            raise ValueError(f"Unknown core recipe field: {entry['core']}")
        if not re.fullmatch(r"[a-z0-9_]+", entry["core"]):
            raise ValueError("Unsafe core id")
        if (not isinstance(entry["repo"], str) or not re.fullmatch(
                r"https://github\.com/[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*", entry["repo"], re.ASCII)):
            raise ValueError("Invalid upstream repository")
        if not isinstance(entry["commit"], str) or not re.fullmatch(r"[0-9a-f]{40}", entry["commit"]):
            raise ValueError("Expected a full pinned commit")
        update_ref = entry.get("update_ref", "HEAD")
        validate_update_ref(update_ref)
        engine = entry.get("melonds_engine")
        if "melonds_engine" in entry or entry["core"] == "melondsds":
            if (entry["core"] != "melondsds" or not isinstance(engine, dict)
                    or set(engine) != {"repo", "update_ref", "commit"}
                    or not isinstance(engine["repo"], str)
                    or not re.fullmatch(r"https://github\.com/[A-Za-z0-9][A-Za-z0-9_.-]*/[A-Za-z0-9][A-Za-z0-9_.-]*", engine["repo"], re.ASCII)
                    or not isinstance(engine["commit"], str)
                    or not re.fullmatch(r"[0-9a-f]{40}", engine["commit"])):
                raise ValueError("Invalid melonDS engine dependency")
            validate_update_ref(engine["update_ref"])
        for field in ("args", "cppflags", "env", "jni"):
            if field in entry and (not isinstance(entry[field], str) or any(c in entry[field] for c in "\r\n\x00")):
                raise ValueError(f"Invalid core build field: {field}")
        supported = entry.get("abis", declared_abis)
        if (not isinstance(supported, list) or not supported or any(not isinstance(abi, str) for abi in supported)
                or len(set(supported)) != len(supported) or not set(supported) <= set(declared_abis)):
            raise ValueError("Invalid core ABI list")
        overrides = entry.get("abi_args", {})
        if not isinstance(overrides, dict) or any(not isinstance(x, str) or any(c in x for c in "\r\n\x00") for x in overrides.values()) or not set(overrides) <= set(supported):
            raise ValueError("Invalid ABI-specific build arguments")
        if engine is not None and ("MELONDS_REPOSITORY_" in entry.get("args", "") or any(
                "MELONDS_REPOSITORY_" in value for value in overrides.values())):
            raise ValueError("melonDS engine override must come from the catalog dependency")
        if "extended" in entry and not isinstance(entry["extended"], bool):
            raise ValueError("Invalid extended core flag")
        if not isinstance(entry["build"], str) or entry["build"] not in {"ndk", "cmake"}:
            raise ValueError("Unknown build system")
        if entry["build"] == "ndk" and not entry.get("jni", "").strip():
            raise ValueError("Missing JNI path")
        # NDK: the directory holding jni/Android.mk. CMake: an optional source subdirectory
        # (the project's CMakeLists.txt is not at the repository root, e.g. WASM-4).
        if "jni" in entry:
            jni = Path(entry["jni"])
            if not entry["jni"].strip() or jni.is_absolute() or ".." in jni.parts:
                raise ValueError("Unsafe JNI path")
    return declared_abis, entries, ids


def plan(catalog, event, ref, publish, cores="", abis="", profile="baseline", comparison="none", pr_diagnostics_only=False):
    if profile not in PROFILES:
        raise ValueError("Unknown build profile")
    declared_abis, entries, ids = validate_catalog(catalog)
    by_id = {entry["core"]: entry for entry in entries}
    if event not in {"push", "pull_request", "workflow_dispatch"}:
        raise ValueError("Unsupported build event")
    if comparison not in {"none", "baseline-thinlto", "o3-o3-thinlto"}:
        raise ValueError("Unknown comparison matrix")
    if comparison != "none" and (event != "workflow_dispatch" or publish or profile != "baseline"):
        raise ValueError("Paired comparisons require an artifact-only manual dispatch and baseline profile")
    if profile in {"citra-arm64-jit", "yabause-arm64-jit"}:
        if event != "workflow_dispatch" or publish or comparison != "none":
            raise ValueError("ARM64 JIT profiles are artifact-only candidates")
        cores = cores or ("citra2018" if profile == "citra-arm64-jit" else "yabause")
        abis = abis or "arm64-v8a"
    if profile in {"pgo-generate", "pgo-use"}:
        if event != "workflow_dispatch" or publish or comparison != "none" or not cores or not abis:
            raise ValueError("PGO requires an artifact-only manual dispatch with one explicit core and ABI")
        if "," in cores or "," in abis:
            raise ValueError("PGO profiles must be trained for exactly one core/ABI")
    # Narrow specialized experiments instead of silently applying them to unrelated cores.
    if profile == "picodrive-sh2":
        if event != "workflow_dispatch" or publish:
            raise ValueError("PicoDrive SH2 candidate is artifact-only")
        cores = cores or "picodrive"
        abis = abis or "arm64-v8a"
    if profile == "core-hotpaths":
        if event != "workflow_dispatch" or publish:
            raise ValueError("Source hotpath candidates are artifact-only")
        cores = cores or ",".join(sorted(HOTPATH_CORES))
    if profile == "snes9x2010-threaded":
        if event != "workflow_dispatch" or publish:
            raise ValueError("Snes9x2010 threaded renderer candidate is artifact-only")
        cores = cores or "snes9x2010"
    if profile in {"tune-a57", "optimized-a57"}:
        abis = abis or "arm64-v8a"
    chosen_cores = selection(cores, ids, "core")
    chosen_abis = selection(abis, declared_abis, "ABI")
    if profile in {"citra-arm64-jit", "yabause-arm64-jit"} and (chosen_cores != ["citra2018" if profile == "citra-arm64-jit" else "yabause"] or chosen_abis != ["arm64-v8a"]):
        raise ValueError("JIT candidate requires its designated ARM64 core")
    if profile == "picodrive-sh2" and (chosen_cores != ["picodrive"] or chosen_abis != ["arm64-v8a"]):
        raise ValueError("PicoDrive SH2 candidate requires PicoDrive on arm64-v8a")
    if profile == "core-hotpaths" and not set(chosen_cores) <= HOTPATH_CORES:
        raise ValueError("No reviewed source hotpath patch for selected core")
    if profile == "snes9x2010-threaded" and chosen_cores != ["snes9x2010"]:
        raise ValueError("Threaded renderer candidate requires Snes9x2010")
    if profile in {"tune-a57", "optimized-a57"} and chosen_abis != ["arm64-v8a"]:
        raise ValueError("Cortex-A57 tuning is initially restricted to arm64-v8a")
    if publish or event == "push":
        public_push = event == "push" and not publish and profile in PUBLIC_EXPERIMENTS
        expected_abis = {"arm64-v8a"} if public_push and profile == "optimized-a57" else set(declared_abis)
        if (ref != "refs/heads/main" or (profile != "baseline" and not public_push)
                or set(chosen_cores) != set(ids) or set(chosen_abis) != expected_abis):
            raise ValueError("Automatic releases require the full public profile catalog on main; stable publish requires baseline.")
    if event == "pull_request":
        if publish:
            raise ValueError("PRs may never publish cores")
        # Baseline/ThinLTO plus real dynarec/SIMD smoke builds and two narrow candidates.
        jobs = [(core, abi, variant)
                for core in ("mgba", "snes9x")
                for abi in ("arm64-v8a", "armeabi-v7a")
                for variant in ("baseline", "thinlto")]
        jobs += [(core, abi, "baseline")
                 for core in ("gpsp", "pcsx_rearmed")
                 for abi in ("arm64-v8a", "armeabi-v7a")]
        jobs += [("mupen64plus_next_gles3", abi, "baseline") for abi in ("x86", "x86_64")]
        jobs += [("mupen64plus_next_gles3", "arm64-v8a", "baseline"),
                 ("picodrive", "arm64-v8a", "baseline"),
                 ("picodrive", "arm64-v8a", "picodrive-sh2"),
                 ("snes9x", "arm64-v8a", "tune-a57")]
        # Fast PR gate: exercise both toolchains and all audited Android backends.
        jobs += [(core, "arm64-v8a", variant)
                 for core in ("snes9x", "mgba")
                 for variant in ("o3", "o3-thinlto")]
        jobs += [(core, "arm64-v8a", "baseline")
                 for core in ("parallel_n64", "mednafen_psx_hw", "swanstation")]
        # The two dedicated candidates already apply the same source patches;
        # avoid duplicate source-only builds at the 256-job Actions limit.
        jobs += [(core, "arm64-v8a", variant) for core in sorted(HOTPATH_CORES - {"picodrive", "snes9x2010"})
                 if core not in by_id or not by_id[core].get("extended")
                 for variant in ("baseline", "core-hotpaths")]
        jobs += [("pcsx_rearmed", "x86_64", "baseline"),
                 ("gpsp", "x86", "baseline"),
                 ("snes9x2010", "arm64-v8a", "baseline"),
                 ("snes9x2010", "arm64-v8a", "snes9x2010-threaded")]
        # The new recipes need full ABI coverage before they can be released.
        # Keep the established targeted smoke jobs and validate each extended
        # core on all its supported ABIs in baseline/optimized, plus A57 on ARM64.
        original = [entry["core"] for entry in entries if not entry.get("extended")]
        extended = [entry["core"] for entry in entries if entry.get("extended")]
        if extended:
            jobs += [(core, abi, variant) for core in extended for abi in declared_abis
                     for variant in ("baseline", "optimized")]
            jobs += [(core, "arm64-v8a", "optimized-a57") for core in extended]
        else:
            jobs += [(core, abi, "optimized") for core in original for abi in declared_abis]
            jobs += [(core, "arm64-v8a", "optimized-a57") for core in original]
    elif comparison != "none":
        variants = ("baseline", "thinlto") if comparison == "baseline-thinlto" else ("o3", "o3-thinlto")
        jobs = [(core, abi, variant) for core in chosen_cores for abi in chosen_abis for variant in variants]
    else:
        jobs = [(core, abi, profile) for core in chosen_cores for abi in chosen_abis]
    # A baseline may already be included in the targeted smoke matrix.
    jobs = list(dict.fromkeys(jobs))
    matrix = []
    for core, abi, variant in jobs:
        if core not in by_id or abi not in declared_abis:
            raise ValueError(f"Missing required CI recipe: {core}/{abi}")
        entry = by_id[core]
        if abi not in entry.get("abis", declared_abis):
            continue
        cflags, ldflags = PROFILES[variant]
        recipe = {k: v for k, v in entry.items() if k in MATRIX_RECIPE_FIELDS}
        if entry.get("melonds_engine"):
            engine = entry["melonds_engine"]
            recipe["args"] = " ".join(filter(None, (recipe.get("args", ""),
                "-DMELONDS_REPOSITORY_URL=" + engine["repo"],
                "-DMELONDS_REPOSITORY_TAG=" + engine["commit"])))
        if entry.get("abi_args", {}).get(abi):
            recipe["args"] = " ".join(filter(None, (recipe.get("args", ""), entry["abi_args"][abi])))
        matrix.append({**recipe, "abi": abi, "profile": variant,
                       "cflags": " ".join(cflags), "ldflags": " ".join(ldflags),
                       "makevars": "use_sh2drc=1" if (variant == "picodrive-sh2" or (variant in PUBLIC_EXPERIMENTS | PGO_PROFILES and core == "picodrive" and abi == "arm64-v8a")) else "",
                       "artifact": ("core" if variant == "baseline" else "candidate-" + variant)
                                   + "-" + core + "-" + abi})
    if pr_diagnostics_only:
        if event != "pull_request":
            raise ValueError("Diagnostic-only matrix requires pull_request")
        matrix = [job for job in matrix if job["profile"] not in {"baseline", "optimized", "optimized-a57"}]
    # This is the logical catalog; Actions limits apply only to execution shards.
    if not matrix:
        raise ValueError("Build matrix is empty")
    return {"include": matrix}


# ELF e_machine, ELFCLASS, and little-endian Android ABI contract.
ELF_ABIS = {"arm64-v8a": (183, 2), "armeabi-v7a": (40, 1),
            "x86_64": (62, 2), "x86": (3, 1)}


def verify_elf_abi(binary, abi):
    with binary.open("rb") as stream:
        header = stream.read(64)
    machine, elfclass = ELF_ABIS[abi]
    size = 64 if elfclass == 2 else 52
    if len(header) < size or header[:4] != b"\x7fELF" or header[4:7] != bytes((elfclass, 1, 1)):
        raise ValueError(f"{binary}: invalid ELF class, byte order or identification for {abi}")
    kind, actual, version = struct.unpack_from("<HHI", header, 16)
    if kind != 3 or actual != machine or version != 1:
        raise ValueError(f"{binary}: expected ELF shared object for {abi}; type={kind}, machine={actual}")
    return {"elf_class": elfclass * 32, "elf_machine": actual}


# Public NDK libraries (API <= 29) and the C++ runtime already packaged by
# Ambient TV. A downloaded core is a single ELF, not an arbitrary dependency bundle.
ALLOWED_NEEDED = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libz.so", "libEGL.so", "libGLESv1_CM.so", "libGLESv2.so", "libGLESv3.so",
    "libvulkan.so", "libOpenSLES.so", "libaaudio.so", "libjnigraphics.so",
    "libmediandk.so", "libnativewindow.so", "libsync.so", "libc++_shared.so",
}


# Separately built pinned dependency packages: their ABI and bytes are
# verified, but their compiler flags are not claimed as core flag evidence.
EXTERNAL_ARCHIVES = {
    "cemu": {"boost_container", "boost_context", "boost_nowide", "boost_program_options",
             "crypto", "curl", "fmt", "glm", "glslang", "pugixml", "ssl", "usb-1.0", "z", "zip", "zstd"},
    "armsx2": {"SDL3", "freetype", "jpeg", "lz4", "plutosvg", "plutovg", "png16",
               "shaderc_combined", "sharpyuv", "webp", "zstd"},
}


def external_archive_evidence(root, core, abi, unresolved):
    triplet = {"arm64-v8a": "arm64-android", "x86_64": "x64-android"}.get(abi)
    if core == "cemu" and triplet:
        directory = f"build/vcpkg_installed/{triplet}/lib"
    elif core == "armsx2" and abi == "arm64-v8a":
        directory = "src/.deps/lib"
    else:
        directory = None
    allowed = {f"{directory}/lib{name}.a" for name in EXTERNAL_ARCHIVES.get(core, ())} if directory else set()
    root = Path(root).resolve()
    machine, elfclass = ELF_ABIS[abi]
    evidence = {}
    remaining = []
    for relative in unresolved:
        if relative not in allowed:
            remaining.append(relative)
            continue
        path = root / relative
        if not path.is_file() or path.resolve() != path or not path.is_relative_to(root):
            raise ValueError(f"Invalid external archive path: {relative}")
        members = 0
        with path.open("rb") as stream:
            size = path.stat().st_size
            if stream.read(8) != b"!<arch>\n":
                raise ValueError(f"Invalid external archive: {relative}")
            while stream.tell() < size:
                header = stream.read(60)
                if len(header) != 60 or header[58:] != bytes((96, 10)):
                    raise ValueError(f"Invalid archive header: {relative}")
                name = header[:16].decode("ascii").strip()
                length = int(header[48:58].decode("ascii").strip())
                start = stream.tell()
                end = start + length
                if length < 0 or end + (length & 1) > size:
                    raise ValueError(f"Invalid archive member size: {relative}")
                if name not in {"/", "//", "/SYM64/"}:
                    name_size = int(name[3:]) if name.startswith("#1/") else 0
                    if not 0 <= name_size <= length:
                        raise ValueError(f"Invalid archive member name: {relative}")
                    stream.seek(start + name_size)
                    elf = stream.read(min(64, length - name_size))
                    if (len(elf) < (64 if elfclass == 2 else 52) or
                            elf[:7] != b"\x7fELF" + bytes((elfclass, 1, 1)) or
                            struct.unpack_from("<HHI", elf, 16) != (1, machine, 1)):
                        raise ValueError(f"External archive member is not a native {abi} object: {relative}")
                    members += 1
                stream.seek(end + (length & 1))
        evidence[relative] = {"sha256": file_digest(path), "elf_members": members,
                              "compiler_flags_verified": False}
    return remaining, evidence


def dynamic_dependencies(readelf, binary):
    result = subprocess.check_output([readelf, "--dynamic", str(binary)], text=True)
    needed = re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", result)
    if len(needed) != len(re.findall(r"\(NEEDED\)", result)):
        raise ValueError(f"{binary}: unrecognized dynamic dependency format")
    unknown = set(needed) - ALLOWED_NEEDED
    if unknown:
        raise ValueError(f"{binary}: unbundled or non-NDK shared dependencies: {sorted(unknown)}")
    if re.search(r"\((?:RPATH|RUNPATH|TEXTREL)\)", result):
        raise ValueError(f"{binary}: unexpected runtime search path or text relocation")
    return sorted(set(needed))


def exports(nm, binary):
    lines = subprocess.check_output([nm, "-D", "--defined-only", str(binary)], text=True).splitlines()
    return {line.split()[-1].split("@")[0] for line in lines if line.split()}


def select_library(nm, root, pattern):
    matches = []
    for candidate in sorted({path.resolve() for path in root.rglob(pattern) if path.is_file()}):
        if REQUIRED_EXPORTS <= exports(nm, candidate):
            matches.append(candidate)
    # CMake may leave byte-identical copies in separate output directories.
    unique = {}
    for path in matches:
        unique.setdefault(file_digest(path), path)
    if len(unique) != 1:
        raise ValueError(f"Expected exactly one distinct complete Libretro ELF under {root}; found {matches}")
    return next(iter(unique.values()))


def file_digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


# Dolphin pins zlib-ng ce01b1e41da298334f8214389cc9369540a7560f.
# Its CMakeLists.txt explicitly isolates runtime-dispatched ISA objects with
# NOLTOFLAG. Do not remove that barrier or disable the optimized SIMD paths.
_DOLPHIN_ZLIB_NATIVE_SIMD = {
    "x86_64": {
        "x86/slide_hash_avx2.c": ("-mavx2",),
        "x86/chunkset_avx.c": ("-mavx2",),
        "x86/compare256_avx2.c": ("-mavx2",),
        "x86/adler32_avx2.c": ("-mavx2",),
        "x86/adler32_avx512.c": ("-mavx512f", "-mavx512dq", "-mavx512bw", "-mavx512vl"),
        "x86/adler32_avx512_vnni.c": ("-mavx512f", "-mavx512dq", "-mavx512bw", "-mavx512vl", "-mavx512vnni"),
        "x86/chunkset_sse41.c": ("-msse4.1",),
        "x86/adler32_sse42.c": ("-msse4.2",),
        "x86/insert_string_sse42.c": ("-msse4.2",),
        "x86/adler32_ssse3.c": ("-mssse3",),
        "x86/crc32_fold_pclmulqdq.c": ("-mssse3", "-msse4.2", "-mpclmul"),
        "x86/crc32_fold_vpclmulqdq.c": ("-mvpclmulqdq", "-mavx512f", "-mavx512dq", "-mavx512bw", "-mavx512vl"),
    },
    "arm64-v8a": {
        "arm/crc32_acle.c": ("-march=armv8-a+crc",),
        "arm/insert_string_acle.c": ("-march=armv8-a+crc",),
        "arm/adler32_neon.c": ("-march=armv8-a+simd",),
        "arm/chunkset_neon.c": ("-march=armv8-a+simd",),
        "arm/compare256_neon.c": ("-march=armv8-a+simd",),
        "arm/slide_hash_neon.c": ("-march=armv8-a+simd",),
    },
}


def dolphin_native_simd_source(source, args, lto, core, abi, profile):
    if (core != "dolphin" or "-flto=thin" not in PROFILES[profile][0]
            or not lto or lto[-1] != "-fno-lto" or "-flto=thin" not in lto[:-1]):
        return None
    prefix = "/Externals/zlib-ng/zlib-ng/arch/"
    for name, flags in _DOLPHIN_ZLIB_NATIVE_SIMD.get(abi, {}).items():
        if not ("/" + source).endswith(prefix + name):
            continue
        effective = set(args)
        if "-march=armv8-a+crc+simd" in effective:
            effective.add("-march=armv8-a+crc")
        if set(flags).issubset(effective):
            return name
    return None


def audit_commands(log, profile, cwd=None, root=None, core=None, abi=None, scoped_commands=None):
    """Check actual verbose driver invocations, not only requested CMake/Make settings.

    Assembly and non-compiler commands are deliberately ignored. If response files hide
    candidate flags, fail closed; the corresponding recipe needs explicit support.
    """
    compile_count = 0
    link_count = 0
    opt_levels = {}
    link_levels = {}
    security_o0 = 0
    thin_compiles = 0
    native_offset_helpers = 0
    native_simd_sources = []
    thin_links = 0
    compile_lto_modes = {}
    link_lto_modes = {}
    shared_outputs = []
    commands = (list(compiler_commands(log, cwd, root, strict=profile != "baseline" or core in AUDITED))
                if scoped_commands is None else scoped_commands)
    tuning_count = 0
    pgo_compiles = pgo_links = 0
    codegen_flags = {}
    tracked_flags = {"-funroll-loops", "-fno-unroll-loops", "-ffast-math", "-fno-fast-math", "-fomit-frame-pointer", "-fno-omit-frame-pointer", "-marm", "-mthumb"}
    for args in commands:
        source = compile_source(args)
        if source and re.search(r"\.(?:c|cc|cpp|cxx|C)$", source):
            compile_count += 1
            pgo_compiles += bool(profile == "pgo-generate" and "-fprofile-instr-generate" in args or
                                 profile == "pgo-use" and any(flag.startswith("-fprofile-instr-use=") for flag in args))
            for flag in set(args):
                if flag in tracked_flags or flag.startswith(("-march=", "-mcpu=", "-mtune=", "-mfpu=")):
                    codegen_flags[flag] = codegen_flags.get(flag, 0) + 1
            levels = [token for token in args if re.fullmatch(r"-O(?:[0-3szg]|fast)?", token)]
            level = levels[-1] if levels else "(implicit)"
            # LibreSSL builds explicit_bzero at -O0 on purpose (the zeroing must not be elided).
            if (core == "citra" and level == "-O0"
                    and source.endswith("/externals/libressl/crypto/compat/explicit_bzero.c")):
                security_o0 += 1
            else:
                opt_levels[level] = opt_levels.get(level, 0) + 1
            lto = [token for token in args if token.startswith("-flto") or token == "-fno-lto"]
            # The pinned Mupen64Plus offset generator is read by llvm-strings.
            # LLVM bitcode does not contain its assembled @ASM_DEFINE records.
            offset_helper = (core == "mupen64plus_next_gles3"
                             and source.endswith("/mupen64plus-core/src/asm_defines/asm_defines.c")
                             and "-flto=thin" in PROFILES[profile][0])
            if offset_helper:
                if not lto or lto[-1] != "-fno-lto":
                    raise ValueError("Mupen64Plus offset helper must be compiled as native ELF")
                native_offset_helpers += 1
            native_simd = dolphin_native_simd_source(source, args, lto, core, abi, profile)
            if native_simd is not None:
                native_simd_sources.append(native_simd)
            thin_compiles += bool(lto and lto[-1] == "-flto=thin")
            mode = lto[-1] if lto else "(implicit)"
            compile_lto_modes[mode] = compile_lto_modes.get(mode, 0) + 1
            tune = [token for token in args if token.startswith("-mtune=")]
            tuning_count += bool(tune and tune[-1] == "-mtune=cortex-a57")
        elif "-shared" in args:
            link_count += 1
            link_opt = [token for token in args if re.fullmatch(r"-O(?:[0-3szg]|fast)?", token)]
            link_level = link_opt[-1] if link_opt else "(implicit)"
            link_levels[link_level] = link_levels.get(link_level, 0) + 1
            pgo_links += bool(profile == "pgo-generate" and "-fprofile-instr-generate" in args or
                              profile == "pgo-use" and any(flag.startswith("-fprofile-instr-use=") for flag in args))
            lto = [token for token in args if token.startswith("-flto") or token == "-fno-lto"]
            thin_links += bool(lto and lto[-1] == "-flto=thin")
            mode = lto[-1] if lto else "(implicit)"
            link_lto_modes[mode] = link_lto_modes.get(mode, 0) + 1
            output = args[args.index("-o") + 1] if "-o" in args and args.index("-o") + 1 < len(args) else None
            shared_outputs.append({"output": output, "lto": mode})
    if profile != "baseline" and (not compile_count or not link_count):
        raise ValueError("Candidate lacks auditable C/C++ compile or shared link commands")
    if security_o0 > 1:
        raise ValueError("More than one security -O0 source in linked inputs")
    stability = UPSTREAM_STABILITY_LEVELS.get(core)
    if "-O3" in PROFILES[profile][0] and opt_levels != {stability or "-O3": compile_count - security_o0}:
        raise ValueError(f"Core overrides requested -O3: {opt_levels}")
    if stability and "-flto=thin" in PROFILES[profile][1] and link_levels != {stability: link_count}:
        raise ValueError(f"ThinLTO code generation must keep {stability}: {link_levels}")
    if native_offset_helpers > 1:
        raise ValueError("More than one Mupen64Plus native offset helper in linked inputs")
    if len(native_simd_sources) != len(set(native_simd_sources)):
        raise ValueError("Duplicate Dolphin native SIMD sources in linked inputs")
    required_thin_compiles = compile_count - native_offset_helpers - len(native_simd_sources)
    if "-flto=thin" in PROFILES[profile][0] and (thin_compiles != required_thin_compiles or thin_links != link_count):
        raise ValueError(f"ThinLTO not effective everywhere: compile {thin_compiles}/{required_thin_compiles}, link {thin_links}/{link_count}")
    if profile in {"tune-a57", "optimized-a57"} and tuning_count != compile_count:
        raise ValueError(f"Cortex-A57 tuning not effective: {tuning_count}/{compile_count}")
    if profile in {"pgo-generate", "pgo-use"} and (pgo_compiles != compile_count or pgo_links != link_count):
        raise ValueError("PGO flags missing from linked compile or link commands")
    acceleration = audit_acceleration(commands, core, abi, profile) if core else {}
    return {"compile_commands": compile_count, "shared_link_commands": link_count,
            "optimization_levels": opt_levels, "security_o0_compiles": security_o0,
            "codegen_flag_occurrences": codegen_flags, "thinlto_compiles": thin_compiles,
            "thinlto_links": thin_links, "native_offset_helpers": native_offset_helpers,
            "native_simd_sources": sorted(native_simd_sources), "cortex_a57_compiles": tuning_count,
            "pgo_compiles": pgo_compiles, "pgo_links": pgo_links,
            "compile_lto_modes": compile_lto_modes, "link_lto_modes": link_lto_modes,
            "shared_link_outputs": shared_outputs, "acceleration": acceleration}


def prepare_citra_cmake(root):
    path = root / "src/common/CMakeLists.txt"
    source = path.read_text()
    marker = 'string(REGEX MATCH "citra-emu/citra-?(.*)" OUTVAR ${BUILD_REPOSITORY})'
    if source.count(marker) != 1:
        raise ValueError("Citra CI version template changed")
    path.write_text(source.replace(marker, 'string(REGEX MATCH "citra-emu/citra-?(.*)" OUTVAR "${BUILD_REPOSITORY}")'))

    # Catch2's Android debug writer calls __android_log_write from the
    # test executable, independently of the libretro shared library.
    tests = root / "src/tests/CMakeLists.txt"
    source = tests.read_text()
    marker = "target_link_libraries(tests PRIVATE common core video_core)"
    if source.count(marker) != 1:
        raise ValueError("Citra test linkage template changed")
    tests.write_text(source.replace(marker, marker +
        "\nif(ANDROID)\n    target_link_libraries(tests PRIVATE log)\nendif()"))


def prepare_panda_cmake(root):
    path = root / "CMakeLists.txt"
    source = path.read_text()
    marker = "if(ENABLE_LTO OR ENABLE_USER_BUILD)"
    if source.count(marker) != 1 or source.count("set_target_properties(panda3ds_libretro PROPERTIES INTERPROCEDURAL_OPTIMIZATION TRUE)") != 1:
        raise ValueError("Panda3DS IPO recipe changed; inspect the pinned CMakeLists.txt")
    path.write_text(source.replace(marker, "if(FALSE) # Ambient TV explicit compiler profile"))


def prepare_swan_cmake(root):
    path = root / "CMakeLists.txt"
    source = path.read_text()
    marker = '# Enable LTO/LTCG on Release builds.\nif(CMAKE_BUILD_TYPE MATCHES "Release")'
    if source.count(marker) != 1 or source.count("set(CMAKE_INTERPROCEDURAL_OPTIMIZATION ON)") != 1:
        raise ValueError("SwanStation IPO recipe changed; inspect the pinned CMakeLists.txt")
    source = source.replace(marker, '# Explicit Ambient TV experiment: flags are provided by the build policy.\nif(FALSE)')
    path.write_text(source)


def prepare_ppsspp_direct_vulkan_source(root):
    path = root / "libretro/LibretroVulkanPresentation.cpp"
    source = path.read_text()
    include = '#include "Common/GPU/Vulkan/VulkanContext.h"\n'
    contract = """
// Private Ambient TV v1 frame descriptor. Other libretro frontends simply
// ignore the command; standard set_image remains the only required callback.
namespace Libretro { extern retro_environment_t environ_cb; }
namespace {
struct AmbientVulkanFrameSource {
    uint32_t version, size;
    VkImage image;
    VkImageView view;
    VkFormat backingFormat;
    uint32_t width, height;
    VkImageUsageFlags usage;
    uint32_t mipLevels, arrayLayers;
    VkSampleCountFlagBits samples;
};
}
"""
    anchor = '\\tvulkan_->set_image(vulkan_->handle, &images_[imageIndex].retroImage, 0, nullptr, vulkan_->queue_index);'.replace('\\t', '\t')
    # Only the pinned allocation recipe may attest these properties.
    required = (
        "info.format = format_;",
        "info.extent = { extent_.width, extent_.height, 1 };",
        "info.mipLevels = 1;",
        "info.arrayLayers = 1;",
        "info.samples = VK_SAMPLE_COUNT_1_BIT;",
        "info.tiling = VK_IMAGE_TILING_OPTIMAL;",
        "info.usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;",
        "img.retroImage.create_info.format = format_;",
    )
    lines = [line.strip() for line in source.splitlines()]
    if any(lines.count(marker) != 1 for marker in required):
        raise ValueError("PPSSPP exact Vulkan source allocation contract changed")
    publish = """
    if (Libretro::environ_cb) {
        const auto &image = images_[imageIndex].retroImage;
        AmbientVulkanFrameSource proof {
            1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameSource)),
            image.create_info.image, image.image_view, format_,
            extent_.width, extent_.height,
            VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
            1u, 1u, VK_SAMPLE_COUNT_1_BIT
        };
        (void)Libretro::environ_cb(0x24154u, &proof);
    }"""
    source = replace_once(source, include, include + contract, "PPSSPP Vulkan source declaration")
    source = replace_once(source, anchor, anchor + publish, "PPSSPP per-frame source proof")
    header = root / "libretro/LibretroVulkanPresentation.h"
    h = header.read_text()
    h = replace_once(h, """		retro_vulkan_image retroImage{};
	};""", """		retro_vulkan_image retroImage{};
        VkDevice device = VK_NULL_HANDLE;
        std::atomic<unsigned> refs{1};
        static void Retain(void* token);
        static void Release(void* token);
	};""", "PPSSPP stable presentation ownership")
    h = replace_once(h, "std::vector<Image> images_;", """std::vector<Image*> images_;
    uint32_t baseImageCount_ = 0;
    bool ambientLeaseDisabled_ = false;
    bool ambientLeaseEnabled_ = false;""", "PPSSPP stable image storage")
    h = replace_once(h, "return images_[index].image;", "return images_[index]->image;", "PPSSPP image accessor")
    source = replace_once(source, include, include + "#include <new>\n", "PPSSPP allocation header")
    source = replace_once(source, "namespace {\nstruct AmbientVulkanFrameSource", """namespace {
struct AmbientVulkanFrameLease {
    uint32_t version, size;
    VkImage image;
    VkImageView view;
    void* token;
    void (*retain)(void*);
    void (*release)(void*);
};
struct AmbientVulkanFrameSource""", "PPSSPP lease descriptor")
    source = replace_once(source, "return imageIndex < images_.size() && imageIndex < 32 && (syncIndexMask_ & (1u << imageIndex)) != 0;", """return baseImageCount_ && imageIndex < images_.size() &&
        imageIndex % baseImageCount_ < 32 &&
        (syncIndexMask_ & (1u << (imageIndex % baseImageCount_))) != 0;""", "PPSSPP expanded presentation index")
    source = replace_once(source, """	uint32_t count = ImageCountFromMask(syncIndexMask_);
	auto fail = [this, context]() {
		Destroy(context);
		return false;
	};""", """	baseImageCount_ = ImageCountFromMask(syncIndexMask_);
    const uint64_t budget = 64ull * 1024 * 1024;
    ambientLeaseEnabled_ = !ambientLeaseDisabled_ && Libretro::environ_cb &&
        (syncIndexMask_ == 1u || syncIndexMask_ == 3u) &&
        extent_.width && extent_.height &&
        extent_.width <= 8192u && extent_.height <= 8192u &&
        uint64_t(extent_.width) * extent_.height * 4 * baseImageCount_ <= budget &&
        Libretro::environ_cb(0x24156u, nullptr);
    const uint32_t count = baseImageCount_ * (ambientLeaseEnabled_ ? 2u : 1u);
    uint64_t extraBytes = 0;
	auto fail = [this, context]() {
        const bool retry = ambientLeaseEnabled_;
		Destroy(context);
        if (retry) {
            ambientLeaseDisabled_ = true;
            return Create(context);
        }
		return false;
	};""", "PPSSPP negotiated bounded spare images")
    source = replace_once(source, "Image &img = images_[i];", """images_[i] = new (std::nothrow) Image;
        if (!images_[i]) return fail();
        Image &img = *images_[i];
        img.device = device;""", "PPSSPP stable image allocation")
    source = replace_once(source, "vkGetImageMemoryRequirements(device, img.image, &memreq);", """vkGetImageMemoryRequirements(device, img.image, &memreq);
        if (i >= baseImageCount_) {
            if (memreq.size > budget - extraBytes) return fail();
            extraBytes += memreq.size;
        }""", "PPSSPP actual spare memory budget")
    source = replace_once(source, """void LibretroVulkanPresentation::Destroy(VulkanContext *context) {
	VkDevice device = context->GetDevice();
	for (Image &img : images_) {
		if (img.retroImage.image_view) {
			vkDestroyImageView(device, img.retroImage.image_view, nullptr);
		}
		if (img.image) {
			vkDestroyImage(device, img.image, nullptr);
		}
		if (img.memory) {
			vkFreeMemory(device, img.memory, nullptr);
		}
	}
	images_.clear();""", """void LibretroVulkanPresentation::Image::Retain(void* token) {
    static_cast<Image*>(token)->refs.fetch_add(1, std::memory_order_relaxed);
}

void LibretroVulkanPresentation::Image::Release(void* token) {
    auto* img = static_cast<Image*>(token);
    if (!img || img->refs.fetch_sub(1, std::memory_order_acq_rel) != 1) return;
    if (img->retroImage.image_view) vkDestroyImageView(img->device, img->retroImage.image_view, nullptr);
    if (img->image) vkDestroyImage(img->device, img->image, nullptr);
    if (img->memory) vkFreeMemory(img->device, img->memory, nullptr);
    delete img;
}

void LibretroVulkanPresentation::Destroy(VulkanContext *context) {
    // The engine has retired its dependent framebuffers/views before
    // Recreate. The frontend lease separately protects the exported view,
    // image and memory even after this generation drops its ownership.
    (void)context;
    for (auto* img : images_) Image::Release(img);
    images_.clear();
    baseImageCount_ = 0;
    ambientLeaseEnabled_ = false;""", "PPSSPP retained generation retirement")
    source = replace_once(source, """	*imageIndex = vulkan_->get_sync_index(vulkan_->handle);
	if (!IsValidImageIndex(*imageIndex)) {""", """	*imageIndex = vulkan_->get_sync_index(vulkan_->handle);
    if (ambientLeaseEnabled_ && *imageIndex < baseImageCount_ &&
        images_[*imageIndex]->refs.load(std::memory_order_acquire) > 1) {
        *imageIndex += baseImageCount_;
    }
	if (!IsValidImageIndex(*imageIndex) ||
        images_[*imageIndex]->refs.load(std::memory_order_acquire) != 1) {""", "PPSSPP unpinned backbuffer selection")
    source = replace_once(source, "(void)Libretro::environ_cb(0x24154u, &proof);", """if (Libretro::environ_cb(0x24154u, &proof) && ambientLeaseEnabled_) {
            AmbientVulkanFrameLease lease {
                1u, static_cast<uint32_t>(sizeof(AmbientVulkanFrameLease)),
                proof.image, proof.view, images_[imageIndex],
                &Image::Retain, &Image::Release
            };
            (void)Libretro::environ_cb(0x24155u, &lease);
        }""", "PPSSPP per-frame lifetime proof")
    source = source.replace("images_[imageIndex].retroImage", "images_[imageIndex]->retroImage")
    header.write_text(h)
    path.write_text(source)


def prepare_citra_android(root):
    """Bionic declares the GNU strerror_r (returning char *) from API 23; upstream tests only glibc."""
    path = root / "src/common/error.cpp"
    source = path.read_text()
    marker = "#if defined(__GLIBC__) && (_GNU_SOURCE || (_POSIX_C_SOURCE < 200112L && _XOPEN_SOURCE < 600))\n"
    if source.count(marker) != 1:
        raise ValueError("Citra strerror_r anchor changed")
    path.write_text(source.replace(marker,
        "#if (defined(__GLIBC__) || (defined(__BIONIC__) && defined(__USE_GNU) && __ANDROID_API__ >= 23)) && \\\n"
        "    (_GNU_SOURCE || (_POSIX_C_SOURCE < 200112L && _XOPEN_SOURCE < 600))\n"))


def prepare_tic80_thinlto(root):
    """TIC-80 appends full -flto to its Clang release flags, after (and over) the profile's ThinLTO."""
    path = root / "CMakeLists.txt"
    source = path.read_text()
    markers = ('set(CMAKE_C_FLAGS_RELEASE "-O2 -flto ${CMAKE_C_FLAGS_RELEASE}")',
               'set(CMAKE_CXX_FLAGS_RELEASE "-O2 -flto ${CMAKE_CXX_FLAGS_RELEASE}")')
    if any(source.count(marker) != 1 for marker in markers):
        raise ValueError("TIC-80 Clang LTO anchors changed")
    # The profile's -O3 (CMAKE_*_FLAGS_RELEASE) still follows the upstream -O2.
    for marker in markers:
        source = source.replace(marker, marker.replace('"-O2 -flto ', '"-O2 -flto=thin '))
    path.write_text(source)


def prepare_citra_soundtouch_o3(root):
    """SoundTouch compiles itself with -Ofast; -O3 profiles get the same -O3 -ffast-math pair."""
    path = root / "externals/CMakeLists.txt"
    source = path.read_text()
    marker = "    add_subdirectory(soundtouch EXCLUDE_FROM_ALL)\n"
    if source.count(marker) != 1:
        raise ValueError("Citra SoundTouch anchor changed")
    path.write_text(source.replace(marker, marker +
        "    # Ambient: -Ofast is -O3 -ffast-math; spell it out so the -O3 contract stays auditable.\n"
        "    get_target_property(AMBIENT_SOUNDTOUCH_OPTIONS SoundTouch COMPILE_OPTIONS)\n"
        "    if(NOT \"-Ofast\" IN_LIST AMBIENT_SOUNDTOUCH_OPTIONS)\n"
        "        message(FATAL_ERROR \"SoundTouch no longer requests -Ofast\")\n"
        "    endif()\n"
        "    list(TRANSFORM AMBIENT_SOUNDTOUCH_OPTIONS REPLACE \"^-Ofast$\" \"-O3;-ffast-math\")\n"
        "    set_target_properties(SoundTouch PROPERTIES COMPILE_OPTIONS \"${AMBIENT_SOUNDTOUCH_OPTIONS}\")\n"))


def prepare_cmake(root, core, profile):
    prepare_vulkan_frame_contract(root, core)
    if core == "citra" and "-O3" in PROFILES[profile][0]:
        prepare_citra_soundtouch_o3(root)
    if core == "citra2018":
        prepare_citra_cmake(root)
    if core == "citra":
        prepare_citra_android(root)
    if core == "tic80" and "-flto=thin" in PROFILES[profile][0]:
        prepare_tic80_thinlto(root)
    if core == "ppsspp":
        prepare_ppsspp_direct_vulkan_source(root)
        path = root / "Common/Input/InputState.cpp"
        source = path.read_text()
        marker = "#include <cstdio>\n"
        if source.count(marker) != 1:
            raise ValueError("PPSSPP input include anchor changed")
        path.write_text(source.replace(marker, marker + "#include <cstdlib>\n"))
        # ARMv7 inline assembly may be cloned/inlined by ThinLTO. Use
        # an assembler-local numeric label rather than a fixed symbol.
        path = root / "GPU/Common/TextureDecoder.cpp"
        source = path.read_text()
        label = r'"QuickTexHashNEON_next:\n"'
        branch = r'"blo QuickTexHashNEON_next\n"'
        if source.count(label) != 1 or source.count(branch) != 1 or source.count("QuickTexHashNEON_next") != 2:
            raise ValueError("PPSSPP NEON texture hash label anchors changed")
        path.write_text(source.replace(label, r'"1:\n"').replace(branch, r'"blo 1b\n"'))
    if "-O3" in PROFILES[profile][0]:
        if core == "dolphin":
            path = root / "Externals/mbedtls/CMakeLists.txt"
            source = path.read_text()
            marker = 'set(CMAKE_C_FLAGS_RELEASE     "-O2")'
            if source.count(marker) != 2:
                raise ValueError("Dolphin mbedTLS release flag anchors changed")
            path.write_text(source.replace(marker, 'set(CMAKE_C_FLAGS_RELEASE "-O3 -DNDEBUG")'))
        elif core == "ppsspp":
            path = root / "CMakeLists.txt"
            source = path.read_text()
            for target in ("udis86", "cityhash", "zlib"):
                marker = f'target_compile_options({target} PRIVATE "-O2")'
                if source.count(marker) != 1:
                    raise ValueError(f"PPSSPP optimization anchor changed: {target}")
                source = source.replace(marker, f'target_compile_options({target} PRIVATE "-O3")')
            path.write_text(source)
    if profile not in ({"o3", "thinlto", "o3-thinlto"} | PGO_PROFILES | PUBLIC_EXPERIMENTS):
        return
    if core == "panda3ds":
        prepare_panda_cmake(root)
    elif core == "swanstation":
        prepare_swan_cmake(root)


def prepare_mupen_offsets(root):
    path = root / "jni" / "Android.mk"
    source = path.read_text()
    marker = "ASM_DEFINES_OBJ := $(LOCAL_OBJS_DIR)/$(call get-object-name,$(CORE_DIR)/src/asm_defines/asm_defines.c)"
    generator = "\t\t-f $(CORE_DIR)/tools/gen_asm_defines.awk"
    if source.count(marker) != 1 or source.count(generator) != 1:
        raise ValueError("Mupen64Plus native offset generation recipe changed; inspect pinned source")
    # amd64 libco's file-scope assembly refers to a static C symbol by name.
    # Keep the native context switch, but pass both handles via the ABI;
    # all C and assembly can then retain ThinLTO without symbol-name coupling.
    amd64 = root.parent / "libretro-common/libco/amd64.c"
    coroutine = amd64.read_text()
    replacements = (
        ("__asm__(\n\".intel_syntax noprefix         \\n\"\n\".globl \" ASM_PREFIX \"co_switch              \\n\"\nASM_PREFIX \"co_switch:                     \\n\"\n\"mov rsi, [rip+\" ASM_PREFIX \"co_active_handle]\\n\"", "/* Let the C compiler own the active-context variable (including TLS).\n * The assembly routine only exchanges registers/stacks using the SysV ABI.\n * ThinLTO may internalize or rename static C symbols. */\nextern void ambient_mupen_co_swap(cothread_t, cothread_t)\n    __attribute__((visibility(\"hidden\")));\n\nvoid co_switch(cothread_t handle)\n{\n   cothread_t previous = co_active_handle;\n   co_active_handle = handle;\n   ambient_mupen_co_swap(handle, previous);\n}\n\n__asm__(\n\".intel_syntax noprefix         \\n\"\n\".globl \" ASM_PREFIX \"ambient_mupen_co_swap\\n\"\n\".hidden \" ASM_PREFIX \"ambient_mupen_co_swap\\n\"\n\".type \" ASM_PREFIX \"ambient_mupen_co_swap,@function\\n\"\nASM_PREFIX \"ambient_mupen_co_swap:\\n\""),
        ("\"mov [rip+\" ASM_PREFIX \"co_active_handle], rdi\\n\"\n", ""),
        ("\".att_syntax                    \\n\"", "\".size \" ASM_PREFIX \"ambient_mupen_co_swap, .-\" ASM_PREFIX \"ambient_mupen_co_swap\\n\"\n\".att_syntax                    \\n\""),
    )
    for before, after in replacements:
        if coroutine.count(before) != 1:
            raise ValueError("Mupen64Plus amd64 libco assembly recipe changed; inspect pinned source")
        coroutine = coroutine.replace(before, after)
    amd64.write_text(coroutine)
    # Use the public NDK_CCACHE launcher hook instead of editing the installed
    # NDK make templates or attempting to override delayed target variables.
    # Print the actual executed command so the existing link/flag audit sees
    # the final flags, not the original launcher invocation.
    launcher = path.with_name("ambient-mupen-cc")
    launcher.write_text(r"""#!/usr/bin/env python3
import os
from pathlib import Path
import re
import shlex
import sys

args = sys.argv[1:]
if not args:
    raise SystemExit('Missing NDK compiler command')

def expand(tokens, depth=0):
    if depth > 4:
        raise SystemExit('NDK response nesting exceeds limit')
    result = []
    for token in tokens:
        if token.startswith('@'):
            path = Path(token[1:])
            if path.stat().st_size > 8 * 1024 * 1024:
                raise SystemExit('NDK response file exceeds limit')
            result.extend(expand(shlex.split(path.read_text()), depth + 1))
        else:
            result.append(token)
    return result

driver = Path(args[0]).name
if re.fullmatch(r'(?:[\w.-]+-)?clang(?:\+\+)?(?:-\d+)?', driver):
    expanded = expand(args[1:])
    suffix = '/mupen64plus-core/src/asm_defines/asm_defines.c'
    sources = [arg for arg in expanded if not arg.startswith('-') and str(Path(arg).resolve()).endswith(suffix)]
    if '-c' in expanded and len(sources) == 1:
        args.append('-fno-lto')
cache = os.environ.get('CORE_CCACHE')
command = [cache, *args] if cache else args
print(shlex.join(command), flush=True)
os.execvp(command[0], command)
""")
    launcher.chmod(0o755)
    source = source.replace(generator, generator + "\n"
        "\t@test -s $(ASM_DEFINES_NASM) && test -s $(ASM_DEFINES_GAS) || "
        "{ echo 'Mupen64Plus native offset headers missing' >&2; exit 1; }")
    path.write_text(source)


def prepare_snes_threading(root):
    path = root / "jni" / "Android.mk"
    source = path.read_text()
    marker = "include $(CORE_DIR)/build/Makefile.common"
    flags = re.compile(r"^LOCAL_CFLAGS[ \t]+:=[ \t]+\$\(COREFLAGS\)[ \t]*$", re.MULTILINE)
    common = (root / "build" / "Makefile.common").read_text()
    if (source.count(marker) != 1 or len(flags.findall(source)) != 1
            or "rthreads/retro_eventcount.c" not in common
            or "rthreads/rthreads.c" not in common
            or "ifneq ($(HAVE_THREADS),0)" not in common):
        raise ValueError("Snes9x2010 threading recipe changed; inspect pinned source")
    # The upstream common recipe adds HAVE_THREADS to CFLAGS, but Android.mk
    # assigns COREFLAGS to LOCAL_CFLAGS and never forwards that define.
    # Explicitly build the upstream opt-in renderer; its core option stays off.
    source = source.replace(marker, "HAVE_THREADS := 1\n" + marker)
    source = flags.sub(lambda match: match.group(0).rstrip() + " -DHAVE_THREADS", source)
    path.write_text(source)


def prepare_ndk_optimization(root, core, profile):
    """Upstream Android.mk files that pin their own release level must honor -O3 profiles."""
    if "-O3" not in PROFILES[profile][0]:
        return
    if core == "dosbox_pure":
        path = root / "jni" / "Android.mk"
        source = path.read_text()
        marker = "  CFLAGS   := -DNDEBUG -O2 -fno-ident\n  LDFLAGS  += -O2\n"
        if source.count(marker) != 1:
            raise ValueError("DOSBox Pure release flag anchor changed")
        path.write_text(source.replace(marker, "  CFLAGS   := -DNDEBUG -O3 -fno-ident\n  LDFLAGS  += -O3\n"))


def prepare_bsnes_hd_libco(root):
    """bsnes-hd's ARM32 libco: the same ThinLTO-safe code symbol and switch as for bsnes."""
    path = root.parents[1] / "libco/arm.c"
    source = path.read_text()
    source = replace_once(source, BSNES_ARM_SWAP_OLD, BSNES_ARM_SWAP_NEW, "bsnes-hd ARM libco code symbol")
    source = replace_once(source, BSNES_ARM_INIT_OLD, "", "bsnes-hd ARM libco init")
    source = replace_once(source, BSNES_ARM_CALL_OLD, BSNES_ARM_CALL_NEW, "bsnes-hd ARM libco switch")
    path.write_text(source)


def prepare_np2kai_android(root):
    """Repair NP2kai's Android recipe, which upstream no longer builds (its CMake build does).

    Android.mk lost the '$' of its i386 include list (a literal '(' reaches the shell), and the
    shared sdl/Makefile.common misses the YMZ ADPCM chip that the 86-board code links, while it
    lists generic/hostdrv.c twice (two jobs then write one object; ThinLTO rejects the result).
    """
    path = root / "jni" / "Android.mk"
    source = path.read_text()
    marker = "INCFLAGS += (NP21_INCFLAGS) \\\n"
    include = "include $(CORE_DIR)/sdl/Makefile.common\n"
    if source.count(marker) != 1 or source.count(include) != 1:
        raise ValueError("NP2kai Android recipe anchors changed")
    common = (root / "sdl" / "Makefile.common").read_text()
    if ("$(NP2_PATH)/sound/ymzadpcmc.c" in common or common.count("$(NP2_PATH)/generic/hostdrv.c") != 2
            or not (root / "sound" / "ymzadpcmc.c").is_file() or not (root / "sound" / "ymzadpcmg.c").is_file()):
        raise ValueError("NP2kai Android source list changed")
    source = source.replace(marker, "INCFLAGS += $(NP21_INCFLAGS) \\\n")
    source = source.replace(include, include +
        "# Ambient: the YMZ ADPCM chip is missing here; generic/hostdrv.c is already in SOURCES_C.\n"
        "SOURCES_C += $(NP2_PATH)/sound/ymzadpcmc.c $(NP2_PATH)/sound/ymzadpcmg.c\n"
        "NP21_SOURCES_C := $(filter-out $(NP2_PATH)/generic/hostdrv.c,$(NP21_SOURCES_C))\n")
    path.write_text(source)


def prepare_scummvm_android(root, profile):
    """ThinLTO profiles for ScummVM, within its upstream -O1 and the 128 MiB core limit.

    The link driver passes -O1 on to LTO code generation. Cross-module importing is switched off:
    at -O1 it mainly inlined across engines and grew the library past the core size limit (and
    upstream keeps optimization low on purpose); whole-program internalization and dead-code
    removal remain. Identical code is folded where no address is taken (--icf=safe). The bitcode
    carries no debug info: the core is stripped anyway, and ARM32 ThinLTO rejected engine debug
    info under the NDK's fatal linker warnings.
    """
    path = root / "jni" / "Android.mk"
    source = path.read_text()
    compile_marker = "COREFLAGS := $(DEFINES) -DUSE_CXX11 -O1 -U_FORTIFY_SOURCE"
    link_marker = "LOCAL_LDFLAGS         := -Wl,-version-script=$(ROOT_PATH)/link.T\n"
    if source.count(compile_marker) != 1 or source.count(link_marker) != 1:
        raise ValueError("ScummVM Android optimization anchors changed")
    if UPSTREAM_STABILITY_LEVELS["scummvm"] != "-O1":
        raise ValueError("ScummVM stability level and recipe disagree")
    source = source.replace(compile_marker, compile_marker + " -g0")
    path.write_text(source.replace(link_marker,
        "LOCAL_LDFLAGS         := -Wl,-version-script=$(ROOT_PATH)/link.T -O1 "
        "-Wl,-mllvm,-import-instr-limit=0 -Wl,--icf=safe\n"))


def prepare_openlara_android(root):
    """OpenLara's Application.mk names no C++ runtime, so 32-bit builds link the system libstdc++.

    The core is C++11 without exceptions or RTTI; the NDK's static libc++ keeps it self-contained.
    """
    path = root / "jni" / "Application.mk"
    source = path.read_text()
    if source.split() != ["APP_ABI", ":=", "all", "APP_PLATFORM", ":=", "android-18"]:
        raise ValueError("OpenLara Application.mk changed")
    path.write_text(source.rstrip("\n") + "\nAPP_STL := c++_static\n")


def prepare_ndk(root, core, profile):
    prepare_vulkan_frame_contract(root, core)
    prepare_ndk_optimization(root, core, profile)
    if core == "openlara":
        prepare_openlara_android(root)
    if core == "scummvm" and "-flto=thin" in PROFILES[profile][1]:
        prepare_scummvm_android(root, profile)
    if core == "np2kai":
        prepare_np2kai_android(root)
    if core == "bsnes_hd_beta" and "-flto=thin" in PROFILES[profile][0]:
        prepare_bsnes_hd_libco(root)
    if core == "mupen64plus_next_gles3" and "-flto=thin" in PROFILES[profile][0]:
        prepare_mupen_offsets(root)
        return
    if profile != "snes9x2010-threaded" and not (profile in PUBLIC_EXPERIMENTS | PGO_PROFILES and core == "snes9x2010"):
        return
    if core != "snes9x2010":
        raise ValueError("Threaded renderer recipe requires Snes9x2010")
    prepare_snes_threading(root)


def ndk_flags(path, profile, cppflags, profile_data=None):
    # Keep upstream flags; append rather than replace APP_LDFLAGS from Application.mk.
    cflags, ldflags = PROFILES[profile]
    if profile == "pgo-use":
        if profile_data is None or not profile_data.is_file():
            raise ValueError("PGO use requires verified profile data")
        data = str(profile_data.resolve())
        if not re.fullmatch(r"[a-zA-Z0-9_./-]+", data):
            raise ValueError("Unsafe profile path")
        cflags = tuple(flag.replace("ambient.profdata", data) for flag in cflags)
        ldflags = tuple(flag.replace("ambient.profdata", data) for flag in ldflags)
    with path.open("a", encoding="utf-8") as stream:
        stream.write("\n# Ambient TV reproducible core build\n")
        if cppflags:
            stream.write(f"APP_CPPFLAGS += {cppflags}\n")
        if cflags:
            stream.write(f"APP_CFLAGS += {' '.join(cflags)}\n")
        stream.write(f"APP_LDFLAGS += -Wl,-z,max-page-size=16384 {' '.join(ldflags)}\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    p = sub.add_parser("plan")
    p.add_argument("--catalog", type=Path, required=True)
    p.add_argument("--event", required=True)
    p.add_argument("--ref", required=True)
    p.add_argument("--publish", choices=["true", "false", ""], default="")
    p.add_argument("--cores", default="")
    p.add_argument("--abis", default="")
    p.add_argument("--profile", choices=PROFILES, default="baseline")
    p.add_argument("--comparison", choices=("none", "baseline-thinlto", "o3-o3-thinlto"), default="none")
    p.add_argument("--pr-diagnostics-only", action="store_true")
    p = sub.add_parser("prepare-cmake")
    p.add_argument("--root", type=Path, required=True)
    p.add_argument("--core", required=True)
    p.add_argument("--profile", choices=PROFILES, required=True)
    p = sub.add_parser("prepare-hotpaths")
    p.add_argument("--root", type=Path, required=True)
    p.add_argument("--core", required=True)
    p.add_argument("--profile", choices=PROFILES, default="core-hotpaths")
    p = sub.add_parser("prepare-ndk")
    p.add_argument("--root", type=Path, required=True)
    p.add_argument("--core", required=True)
    p.add_argument("--profile", choices=PROFILES, required=True)
    p = sub.add_parser("ndk-flags")
    p.add_argument("--application", type=Path, required=True)
    p.add_argument("--profile", choices=PROFILES, required=True)
    p.add_argument("--cppflags", default="")
    p.add_argument("--profile-data", type=Path)
    p = sub.add_parser("select")
    p.add_argument("--nm", required=True)
    p.add_argument("--root", type=Path, required=True)
    p.add_argument("--pattern", required=True)
    p = sub.add_parser("report")
    p.add_argument("--nm", required=True)
    p.add_argument("--readelf", required=True)
    p.add_argument("--binary", type=Path, required=True)
    p.add_argument("--linked-library", type=Path, required=True)
    p.add_argument("--log", type=Path, required=True)
    p.add_argument("--profile", choices=PROFILES, required=True)
    p.add_argument("--core", required=True)
    p.add_argument("--abi", required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--ndk", required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--build-cwd", type=Path, default=Path.cwd())
    p.add_argument("--source-recipe", default="")
    args = parser.parse_args()
    if args.action == "plan":
        print(json.dumps(plan(json.loads(args.catalog.read_text(encoding="utf-8"), object_pairs_hook=unique_catalog_object), args.event, args.ref,
                              args.publish == "true", args.cores, args.abis, args.profile, args.comparison, args.pr_diagnostics_only),
                         separators=(",", ":")))
    elif args.action == "prepare-cmake":
        prepare_cmake(args.root, args.core, args.profile)
    elif args.action == "prepare-hotpaths":
        if args.profile in {"core-hotpaths", "citra-arm64-jit", "yabause-arm64-jit", "picodrive-sh2", "snes9x2010-threaded"} or (args.profile in PUBLIC_EXPERIMENTS | {"pgo-generate", "pgo-use"} and args.core in HOTPATH_CORES):
            prepare_hotpaths(args.root, args.core)
        elif args.core in COMPATIBILITY_HOTPATH_CORES:
            # Compatibility fixes are shared by every profile; optimization
            # remains opt-in. The full hotpath recipe already includes these.
            prepare_remaining(args.root, args.core, replace_once, compatibility_only=True)
    elif args.action == "prepare-ndk":
        prepare_ndk(args.root, args.core, args.profile)
    elif args.action == "ndk-flags":
        ndk_flags(args.application, args.profile, args.cppflags, args.profile_data)
    elif args.action == "select":
        print(select_library(args.nm, args.root, args.pattern))
    elif args.action == "report":
        # The app and the release snapshot refuse larger libraries; fail the build, not the download.
        if args.binary.stat().st_size > MAX_CORE_BINARY_BYTES:
            raise ValueError(f"Core binary exceeds {MAX_CORE_BINARY_BYTES} bytes: {args.binary.stat().st_size}")
        symbols = exports(args.nm, args.binary)
        missing = REQUIRED_EXPORTS - symbols
        if missing:
            raise ValueError(f"Missing Libretro exports: {sorted(missing)}")
        identity = verify_elf_abi(args.binary, args.abi)
        dependencies = dynamic_dependencies(args.readelf, args.binary)
        build_log = args.log.read_text(errors="replace")
        scoped, link_evidence = target_commands(
            build_log, args.build_cwd, Path.cwd(), args.linked_library,
            patched_sources(args.core, args.abi, args.profile))
        remaining, external = external_archive_evidence(Path.cwd(), args.core, args.abi, link_evidence["unresolved_local_inputs"])
        link_evidence["unresolved_local_inputs"] = remaining
        link_evidence["external_archive_evidence"] = external
        if link_evidence["unresolved_local_inputs"]:
            raise ValueError(f"Core has unaudited local linker inputs: {link_evidence['unresolved_local_inputs']}")
        report = {**identity, **link_evidence, "needed_libraries": dependencies, "core": args.core, "abi": args.abi, "commit": args.commit,
                  "ndk": args.ndk, "profile": args.profile, "source_recipe": args.source_recipe,
                  "requested_cflags": PROFILES[args.profile][0],
                  "requested_ldflags": PROFILES[args.profile][1],
                  "binary_sha256": file_digest(args.binary),
                  "binary_bytes": args.binary.stat().st_size,
                  "export_count": len(symbols),
                  **audit_commands(build_log, args.profile,
                                   args.build_cwd, Path.cwd(), args.core, args.abi, scoped)}
        args.output.write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Core build policy: {error}")
