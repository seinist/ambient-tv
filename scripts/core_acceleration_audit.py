"""Inspect emitted compiler commands for architecture-specific core acceleration."""
from pathlib import Path
import hashlib
import os
import stat
import posixpath
import re
import shlex

DRIVER = re.compile(r"(?:[\w.-]+-)?clang(?:\+\+)?(?:-\d+)?")
COMPILER_COMMAND = re.compile(r"^\s*(?:\d{4}-\d{2}-\d{2}T[^ ]+Z\s+)?(?:\S*/)?(?:[\w.-]+-)?clang(?:\+\+)?(?:-\d+)?(?:\s|$)")
ASSEMBLER = re.compile(r"(?:yasm|nasm)(?:-\d+)?")
SOURCE = re.compile(r"\.(?:c|cc|cpp|cxx|C|s|S|asm)$")
AUDITED = {"gpsp", "pcsx_rearmed", "mupen64plus_next_gles3", "picodrive", "parallel_n64", "mednafen_psx_hw", "swanstation", "gambatte", "genesis_plus_gx",
           "mednafen_pce_fast", "mednafen_ngp", "mednafen_wswan", "mednafen_supergrafx", "snes9x2010",
           "nestopia", "snes9x", "mgba", "handy", "stella2014", "mednafen_vb",
           "fceumm", "mesen", "bsnes", "sameboy", "race", "mednafen_lynx",
           "melondsds", "noods", "citra2018", "panda3ds", "dolphin", "cemu", "ppsspp",
           "flycast", "mednafen_saturn", "yabause", "yabasanshiro", "ymir", "armsx2",
           "vice_x64sc", "vice_x64", "vice_xscpu64", "vice_x128", "vice_xvic", "vice_xplus4",
           "vice_xpet", "vice_xcbm2", "vice_xcbm5x0", "prosystem", "a5200", "prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv", "virtualjaguar", "opera", "vecx", "o2em", "gearcoleco", "stella", "fbneo", "mame2003_plus", "dosbox_pure", "puae", "fmsx", "fuse", "cap32", "hatari", "atari800", "px68k", "quasi88", "mednafen_pcfx", "np2kai", "citra", "geolith", "neocd", "wasm4", "retro8", "tic80", "ecwolf", "nxengine", "vitaquake2_rogue", "vitaquake2_xatrix", "vitaquake2_zaero", "bsnes_hd_beta", "genesis_plus_gx_wide", "scummvm", "openlara", "boom3", "vitaquake3", "cannonball", "reminiscence", "xrick", "mrboom"}


RESPONSE_FILE_LIMIT = 8 * 1024 * 1024
RESPONSE_TOTAL_LIMIT = 32 * 1024 * 1024
RESPONSE_TOKEN_LIMIT = 1_000_000
RESPONSE_REFERENCE_LIMIT = 4096


def response_identity(attrs):
    return (attrs.st_dev, attrs.st_ino, attrs.st_mode, attrs.st_size,
            attrs.st_mtime_ns, attrs.st_ctime_ns)


def resolve_response(alias, root):
    try:
        path = alias.resolve(strict=True)
        if not path.is_relative_to(root):
            raise ValueError(f"Cannot audit compiler response file: {alias}")
        attrs = path.lstat()
        if not stat.S_ISREG(attrs.st_mode):
            raise ValueError(f"Cannot audit compiler response file: {alias}")
        return path, response_identity(attrs)
    except (OSError, RuntimeError) as error:
        raise ValueError(f"Cannot audit compiler response file: {alias}") from error


def read_response_snapshot(path, identity, limit):
    if identity[3] > limit:
        raise ValueError("Compiler response file exceeds audit byte budget")
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    with os.fdopen(fd, "rb") as stream:
        if response_identity(os.fstat(stream.fileno())) != identity:
            raise ValueError("Compiler response file changed before read")
        data = stream.read(identity[3] + 1)
        if len(data) != identity[3] or response_identity(os.fstat(stream.fileno())) != identity:
            raise ValueError("Compiler response file changed during read")
    if response_identity(path.lstat()) != identity:
        raise ValueError("Compiler response file changed during read")
    return data


def expand_response(tokens, cwd, root, depth=0):
    # Bound cumulative work, not just individual files: repeated references
    # can otherwise amplify a small nested response file exponentially.
    result = []
    active = set()
    observed = {}
    aliases = {}
    remaining_bytes = RESPONSE_TOTAL_LIMIT
    remaining_tokens = RESPONSE_TOKEN_LIMIT
    remaining_references = RESPONSE_REFERENCE_LIMIT
    # Most compiler commands have no response files; keep their fast path
    # free of additional filesystem resolution.
    canonical_root = None

    def expand(items, level):
        nonlocal remaining_bytes, remaining_tokens, remaining_references, canonical_root
        if level > 4:
            raise ValueError("Compiler response-file nesting exceeds limit")
        for token in items:
            remaining_tokens -= 1
            if remaining_tokens < 0:
                raise ValueError("Compiler response argument count exceeds audit limit")
            if not token.startswith("@"):
                result.append(token)
                continue
            remaining_references -= 1
            if remaining_references < 0:
                raise ValueError("Compiler response reference count exceeds audit limit")
            if canonical_root is None:
                canonical_root = root.resolve()
            alias = cwd / token[1:]
            path, identity = resolve_response(alias, canonical_root)
            inode = identity[:2]
            if inode in active:
                raise ValueError("Compiler response-file cycle")
            previous = aliases.get(alias)
            if previous is not None and previous != (path, identity):
                raise ValueError("Compiler response alias changed during expansion")
            aliases[alias] = (path, identity)
            limit = min(RESPONSE_FILE_LIMIT, remaining_bytes)
            data = read_response_snapshot(path, identity, limit)
            if resolve_response(alias, canonical_root) != (path, identity):
                raise ValueError("Compiler response alias changed during read")
            proof = (identity, hashlib.sha256(data).digest())
            if inode in observed and observed[inode] != proof:
                raise ValueError("Compiler response file changed during expansion")
            observed[inode] = proof
            remaining_bytes -= len(data)
            # Preserve the universal-newline behavior of Path.read_text().
            decoded = data.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")
            lexer = shlex.shlex(decoded, posix=True)
            lexer.whitespace_split = True
            lexer.commenters = ""
            active.add(inode)
            try:
                expand(lexer, level + 1)
            finally:
                active.remove(inode)

    expand(tokens, depth)
    for alias, expected in aliases.items():
        if resolve_response(alias, canonical_root) != expected:
            raise ValueError("Compiler response file changed during expansion")
    return result


def build_commands(log, cwd=None, root=None, strict=False, archive_events=False):
    cwd = Path(cwd or Path.cwd()).resolve()
    root = Path(root or Path.cwd()).resolve()
    link_cwd = None
    for line in log.splitlines():
        # Accept only actual command starts or recognized CMake/Ninja wrappers.
        # A diagnostic mentioning clang is not evidence that clang was invoked.
        line = re.sub(r"^\s*\d{4}-\d{2}-\d{2}T[^ ]+Z\s+", "", line).strip()
        line = re.sub(r"^\[\d+/\d+\]\s+", "", line)
        # GNU Make prints the CMake link-script invocation with its working
        # directory, then echoes the child compiler/ar commands on separate
        # lines. --output-sync=target keeps this group contiguous.
        if re.match(r"^(?:g?make)(?:\[\d+\])?: (?:Entering|Leaving) directory", line):
            link_cwd = None
            continue
        if line.startswith("cd "):
            link_cwd = None
        if line.startswith("cd ") and "cmake_link_script" in line:
            context = shlex.split(line)
            if (len(context) >= 7 and context[2] == "&&"
                    and Path(context[3]).name == "cmake"
                    and context[4:6] == ["-E", "cmake_link_script"]):
                link_cwd = (cwd / context[1]).resolve()
                if not link_cwd.is_relative_to(root):
                    raise ValueError("CMake link script directory is outside the build root")
                continue
        wrapped = line.startswith(("cd ", ": && ")) or re.match(r"^(?:\S*/)?ccache\s+", line)
        archive_start = re.match(r"^(?:\S*/)?(?:[\w.-]+-)?llvm-ar(?:-\d+)?(?:\s|$)", line)
        quoted_driver = re.match(r'^"[^"]*/(?:[\w.-]+-)?(?:clang(?:\+\+)?|llvm-ar)(?:-\d+)?"(?:\s|$)', line)
        assembler_start = re.match(r'^(?:"[^"]*/|(?:\S*/)?)' + ASSEMBLER.pattern + r'"?(?:\s|$)', line)
        reset_start = re.match(r"^(?:\S*/)?(?:cmake\s+-E\s+rm|rm)\s+-f\s+", line)
        if not COMPILER_COMMAND.match(line) and not wrapped and not archive_start and not quoted_driver and not assembler_start and not reset_start:
            continue
        try:
            tokens = shlex.split(line)
        except ValueError:
            if strict:
                raise ValueError("Malformed compiler command in build log")
            continue
        command_cwd = link_cwd or cwd
        while tokens[:2] == [":", "&&"]:
            tokens = tokens[2:]
        if len(tokens) >= 3 and tokens[0] == "cd" and tokens[2] == "&&":
            command_cwd = (cwd / tokens[1]).resolve()
            tokens = tokens[3:]
        while tokens[:2] == [":", "&&"]:
            tokens = tokens[2:]
        # CMake/Ninja can remove build outputs in a standalone command or
        # as a prefix to another command. A deleted object, shared library
        # or dependency file is just as stale as a deleted archive.
        if tokens and ((Path(tokens[0]).name == "cmake" and tokens[1:4] == ["-E", "rm", "-f"])
                       or (Path(tokens[0]).name == "rm" and tokens[1:2] == ["-f"])):
            boundary = next((i for i, part in enumerate(tokens)
                             if part in {"&&", ";", "||"}), len(tokens))
            first = 4 if Path(tokens[0]).name == "cmake" else 2
            operands = tokens[first:boundary]
            # The existing explicit rm -f contract is retained. Include
            # literal output paths of any suffix (depfiles need not be .d).
            # '--' permits a literal operand beginning with '-'.
            reset = []
            literal = False
            for part in operands:
                if not literal and part == "--":
                    literal = True
                elif literal or not part.startswith("-"):
                    reset.append(part)
            if archive_events and reset:
                archives = [part for part in reset if Path(part).suffix == ".a"]
                outputs = [part for part in reset if Path(part).suffix != ".a"]
                if archives:
                    yield "archive-reset", archives, command_cwd
                if outputs:
                    yield "output-reset", outputs, command_cwd
            if boundary == len(tokens) or tokens[boundary] != "&&":
                continue
            tokens = tokens[boundary + 1:]
        # Upstream and CMake may both install the same launcher.
        while tokens and Path(tokens[0]).name == "ccache":
            tokens = tokens[1:]
        if not tokens:
            continue
        driver = Path(tokens[0]).name
        if not DRIVER.fullmatch(driver) and not ASSEMBLER.fullmatch(driver) and not re.fullmatch(r"(?:[\w.-]+-)?llvm-ar(?:-\d+)?", driver):
            continue
        end = next((i for i, token in enumerate(tokens) if token in {"&&", ";", "||"}), len(tokens))
        try:
            args = expand_response(tokens[1:end], command_cwd, root)
        except (ValueError, OSError):
            if strict:
                raise
            continue
        yield driver, args, command_cwd



def assembler_source(args):
    # Yasm/Nasm assemble by default, with no clang-style -c. Only accept
    # a single explicit .asm input, ELF output format and .o output.
    if "-o" not in args or "-f" not in args:
        return None
    oi, fi = args.index("-o"), args.index("-f")
    if oi + 1 >= len(args) or fi + 1 >= len(args):
        return None
    if Path(args[oi + 1]).suffix != ".o" or args[fi + 1] not in {"elf", "elf32", "elf64"}:
        return None
    sources = [arg for arg in args if not arg.startswith("-") and arg.endswith(".asm")]
    return sources[0] if len(sources) == 1 else None


def compiler_commands(log, cwd=None, root=None, strict=False):
    for driver, args, _ in build_commands(log, cwd, root, strict):
        if DRIVER.fullmatch(driver):
            yield args
        elif ASSEMBLER.fullmatch(driver) and (source := assembler_source(args)):
            yield ["-c", source, *args]


DRIVER_VALUE_OPTIONS = {"-o", "-x", "-I", "-isystem", "-iquote", "-idirafter",
                        "-include", "-imacros", "-include-pch", "-isysroot",
                        "--sysroot", "-resource-dir", "-MF", "-MT", "-MQ", "-MJ",
                        "-D", "-U", "-Xclang", "-Xassembler", "-Xlinker",
                        "-Xpreprocessor", "-Xanalyzer", "-mllvm", "-arch",
                        "-target", "--target", "-B", "-L", "-l", "-f"}


def compile_source(args):
    # Clang accepts -c before or after the input. Skip operands of options
    # that can themselves name C/C++/assembly files (forced includes,
    # dependency targets, output names, include paths, and driver forwarding).
    # These actions do not emit a compiled object, even alongside -c.
    non_object_actions = {"-E", "-S", "-M", "-MM", "-fsyntax-only", "-###",
                          "--analyze", "-analyze", "-emit-ast", "-rewrite-objc",
                          "-extract-api", "--help", "--version"}
    compile_only = False
    sources = set()
    operands_only = False
    tokens = iter(args)
    for token in tokens:
        if not operands_only:
            if token == "--":
                operands_only = True
                continue
            if token in DRIVER_VALUE_OPTIONS:
                if next(tokens, None) is None:
                    return None
                continue
            if token in non_object_actions:
                return None
            if token == "-c":
                compile_only = True
            if token.startswith("-"):
                continue
        if SOURCE.search(token):
            sources.add(token.replace("\\", "/"))
    # The assembler adapter prepends -c and the already present source.
    # Deduplicate that identical operand, but never credit two distinct inputs.
    return next(iter(sources)) if compile_only and len(sources) == 1 else None


def defines(args):
    """Read direct driver macro flags, not filenames or forwarded operands."""
    result = {}
    tokens = iter(args)
    for token in tokens:
        if token == "--":
            break
        if token in {"-D", "-U"}:
            value = next(tokens, None)
            if value is None:
                break
            token += value
        elif token in DRIVER_VALUE_OPTIONS:
            value = next(tokens, None)
            if value is None:
                break
            # Forwarded macro switches can override direct flags in a
            # driver-dependent order. Do not credit ambiguous evidence.
            if token in {"-Xclang", "-Xpreprocessor"} and value.startswith(("-D", "-U")):
                return {}
            continue
        elif token.startswith("-Wp,") and any(
                value.startswith(("-D", "-U")) for value in token[4:].split(",")):
            return {}
        if token.startswith("-D"):
            key, _, value = token[2:].partition("=")
            result[key] = value if _ else "1"
        elif token.startswith("-U"):
            result.pop(token[2:], None)
    return result


def evidence(commands, source, required=()):
    """Require the source and its effective macros in the SAME invocation."""
    for args in commands:
        path = compile_source(args)
        if path is not None:
            # ndk-build emits absolute paths containing jni/../..; compare
            # normalized source identities rather than raw command spelling.
            path = posixpath.normpath(path)
        if path is None or not (path == source or path.endswith("/" + source)):
            continue
        macros = defines(args)
        if all(macros.get(key) == value for key, value in required):
            return True
    return False


def requirements(core, abi, profile):
    arm = abi in {"arm64-v8a", "armeabi-v7a"}
    arm64 = abi == "arm64-v8a"
    # These are build-path contracts, not claims that a given runtime option
    # is enabled or a particular function has become faster.
    if core in {"vecx", "o2em"}:
        return {"frontend_hotpath": ("libretro.c", ())}
    if core == "fmsx":
        return {"noise_generator": ("EMULib/Sound.c", ()), "stereo_writer": ("libretro.c", ())}
    if core == "fuse":
        return {"spectrum_plot": ("src/compat/display.c", ())}
    if core == "cap32":
        return {"span_render": ("cap32/crtc.c", ())}
    if core == "hatari":
        return {"floppy_mix": ("src/retro/floppy_sound.c", ())}
    if core == "atari800":
        return {"palette_blit": ("libretro/platform.c", ())}
    if core == "px68k":
        return {"output_limiter": ("libretro/dswin.c", ())}
    if core == "quasi88":
        return {"sound_mix": ("src/snddrv/src/sound.c", ())}
    if core == "mednafen_pcfx":
        return {"rainbow_raster": ("mednafen/pcfx/rainbow.cpp", ())}
    if core == "np2kai":
        return {"plane_render": ("vram/sdraw.c", ())}
    if core == "citra":
        return {"audio_sink": ("src/audio_core/libretro_sink.cpp", ())}
    if core == "geolith":
        return {"audio_mixer": ("src/geo_mixer.c", ())}
    if core == "neocd":
        return {"sprite_line": ("src/video.cpp", ())}
    if core == "wasm4":
        return {"composite": ("runtimes/native/src/backend/main_libretro.c", ())}
    if core == "retro8":
        return {"screen_draw": ("src/libretro/libretro.cpp", ())}
    if core == "tic80":
        return {"screen_blit": ("src/core/core.c", ())}
    if core == "ecwolf":
        return {"mixer_upscale": ("src/libretro/id_sd.cpp", ())}
    if core == "nxengine":
        return {"colour_key_blit": ("nxengine/sdl/video/SDL_blit_N.c", ())}
    if core == "scummvm":
        return {"surface_blit": ("backends/platform/libretro/src/libretro-graphics-surface.cpp", ()),
                "gles_renderer": ("backends/platform/libretro/src/libretro-core.cpp", (("HAVE_OPENGLES2", "1"),))}
    if core == "openlara":
        # sound.h is compiled through the libretro frontend translation unit.
        return {"reverb_delay": ("src/platform/libretro/main.cpp", ())}
    if core == "vitaquake3":
        return {"paint_runs": ("code/client/snd_mix.c", ())}
    if core == "cannonball":
        return {"palette_resolve": ("src/main/video.c", ())}
    if core == "reminiscence":
        return {"mixer_channels": ("src/mixer.cpp", ())}
    if core == "xrick":
        return {"dirty_rects": ("src/sysvid.c", ())}
    if core == "mrboom":
        return {"vga_expand": ("libretro/retro.cpp", ())}
    if core == "puae":
        return {"driveclick_mix": ("sources/src/driveclick.c", ())}
    if core == "dosbox_pure":
        return {"mixer_drain": ("src/hardware/mixer.cpp", ())}
    if core == "mame2003_plus":
        return {"frame_convert": ("src/mame2003/video.c", ())}
    if core == "boom3":
        # The Android adapter uses the GLES2 renderer, static game module and
        # exact target pointer width. Do not advertise desktop GL or Vulkan.
        return {"engine_frontend_hotpath": ("neo/sys/libretro/libretro.cpp",
                    (("HAVE_OPENGLES", "1"), ("HAVE_OPENGLES2", "1"),
                     ("D3_SIZEOFPTR", "8" if abi in {"arm64-v8a", "x86_64"} else "4"))),
                "gles2_renderer": ("neo/renderer/draw_gles2.cpp", (("HAVE_OPENGLES2", "1"),)),
                "audio_mix": ("neo/sound/snd_system.cpp", (("HAVE_THREADS", "1"),))}
    if core == "fbneo":
        return {"palette_transfer": ("src/burn/tiles_generic.cpp", ()),
                "dc_filter": ("src/burn/burn_sound.cpp", ())}
    if core == "stella":
        return {"tia_render": ("src/emucore/TIASurface.cxx", ()),
                "audio_dequeue": ("src/os/libretro/StellaLIBRETRO.cxx", ())}
    if core == "gearcoleco":
        return {"tms9918a_palette": ("src/TMS9918A.cpp", ()),
                "f18a_palette": ("src/F18A.cpp", ())}
    if core == "virtualjaguar":
        return {"input_hotpath": ("libretro.c", ())}
    if core == "opera":
        return {"input_hotpath": ("lr_input.c", ()),
                "vdlp_scanline": ("libopera/opera_vdlp.c", ())}
    # The Quake II mission packs build the vitaQuake II frontend with another game library.
    if core in {"prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv", "vitaquake2_rogue", "vitaquake2_xatrix", "vitaquake2_zaero"}:
        source = {"tyrquake": "common/libretro.c", "freeintv": "src/libretro.c"}.get(core, "libretro/libretro.c")
        if core.startswith("vitaquake2"):
            # Both renderers are linked; the hardware one is OpenGL ES, never desktop OpenGL.
            return {"engine_frontend_hotpath": (source, (("HAVE_OPENGL", "1"),)),
                    "gles_renderer": ("ref_gl/ambient_gles.c", (("HAVE_OPENGL", "1"),))}
        if core == "tyrquake":
            return {"engine_frontend_hotpath": (source, (("RHI_HAVE_VULKAN", "1"),)),
                    "vulkan_renderer": ("common/backend_vulkan.c", (("RHI_HAVE_VULKAN", "1"),))}
        return {"engine_frontend_hotpath": (source, ())}
    if core == "melondsds":
        gles = (("AMBIENT_GLES_RASTER_ONLY", "1"), ("HAVE_OPENGLES32", "1"))
        result = {"software_compositor": ("src/libretro/render/software.cpp", ()),
                  "gles_renderer": ("src/libretro/render/opengl.cpp", gles),
                  "gles_3d_engine": ("src/GPU3D_OpenGL.cpp", gles),
                  "input": ("src/libretro/input/joypad.cpp", ()),
                  "core": ("src/libretro/core/core.cpp", ())}
        if abi in {"arm64-v8a", "x86_64"}:
            result["jit_fastmem_build"] = ("src/libretro/core/core.cpp", (("HAVE_JIT", "1"), ("HAVE_JIT_FASTMEM", "1")))
        return result
    if core == "noods":
        return {"interpreter": ("src/interpreter.cpp", ()),
                "software_2d": ("src/gpu_2d.cpp", ()),
                "software_3d": ("src/gpu_3d_renderer.cpp", ()),
                "frontend": ("src/libretro/libretro.cpp", ())}
    if core == "citra2018":
        result = {"cpu_interpreter": ("src/core/arm/dyncom/arm_dyncom_interpreter.cpp", ()),
                  "audio": ("src/audio_core/libretro_sink.cpp", ()),
                  "frontend": ("src/citra_libretro/citra_libretro.cpp", ())}
        if abi == "x86_64":
            result["dynarmic"] = ("src/core/arm/dynarmic/arm_dynarmic.cpp", ())
        if abi == "arm64-v8a" and profile == "citra-arm64-jit":
            result["dynarmic"] = ("src/core/arm/dynarmic/arm_dynarmic.cpp", (("AMBIENT_CITRA_ARM64_JIT", "1"),))
            result["dynarmic_arm64_emitter"] = ("backend/arm64/emit_arm64_a32.cpp", ())
            result["dynarmic_arm64_interface"] = ("backend/arm64/a32_interface.cpp", ())
        return result
    if core == "panda3ds":
        return {"dynarmic": ("src/core/CPU/cpu_dynarmic.cpp", (("CPU_DYNARMIC", "1"),)),
                "arm64_shader_jit": ("src/core/PICA/dynapica/shader_rec_emitter_arm64.cpp", (("PANDA3DS_ARM64_HOST", "1"),)),
                "frontend": ("src/libretro_core.cpp", ())}
    if core == "dolphin":
        jit = "JitArm64" if arm64 else "Jit64"
        return {"powerpc_jit": ("Source/Core/Core/PowerPC/" + jit + "/Jit.cpp", ()),
                "input": ("Source/Core/DolphinLibretro/Input.cpp", ()),
                "audio": ("Source/Core/DolphinLibretro/Audio.cpp", ()),
                "vulkan": ("Source/Core/DolphinLibretro/Vulkan.cpp", ())}
    if core == "cemu":
        backend = "BackendAArch64" if arm64 else "BackendX64"
        return {"powerpc_recompiler": ("src/Cafe/HW/Espresso/Recompiler/" + backend + "/" + backend + ".cpp", ()),
                "vulkan": ("src/Cafe/HW/Latte/Renderer/Vulkan/VulkanRenderer.cpp", ()),
                "frontend": ("src/libretro/CemuLibretro.cpp", ())}
    if core == "ppsspp":
        result = {"ir_jit": ("Core/MIPS/IR/IRJit.cpp", ()),
                  "frontend": ("libretro/libretro.cpp", ())}
        native = {"arm64-v8a": "ARM64/Arm64IRJit.cpp", "armeabi-v7a": "ARM/ArmIRJit.cpp",
                  "x86_64": "x86/X64IRJit.cpp"}.get(abi)
        if native:
            result["native_jit"] = ("Core/MIPS/" + native, ())
        return result
    if core == "flycast":
        backend = {"arm64-v8a": "rec-ARM64/rec_arm64.cpp", "armeabi-v7a": "rec-ARM/rec_arm.cpp",
                   "x86_64": "rec-x64/rec_x64.cpp", "x86": "rec-x86/rec_x86.cpp"}[abi]
        return {"dynarec": ("core/" + backend, ()),
                "audio": ("shell/libretro/audiostream.cpp", ()),
                "frontend": ("shell/libretro/libretro.cpp", ())}
    if core == "mednafen_saturn":
        result = {"vdp1": ("mednafen/ss/vdp1.c", ()),
                  "vdp2": ("mednafen/ss/vdp2_render.c", ()),
                  "scsp_dsp_jit": ("mednafen/ss/scsp_dsp_jit.c", ()),
                  "scu_dsp_jit": ("mednafen/ss/scu_dsp_jit.c", ()),
                  "frontend": ("libretro.c", ())}
        if arm64:
            result["arm64_emitter"] = ("mednafen/ss/a64emit.c", ())
            if profile in {"core-hotpaths", "optimized", "optimized-a57", "pgo-generate", "pgo-use"}:
                for name in ("scsp_dsp_jit", "scu_dsp_jit"):
                    result[name] = (result[name][0], (("WANT_JIT", "1"),))
        return result
    if core in {"yabause", "yabasanshiro"}:
        result = {"frontend": ("yabause/src/libretro/libretro.c", ()),
                  "disc_io": ("yabause/src/cd-libretro.c", ())}
        if core == "yabasanshiro" and arm:
            result["sh2_dynarec"] = ("yabause/src/sh2_dynarec_devmiyax/DynarecSh2.cpp", (("DYNAREC_DEVMIYAX", "1"),))
        if core == "yabause" and profile == "yabause-arm64-jit" and arm64:
            result["sh2_arm64_blocks"] = ("yabause/src/sh2int.c", (("AMBIENT_SH2_ARM64_JIT", "1"),))
        return result
    if core == "ymir":
        return {"sh2": ("libs/ymir-core/src/ymir/hw/sh2/sh2.cpp", ()),
                "scsp": ("libs/ymir-core/src/ymir/hw/scsp/scsp.cpp", ()),
                "software_vdp": ("libs/ymir-core/src/ymir/hw/vdp/renderer/vdp_renderer_sw.cpp", ()),
                "frontend": ("apps/ymir-libretro/src/libretro.cpp", ())}
    if core == "armsx2":
        return {"ee_dynarec": ("pcsx2/arm64/iR5900-arm64.cpp", ()),
                "vif_dynarec": ("pcsx2/arm64/Vif_Dynarec.cpp", ()),
                "vif_neon": ("pcsx2/arm64/Vif_UnpackNEON.cpp", ()),
                "spu2_neon": ("pcsx2/SPU2/spu2_neon.cpp", ()),
                "frontend": ("pcsx2-libretro/Main.cpp", ())}
    if core.startswith("vice_") and core in AUDITED:
        # The NDK recipe injects CORE_NAME for each machine, so the common
        # source being linked alone is insufficient to identify the variant.
        return {"machine": ("libretro/libretro-core.c", (("CORE_NAME", '"' + core[5:] + '"'),)),
                "input": ("libretro/libretro-mapper.c", ()),
                "video": ("libretro/libretro-graph.c", ())}
    if core == "prosystem":
        return {"maria_video": ("core/Maria.c", ()),
                "tia_audio": ("core/Tia.c", ()),
                "pokey_audio": ("core/Pokey.c", ()),
                "frontend": ("core/libretro.c", ())}
    if core == "a5200":
        return {"antic_video": ("emu/antic.c", ()),
                "gtia_video": ("emu/gtia.c", ()),
                "pokey_audio": ("emu/pokey.c", ()),
                "frontend": ("libretro/libretro.c", ())}
    if core == "nestopia":
        return {"cpu": ("source/core/NstCpu.cpp", (("__LIBRETRO__", "1"),)),
                "ppu": ("source/core/NstPpu.cpp", ()),
                "audio": ("source/core/NstApu.cpp", ()),
                "video_renderer": ("source/core/NstVideoRenderer.cpp", ())}
    if core == "snes9x":
        return {"cpu_dispatch": ("cpuops.cpp", (("__LIBRETRO__", "1"),)),
                "cpu_execution": ("cpuexec.cpp", ()),
                "audio_dsp": ("apu/bapu/dsp/sdsp.cpp", ())}
    if core == "mgba":
        return {"arm_cpu": ("src/arm/arm.c", (("__LIBRETRO__", "1"),)),
                "gba_software_renderer": ("src/gba/renderers/video-software.c", ()),
                "gb_software_renderer": ("src/gb/renderers/software.c", ()),
                "libretro_audio_converter": ("src/platform/libretro/libretro-audio.c", ()),
                "libretro_vfs": ("src/platform/libretro/libretro.c", (("ENABLE_VFS", "1"),))}
    if core == "handy":
        return {"blip_audio": ("blip/Blip_Buffer.cpp", ()),
                "stereo_audio": ("blip/Stereo_Buffer.cpp", ()),
                "crc_rom_loader": ("libretro/libretro.cpp", (("WANT_CRC32", "1"),))}
    if core == "stella2014":
        return {"cpu": ("emucore/M6502.cxx", (("__LIBRETRO__", "1"),)),
                "tia": ("emucore/TIA.cxx", ()),
                "tia_audio": ("emucore/TIASnd.cxx", ())}
    if core == "mednafen_vb":
        return {"v810_cpu": ("hw_cpu/v810/v810_cpu.cpp", (("WANT_VB_EMU", "1"),)),
                "gles2_renderer_option": ("libretro.cpp", (("HAVE_OPENGLES2", "1"), ("HAVE_VR", "1"))),
                "blip_audio": ("sound/Blip_Buffer.c", ())}
    if core == "fceumm":
        return {"cpu": ("x6502.c", ()),
                "ntsc_filter": ("ntsc/nes_ntsc.c", (("HAVE_NTSC_FILTER", "1"),)),
                "audio": ("sound.c", (("PSS_STYLE", "1"),))}
    if core == "mesen":
        return {"cpu": ("Core/CPU.cpp", (("LIBRETRO", "1"),)),
                "ppu": ("Core/PPU.cpp", ()),
                "video_renderer": ("Core/VideoRenderer.cpp", ()),
                "blip_audio": ("Utilities/blip_buf.cpp", ())}
    # bsnes-hd is bsnes with widescreen/HD Mode 7 extensions: the same accelerated paths.
    if core in {"bsnes", "bsnes_hd_beta"}:
        return {"cpu": ("sfc/cpu/cpu.cpp", (("DISABLE_DEBUGGER", "1"),)),
                "fast_ppu": ("sfc/ppu-fast/ppu.cpp", ()),
                "audio_dsp": ("sfc/dsp/dsp.cpp", ()),
                "integrated_gb": ("gb/Core/sm83_cpu.c", (("GB_INTERNAL", "1"),))}
    if core == "sameboy":
        return {"sm83_cpu": ("Core/sm83_cpu.c", (("GB_INTERNAL", "1"),)),
                "libretro": ("libretro/libretro.c", (("GB_INTERNAL", "1"),))}
    if core == "race":
        return {"portable_z80": ("libretro/libretro.c", (("CZ80", "1"),)),
                "blip_audio": ("deps/blip/Blip_Buffer.c", ()),
                "audio": ("neopop_blip.c", ())}
    if core == "mednafen_lynx":
        return {"rgb565_option": ("libretro.cpp", (("FRONTEND_SUPPORTS_RGB565", "1"),)),
                "crc_loader": ("scrc32.c", (("WANT_CRC32", "1"),)),
                "blip_audio": ("sound/Blip_Buffer.cpp", ()),
                "stereo_audio": ("sound/Stereo_Buffer.cpp", ())}
    if core == "snes9x2010":
        result = {"rgb565_renderer": ("libretro/libretro.c", (("FRONTEND_SUPPORTS_RGB565", "1"),))}
        if profile in {"snes9x2010-threaded", "optimized", "optimized-a57", "pgo-generate", "pgo-use"}:
            result["threaded_ppu"] = ("src/ppu.c", (("HAVE_THREADS", "1"),))
            result["threaded_frontend"] = ("libretro/libretro.c", (("HAVE_THREADS", "1"),))
            result["eventcount"] = ("rthreads/retro_eventcount.c", ())
            result["rthreads"] = ("rthreads/rthreads.c", ())
        return result
    if core == "gambatte":
        return {"rgb565_renderer": ("video_libretro.cpp", (("VIDEO_RGB565", "1"),)),
                "resampler_config": ("libretro/libretro.cpp", (("CC_RESAMPLER_NO_HIGHPASS", "1"),))}
    # Genesis Plus GX Wide keeps the upstream renderer and frontend flags.
    if core in {"genesis_plus_gx", "genesis_plus_gx_wide"}:
        flags = (("USE_16BPP_RENDERING", "1"), ("FRONTEND_SUPPORTS_RGB565", "1"))
        if abi == "armeabi-v7a":
            flags += (("_ARM_ASSEM_", "1"),)
        return {"native_pixel_path": ("libretro/libretro.c", flags)}
    if core in {"mednafen_pce_fast", "mednafen_supergrafx"}:
        source = "libretro.cpp" if core == "mednafen_supergrafx" else "libretro.c"
        return {"pce_fast_renderer": (source, (("WANT_PCE_FAST_EMU", "1"), ("FRONTEND_SUPPORTS_RGB565", "1")))}
    if core == "mednafen_ngp":
        return {"memory_loader_and_rgb565": ("libretro.c", (("LOAD_FROM_MEMORY", "1"), ("FRONTEND_SUPPORTS_RGB565", "1")))}
    if core == "mednafen_wswan":
        return {"fixed_point_rgb565": ("libretro.c", (("MPC_FIXED_POINT", "1"), ("FRONTEND_SUPPORTS_RGB565", "1")))}
    if core == "gpsp":
        stub = "arm/arm64_stub.S" if arm64 else "arm/arm_stub.S" if arm else "x86/x86_stub.S"
        return {"dynarec": ("cpu_threaded.c", (("HAVE_DYNAREC", "1"), ("MMAP_JIT_CACHE", "1"))),
                "native_stub": (stub, ())}
    if core == "pcsx_rearmed":
        gpu = {
            "arm64-v8a": "psx_gpu_arm64_neon.S",
            "armeabi-v7a": "psx_gpu_arm_neon.S",
            "x86": "psx_gpu_simd.c",
            "x86_64": "psx_gpu_simd.c",
        }[abi]
        result = {"gpu_acceleration": (f"plugins/gpu_neon/psx_gpu/{gpu}", ()),
                  "async_gpu": ("plugins/gpulib/gpu_async.c", (("USE_ASYNC_GPU", "1"),)),
                  "async_cd": ("libpcsxcore/cdrom-async.c", (("USE_ASYNC_CDROM", "1"),))}
        if arm:
            result["dynarec"] = ("new_dynarec/new_dynarec.c", (("NDRC_THREAD", "1"),))
            result["native_stub"] = ("new_dynarec/linkage_arm64.S" if arm64 else "new_dynarec/linkage_arm.S", ())
        else:
            result["dynarec"] = ("lightrec/recompiler.c", (("LIGHTREC", "1"),))
        return result
    if core == "mupen64plus_next_gles3":
        variant = {"x86": "1", "x86_64": "2", "armeabi-v7a": "3", "arm64-v8a": "4"}[abi]
        result = {"dynarec": ("new_dynarec/new_dynarec.c", (("NEW_DYNAREC", variant), ("DYNAREC", "1")))}
        if arm:
            result["parallel_rsp"] = ("parallel.cpp", (("HAVE_PARALLEL_RSP", "1"),))
            result["parallel_rdp"] = ("new_dynarec/new_dynarec.c", (("HAVE_PARALLEL_RDP", "1"),))
        else:
            stub = "x86/linkage_x86.asm" if abi == "x86" else "x64/linkage_x64.asm"
            result["native_stub"] = ("new_dynarec/" + stub, ())
        return result
    if core == "parallel_n64":
        result = {"parallel_rsp": ("mupen64plus-rsp-paraLLEl/parallel.cpp", (("HAVE_PARALLEL_RSP", "1"),)),
                  "parallel_rdp": ("mupen64plus-video-paraLLEl/parallel.c", (("HAVE_PARALLEL", "1"),))}
        if arm:
            result["dynarec"] = ("new_dynarec/new_dynarec.c", (("DYNAREC", "1"), ("NEW_DYNAREC", "4" if arm64 else "3")))
        return result
    if core == "mednafen_psx_hw":
        return {"lightrec": ("lightrec/lightrec.c", (("HAVE_LIGHTREC", "1"),)),
                "threaded_recompiler": ("lightrec/recompiler.c", (("ENABLE_THREADED_COMPILER", "1"), ("HAVE_VULKAN", "1")))}
    if core == "swanstation":
        result = {"cpu_core": ("src/core/cpu_core.cpp", ())}
        if abi != "x86":
            arch = {"arm64-v8a": "aarch64", "armeabi-v7a": "aarch32", "x86_64": "x64"}[abi]
            macros = (("WITH_RECOMPILER", "1"),)
            if abi in {"arm64-v8a", "x86_64"}:
                macros += (("WITH_MMAP_FASTMEM", "1"),)
            result["dynarec"] = ("cpu_recompiler_code_generator_" + arch + ".cpp", macros)
        return result
    if core == "picodrive":
        result = {"frontend": ("platform/libretro/libretro.c", ()),
                  "frame_loop": ("pico/pico.c", ()),
                  "renderer": ("pico/draw.c", ())}
        if abi == "armeabi-v7a" or profile == "picodrive-sh2" or (abi == "arm64-v8a" and profile in {"optimized", "optimized-a57", "pgo-generate", "pgo-use"}):
            result["sh2_dynarec"] = ("cpu/sh2/compiler.c", (("DRC_SH2", "1"),))
        return result
    return {}


def audit_acceleration(commands, core, abi, profile):
    rules = requirements(core, abi, profile)
    checks = {key: evidence(commands, source, macros) for key, (source, macros) in rules.items()}
    if any(not value for value in checks.values()):
        missing = [key for key, value in checks.items() if not value]
        raise ValueError(f"{core}/{abi}: missing compiled acceleration evidence: {missing}")
    if core == "picodrive" and abi == "arm64-v8a" and profile == "baseline":
        # Record the exact baseline/candidate difference without assuming that the
        # presence of an upstream source file means it was actually compiled.
        checks["sh2_dynarec"] = evidence(commands, "cpu/sh2/compiler.c", (("DRC_SH2", "1"),))
    return checks
