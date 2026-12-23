package com.ambient.tv.games

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * A libretro core as published by the libretro buildbot (`<id>_libretro_android.so`).
 * [freeLicense]: GPL-compatible; false = non-commercial use only. Ambient TV never bundles a core:
 * the user loads it on first use (see GameCoreManager).
 */
data class GameCore(
    val id: String,
    val name: String,
    val license: String,
    val freeLicense: Boolean = true,
    /** Renders through the GPU itself (OpenGL ES or Vulkan) instead of handing over finished frames. */
    val hardware: Boolean = false,
    /** Hardware rendering does not imply that the libretro core implements a Vulkan context. */
    val supportsVulkan: Boolean = hardware,
    /** Android has no usable OpenGL fallback for this core. */
    val requiresVulkan: Boolean = false,
    /** Its GPU renderer exists for Vulkan only: used by default, the core draws in software without it. */
    val vulkanOrSoftware: Boolean = false,
    /** Some emulators (notably Cemu) do not serialize their entire machine state. */
    val saveStates: Boolean = true,
    val rewind: Boolean = true,
    val netplay: Boolean = true,
    val cheats: Boolean = true,
    val achievements: Boolean = true,
    /** Empty means all Android ABIs are candidates; other values restrict downloads. */
    val supportedAbis: Set<String> = emptySet(),
    /** Verified libretro core-info need_fullpath; candidate for seekable VFS ROM loading. */
    val directFile: Boolean = false,
    /** Backend compatibility options applied after saved user options, including software-only cores. */
    val vulkanOptions: Map<String, String> = emptyMap(),
    val glOptions: Map<String, String> = emptyMap(),
    /** Runs only with one of its system's firmware files (no built-in replacement). */
    val needsBios: Boolean = false,
    /** Core-specific starting options, overridden by explicit user/game settings. */
    val defaultOptions: Map<String, String> = emptyMap(),
    /** File formats this core opens; null = every format of its system. */
    val extensions: Set<String>? = null,
    /**
     * Engine game directories this core plays (vitaQuake II builds one core per mission pack);
     * null = any. Checked only where the prepared content's directory is known.
     */
    val contentRoots: Set<String>? = null,
    /** The libretro buildbot's file name stem, where it differs from [id] (hyphenated mission packs). */
    val buildbotId: String = id,
) {
    fun opens(extension: String, contentRoot: String? = null): Boolean =
        (extensions == null || extension in extensions) &&
            (contentRoots == null || contentRoot == null || contentRoot in contentRoots)
}

/**
 * A firmware file a core reads from the system directory. [requiredFor]: null = optional (the core
 * has a replacement or runs without), empty = always required, else required for these extensions.
 */
data class GameBios(val file: String, val md5: String, val description: String, val requiredFor: Set<String>? = null) {
    init {
        // At most one subfolder of the system directory, as cores name it ("np2kai/bios.rom").
        require(file.isNotBlank() && !file.startsWith('/') && file.count { it == '/' } <= 1 &&
            file.split('/').none { it.isBlank() || it == "." || it == ".." } && '\\' !in file) { "Invalid firmware path: $file" }
    }

    /** The file name without the core's subfolder. */
    val name: String get() = file.substringAfterLast('/')

    fun requiredFor(extension: String): Boolean = requiredFor != null && (requiredFor.isEmpty() || extension in requiredFor)
}

/**
 * A console or handheld: its file extensions, the core that plays it by default, further cores
 * that can ([alternatives], chosen per system or per game) and the firmware it may use.
 */
data class GameSystem(
    val id: String,
    val name: String,
    val extensions: Set<String>,
    val core: GameCore,
    val bios: List<GameBios> = emptyList(),
    val alternatives: List<GameCore> = emptyList(),
    /** Short name for lists (file browser). */
    val shortName: String = name,
    /** Touchscreen gesture reaches the core as a Libretro pointer, not a menu tap. */
    val pointerInput: Boolean = false,
    /** Engine content needs its directory layout and companion files, not a single ROM buffer. */
    val directoryContent: Boolean = false,
    /**
     * Archive formats the core opens itself (arcade ROM sets, DOSBox ZIP installations). Such an
     * archive is the game: it is never unpacked, and only an assignment or a folder named after
     * the system claims it, since a ZIP elsewhere holds an ordinary ROM.
     */
    val archiveContent: Set<String> = emptySet(),
) {
    /** Every core for this system, the default first. */
    val cores: List<GameCore> get() = listOf(core) + alternatives

    fun core(id: String?): GameCore? = cores.firstOrNull { it.id == id }
}

private val MGBA = GameCore("mgba", "mGBA", "MPL-2.0")

/**
 * vitaQuake II builds one core per game directory: the base game and each mission pack.
 * Ambient's build draws with OpenGL ES; the renderer stays a core option, so the software renderer
 * can still be chosen. A build without the hardware renderer simply keeps drawing in software.
 */
private fun vitaQuake2(id: String, name: String, contentRoot: String, buildbotId: String = id) =
    GameCore(id, name, "GPL-2.0", hardware = true, supportsVulkan = false, saveStates = false, rewind = false,
        netplay = false, cheats = false, achievements = false, contentRoots = setOf(contentRoot), buildbotId = buildbotId,
        // The core starts at 960x544, which suits a handheld and not a television.
        defaultOptions = mapOf("vitaquakeii_resolution" to "1280x720"))

// Geolith plays converted .neo cartridges and Neo Geo CD discs; it has no replacement BIOS.
private val GEOLITH = GameCore("geolith", "Geolith", "BSD-3-Clause", needsBios = true, netplay = false,
    achievements = false)

// Atari800 plays the 8-bit computers and the 5200; its built-in Altirra OS replaces missing ROMs.
private val ATARI800 = GameCore("atari800", "Atari800", "GPL-2.0-or-later", netplay = false, achievements = false)

// FinalBurn Neo looks for BIOS sets in the system folder itself (also in its fbneo subfolder).
// The checksums are the FBNeo sets libretro-database lists in System.dat.
private val FBNEO_BIOS = listOf(
    GameBios("neogeo.zip", "00dad01abdbf8ea9e79ad2fe11bdb182", "Neo Geo MVS/AES BIOS"),
    GameBios("pgm.zip", "87cc944eef4c671aa2629a8ba48a08e0", "IGS PolyGame Master BIOS"),
    GameBios("skns.zip", "3f956c4e7008804cb47cbde49bd5b908", "Super Kaneko Nova System BIOS"),
    GameBios("decocass.zip", "b7e1189b341bf6a8e270017c096d21b0", "DECO Cassette System BIOS"),
    GameBios("isgsm.zip", "4a56d56e2219c5e2b006b66a4263c01c", "ISG Selection Master BIOS"),
    GameBios("nmk004.zip", "bfacf1a68792d5348f93cf724d2f1dda", "NMK004 sound MCU"),
    GameBios("ym2608.zip", "79ae0d2bb1901b7e606b6dc339b79a97", "YM2608 rhythm samples"),
    GameBios("cchip.zip", "df6f8a3d83c028a5cb9f2f2be60773f3", "Taito C-Chip"),
    GameBios("bubsys.zip", "f81298afd68a1a24a49a1a2d9f087964", "Konami Bubble System BIOS"),
    GameBios("midssio.zip", "5904b0de768d1d506e766aa7e18994c1", "Midway SSIO"),
    GameBios("namcoc69.zip", "ad9af7a9560cad74f1644328213748f6", "Namco C69 MCU"),
    GameBios("namcoc70.zip", "aa569a303793510b2b4173480148de4b", "Namco C70 MCU"),
    GameBios("namcoc75.zip", "17516c33298e52424ffb58afc2ad208c", "Namco C75 MCU"),
)

object GameSystems {
    val all: List<GameSystem> = listOf(
        GameSystem("nes", "Nintendo Entertainment System", setOf("nes", "fds", "unf", "unif"),
            GameCore("nestopia", "Nestopia UE", "GPL-2.0"),
            listOf(GameBios("disksys.rom", "ca30b50f880eb660a320674ed365ef7a", "Famicom Disk System", setOf("fds"))),
            alternatives = listOf(GameCore("fceumm", "FCEUmm", "GPL-2.0"), GameCore("mesen", "Mesen", "GPL-3.0")),
            shortName = "NES"),
        GameSystem("snes", "Super Nintendo", setOf("sfc", "smc", "swc", "fig", "bs"),
            GameCore("snes9x", "Snes9x", "Snes9x (non-commercial)", freeLicense = false),
            alternatives = listOf(
                GameCore("snes9x2010", "Snes9x 2010", "Snes9x (non-commercial)", freeLicense = false),
                GameCore("bsnes", "bsnes", "GPL-3.0"),
                // bsnes with HD Mode 7 and widescreen extensions (upstream defaults: Mode 7 at 2x,
                // widescreen in Mode 7 scenes).
                GameCore("bsnes_hd_beta", "bsnes-hd beta", "GPL-3.0"),
            ),
            shortName = "SNES"),
        GameSystem("gb", "Game Boy / Game Boy Color", setOf("gb", "gbc", "dmg"),
            GameCore("gambatte", "Gambatte", "GPL-2.0"),
            listOf(
                GameBios("gb_bios.bin", "32fbbd84168d3482956eb3c5051637f5", "Game Boy"),
                GameBios("gbc_bios.bin", "dbfce9db9deaa2567f6a84fde55f9680", "Game Boy Color"),
            ),
            alternatives = listOf(GameCore("sameboy", "SameBoy", "MIT"), MGBA),
            shortName = "Game Boy"),
        GameSystem("gba", "Game Boy Advance", setOf("gba"),
            MGBA,
            listOf(GameBios("gba_bios.bin", "a860e8c0b6d573d191e4ec7db1b1e4f6", "Game Boy Advance")),
            alternatives = listOf(GameCore("gpsp", "gpSP", "GPL-2.0")),
            shortName = "GBA"),
        GameSystem("megadrive", "Sega Mega Drive / Master System / Game Gear", setOf("md", "gen", "smd", "68k", "sms", "gg", "sg"),
            GameCore("genesis_plus_gx", "Genesis Plus GX", "Genesis Plus GX (non-commercial)", freeLicense = false),
            listOf(
                GameBios("bios_MD.bin", "45e298905a08f9cfb38fd504cd6dbc84", "Mega Drive (TMSS)"),
                GameBios("bios_E.sms", "840481177270d5642a14ca71ee72844c", "Master System EU"),
                GameBios("bios_U.sms", "840481177270d5642a14ca71ee72844c", "Master System US"),
                GameBios("bios_J.sms", "24a519c53f67b00640d0048ef7089105", "Master System JP"),
                GameBios("bios.gg", "672e104c3be3a238301aceffc3b23fd6", "Game Gear"),
            ),
            alternatives = listOf(
                GameCore("picodrive", "PicoDrive", "MAME (non-commercial)", freeLicense = false),
                // Genesis Plus GX rendering extra columns for a widescreen picture.
                GameCore("genesis_plus_gx_wide", "Genesis Plus GX Wide", "Genesis Plus GX (non-commercial)",
                    freeLicense = false),
            ),
            shortName = "Mega Drive"),
        GameSystem("pce", "PC Engine / TurboGrafx-16", setOf("pce", "sgx"),
            GameCore("mednafen_pce_fast", "Beetle PCE Fast", "GPL-2.0"),
            alternatives = listOf(GameCore("mednafen_supergrafx", "Beetle SuperGrafx", "GPL-2.0")),
            shortName = "PC Engine"),
        GameSystem("ngp", "Neo Geo Pocket", setOf("ngp", "ngc"),
            GameCore("mednafen_ngp", "Beetle NeoPop", "GPL-2.0"),
            alternatives = listOf(GameCore("race", "RACE", "GPL-2.0")),
            shortName = "Neo Geo Pocket"),
        GameSystem("wswan", "WonderSwan", setOf("ws", "wsc"),
            GameCore("mednafen_wswan", "Beetle Cygne", "GPL-2.0"),
            shortName = "WonderSwan"),
        GameSystem("lynx", "Atari Lynx", setOf("lnx"),
            GameCore("handy", "Handy", "Zlib"),
            listOf(GameBios("lynxboot.img", "fcd403db69f54290b51035d82f835e7b", "Lynx", emptySet())),
            alternatives = listOf(GameCore("mednafen_lynx", "Beetle Lynx", "GPL-2.0", needsBios = true)),
            shortName = "Lynx"),
        GameSystem("a2600", "Atari 2600", setOf("a26"),
            GameCore("stella2014", "Stella 2014", "GPL-2.0"),
            // Current Stella: more accurate (newer bankswitch schemes, TIA quirks); the light
            // 2014 build stays the default so existing games and states keep their core.
            alternatives = listOf(GameCore("stella", "Stella", "GPL-2.0")),
            shortName = "Atari 2600"),
        GameSystem("vb", "Virtual Boy", setOf("vb", "vboy"),
            GameCore("mednafen_vb", "Beetle VB", "GPL-2.0"),
            shortName = "Virtual Boy"),
        GameSystem("n64", "Nintendo 64", setOf("n64", "z64", "v64"),
            GameCore(
                "mupen64plus_next_gles3", "Mupen64Plus-Next", "GPL-2.0", hardware = true,
                // ParaLLEl-RDP/RSP render with Vulkan (in the ARM builds); GLideN64 with OpenGL ES.
                vulkanOptions = mapOf("mupen64plus-rdp-plugin" to "parallel", "mupen64plus-rsp-plugin" to "parallel"),
                glOptions = mapOf("mupen64plus-rdp-plugin" to "gliden64", "mupen64plus-rsp-plugin" to "hle"),
            ),
            alternatives = listOf(GameCore(
                "parallel_n64", "ParaLLEl N64", "GPL-2.0", hardware = true,
                vulkanOptions = mapOf("parallel-n64-gfxplugin" to "parallel", "parallel-n64-rspplugin" to "parallel"),
                glOptions = mapOf("parallel-n64-gfxplugin" to "glide64", "parallel-n64-rspplugin" to "auto"),
            )),
            shortName = "N64"),
        GameSystem("psx", "PlayStation", setOf("cue", "chd", "pbp", "m3u"),
            GameCore("pcsx_rearmed", "PCSX ReARMed", "GPL-2.0"),
            // Optional: without one the core uses its own BIOS replacement, which runs fewer games.
            listOf(
                GameBios("scph5501.bin", "490f666e1afb15b7362b406ed1cea246", "PlayStation US 3.0"),
                GameBios("scph1001.bin", "924e392ed05558ffdb115408c263dccf", "PlayStation US 2.0"),
                GameBios("scph7001.bin", "1e68c231d0896b7eadcad1d7d8e76129", "PlayStation US 4.1"),
                GameBios("scph101.bin", "6e3735ff4c7dc899ee98981385f6f3d0", "PlayStation US 4.4"),
                GameBios("PSXONPSP660.bin", "c53ca5908936d412331790f4426c6c33", "PlayStation (PSP)"),
            ),
            alternatives = listOf(
                // Its renderer option stays "Auto": OpenGL ES or Vulkan, whichever context the app offers.
                GameCore("swanstation", "SwanStation", "GPL-3.0", hardware = true, needsBios = true),
                GameCore(
                    "mednafen_psx_hw", "Beetle PSX HW", "GPL-2.0", hardware = true, needsBios = true,
                    vulkanOptions = mapOf("beetle_psx_hw_renderer" to "hardware_vk"),
                    glOptions = mapOf("beetle_psx_hw_renderer" to "hardware_gl"),
                ),
            ),
            shortName = "PlayStation"),

        // Extended systems: signed builds are offered after their catalog recipes pass release validation.
        GameSystem("nds", "Nintendo DS / DSi", setOf("nds", "dsi", "ids"),
            // The libretro build server has no 32-bit x86 build of melonDS DS.
            // Ambient's build draws with OpenGL ES 3.2; software stays a core option. A build or a
            // device without it keeps drawing in software.
            GameCore("melondsds", "melonDS DS", "GPL-3.0", hardware = true, supportsVulkan = false,
                // The resolution stays native: the DS LCD filter draws its grid on original pixels.
                defaultOptions = mapOf("melonds_render_mode" to "opengl"),
                supportedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64")),
            bios = listOf(
                GameBios("bios7.bin", "df692a80a5b1bc90728bc3dfc76cd948", "Nintendo DS ARM7"),
                GameBios("bios9.bin", "a392174eb3e572fed6447e956bde4b25", "Nintendo DS ARM9"),
            ),
            alternatives = listOf(GameCore("noods", "NooDS", "GPL-3.0", needsBios = true)),
            shortName = "Nintendo DS", pointerInput = true),
        GameSystem("n3ds", "Nintendo 3DS", setOf("3ds", "3dsx", "cci", "cxi"),
            GameCore("citra2018", "Citra 2018", "GPL-2.0", hardware = true, supportsVulkan = false,
                supportedAbis = setOf("arm64-v8a", "x86_64")),
            // Panda3DS is built for arm64 only (no x86_64 build on the libretro build server).
            alternatives = listOf(GameCore("panda3ds", "Panda3DS", "GPL-3.0",
                hardware = true, supportsVulkan = false, rewind = false, netplay = false, achievements = false,
                supportedAbis = setOf("arm64-v8a")),
                // Current Citra renders with OpenGL ES 3.2 (its Vulkan switch is disabled upstream), arm64 only.
                GameCore("citra", "Citra", "GPL-2.0-or-later", hardware = true, supportsVulkan = false,
                    rewind = false, netplay = false, achievements = false, supportedAbis = setOf("arm64-v8a"))),
            shortName = "3DS", pointerInput = true),
        GameSystem("gamecube", "Nintendo GameCube", setOf("gcm", "dol", "tgc"),
            GameCore("dolphin", "Dolphin", "GPL-2.0", hardware = true, netplay = false, directFile = true,
                supportedAbis = setOf("arm64-v8a", "x86_64")),
            shortName = "GameCube"),
        GameSystem("wii", "Nintendo Wii", setOf("wbfs", "ciso"),
            GameCore("dolphin", "Dolphin", "GPL-2.0", hardware = true, netplay = false, directFile = true,
                supportedAbis = setOf("arm64-v8a", "x86_64")),
            shortName = "Wii", pointerInput = true),
        GameSystem("wiiu", "Nintendo Wii U", setOf("wua", "wud", "wux", "rpx"),
            GameCore("cemu", "Cemu (experimental)", "MPL-2.0", hardware = true, directFile = true,
                requiresVulkan = true, saveStates = false, rewind = false, netplay = false, cheats = false,
                achievements = false, supportedAbis = setOf("arm64-v8a", "x86_64"),
                vulkanOptions = mapOf("cemu_gpu_api" to "Vulkan")),
            shortName = "Wii U", pointerInput = true),
        GameSystem("psp", "PlayStation Portable", setOf("cso", "zso"),
            GameCore("ppsspp", "PPSSPP", "GPL-2.0", hardware = true, rewind = false, netplay = false, cheats = false, directFile = true,
                vulkanOptions = mapOf("ppsspp_rendering_mode" to "Vulkan"),
                glOptions = mapOf("ppsspp_rendering_mode" to "OpenGL")),
            shortName = "PSP"),
        GameSystem("dreamcast", "Sega Dreamcast", setOf("gdi"),
            GameCore("flycast", "Flycast", "GPL-2.0", hardware = true, netplay = false, rewind = false, directFile = true),
            shortName = "Dreamcast"),
        // Disc images shared by multiple systems (.iso/.cue/.chd/.m3u) are selected
        // using their verified disc header or the parent folder, never a global guess.
        GameSystem("saturn", "Sega Saturn", setOf("ccd", "mds"),
            GameCore("mednafen_saturn", "Beetle Saturn", "GPL-2.0", netplay = false),
            bios = listOf(
                GameBios("saturn_bios.bin", "af5828fdff51384f99b3c4926be27762", "Sega Saturn"),
                GameBios("sega_101.bin", "85ec9ca47d8f6807718151cbcca8b964", "Sega Saturn JP"),
                GameBios("mpr-17933.bin", "3240872c70984b6cbfda1586cab68dbe", "Sega Saturn US/EU"),
            ),
            alternatives = listOf(
                GameCore("yabasanshiro", "Yaba Sanshiro (legacy)", "GPL-2.0", hardware = true,
                    supportsVulkan = false, rewind = false, netplay = false, achievements = false),
                GameCore("yabause", "Yabause", "GPL-2.0", netplay = false, achievements = false),
                // Ymir is 64-bit only on the libretro build server.
                GameCore("ymir", "Ymir (experimental)", "GPL-3.0", netplay = false, achievements = false, needsBios = true,
                    supportedAbis = setOf("arm64-v8a", "x86_64")),
            ),
            shortName = "Saturn"),
        GameSystem("ps2", "PlayStation 2", emptySet(),
            GameCore("armsx2", "ARMSX2 (experimental)", "GPL-3.0", hardware = true, rewind = false, netplay = false, cheats = false, achievements = false, directFile = true,
                supportedAbis = setOf("arm64-v8a")),
            shortName = "PS2"),
        GameSystem("c64", "Commodore 64", setOf(
            "d64", "d6z", "d71", "d7z", "d81", "d82", "g64", "g6z", "g41", "g4z",
            "x64", "x6z", "nib", "nbz", "t64", "tap", "prg", "crt", "p00", "d2m", "d4m"
        ),
            GameCore("vice_x64sc", "VICE x64sc", "GPL-2.0"),
            alternatives = listOf(
                GameCore("vice_x64", "VICE x64 (fast)", "GPL-2.0"),
                GameCore("vice_xscpu64", "VICE SuperCPU64", "GPL-2.0"),
            ),
            shortName = "C64"),
        GameSystem("c128", "Commodore 128", emptySet(),
            GameCore("vice_x128", "VICE x128", "GPL-2.0"), shortName = "C128"),
        GameSystem("vic20", "Commodore VIC-20", emptySet(),
            GameCore("vice_xvic", "VICE xvic", "GPL-2.0"), shortName = "VIC-20"),
        GameSystem("plus4", "Commodore Plus/4", emptySet(),
            GameCore("vice_xplus4", "VICE xplus4", "GPL-2.0"), shortName = "Plus/4"),
        GameSystem("pet", "Commodore PET", emptySet(),
            GameCore("vice_xpet", "VICE xpet", "GPL-2.0"), shortName = "PET"),
        GameSystem("cbm2", "Commodore CBM-II", emptySet(),
            GameCore("vice_xcbm2", "VICE xcbm2", "GPL-2.0"),
            alternatives = listOf(GameCore("vice_xcbm5x0", "VICE xcbm5x0", "GPL-2.0")),
            shortName = "CBM-II"),
        GameSystem("a7800", "Atari 7800", setOf("a78"),
            GameCore("prosystem", "ProSystem", "GPL-2.0"),
            shortName = "Atari 7800"),
        GameSystem("a5200", "Atari 5200", setOf("a52"),
            GameCore("a5200", "a5200", "GPL-2.0"),
            alternatives = listOf(ATARI800),
            shortName = "Atari 5200"),
        GameSystem("doom", "Doom", setOf("iwad", "pwad", "pk3"),
            GameCore("prboom", "PrBoom", "GPL-2.0", saveStates = false, rewind = false,
                netplay = false, achievements = false),
            shortName = "Doom", directoryContent = true),
        // Boom3 uses the same engine for Doom 3 and Resurrection of Evil.
        GameSystem("doom3", "Doom 3", setOf("pk4"),
            GameCore("boom3", "Boom3", "GPL-3.0", hardware = true, supportsVulkan = false,
                rewind = false, netplay = false, cheats = false, achievements = false),
            shortName = "Doom 3", directoryContent = true),
        GameSystem("quake", "Quake", emptySet(),
            GameCore("tyrquake", "TyrQuake", "GPL-2.0", hardware = true, vulkanOrSoftware = true,
                saveStates = false, rewind = false, netplay = false, achievements = false,
                vulkanOptions = mapOf("tyrquake_renderer" to "vulkan"),
                glOptions = mapOf("tyrquake_renderer" to "software"),
                // Ordinary GPU rasterization; the alternative emulates the software renderer in compute shaders.
                defaultOptions = mapOf("tyrquake_compute_rendering" to "disabled")),
            shortName = "Quake", directoryContent = true),
        GameSystem("quake2", "Quake II", emptySet(),
            vitaQuake2("vitaquake2", "vitaQuake II", "baseq2"),
            // Each mission pack is its own build of the same engine with the pack's game library.
            alternatives = listOf(
                vitaQuake2("vitaquake2_rogue", "vitaQuake II (Ground Zero)", "rogue", "vitaquake2-rogue"),
                vitaQuake2("vitaquake2_xatrix", "vitaQuake II (The Reckoning)", "xatrix", "vitaquake2-xatrix"),
                vitaQuake2("vitaquake2_zaero", "vitaQuake II (Zaero)", "zaero", "vitaquake2-zaero"),
            ),
            shortName = "Quake II", directoryContent = true),
        // ECWolf plays the Wolfenstein 3D engine games from their data directory; the game entry
        // is the map file (GAMEMAPS.*), its other data files are companions. ecwolf.pk3 is built in.
        GameSystem("wolf3d", "Wolfenstein 3D (ECWolf)", setOf("wl6", "wl1", "sod", "sdm", "n3d"),
            // ECWolf's state serialization is basic: save states work, rewinding is not offered.
            GameCore("ecwolf", "ECWolf", "GPL-2.0", rewind = false, netplay = false, cheats = false,
                achievements = false),
            shortName = "Wolfenstein 3D", directoryContent = true),
        // NXEngine reads Cave Story's resources from Doukutsu.exe and its data directory.
        GameSystem("cavestory", "Cave Story (NXEngine)", emptySet(),
            GameCore("nxengine", "NXEngine", "GPL-3.0", saveStates = false, rewind = false, netplay = false,
                cheats = false, achievements = false),
            shortName = "Cave Story", directoryContent = true),
        // ScummVM: a .scummvm file in the game folder names the game ("monkey"); an empty one
        // lets ScummVM detect it. The whole folder is staged. The core draws with OpenGL ES once
        // ScummVM's engine data (shaders) is installed; A/B click, the d-pad moves the cursor.
        GameSystem("scummvm", "ScummVM", setOf("scummvm"),
            GameCore("scummvm", "ScummVM", "GPL-3.0", hardware = true, supportsVulkan = false, saveStates = false, rewind = false, netplay = false,
                cheats = false, achievements = false,
                defaultOptions = mapOf(
                    "scummvm_video_hw_acceleration" to "enabled",
                    "scummvm_pointer_device" to "pointer",
                    "scummvm_mapper_a" to "RETROKE_LEFT_BUTTON",
                    "scummvm_mapper_b" to "RETROKE_RIGHT_BUTTON",
                    "scummvm_mapper_l" to "RETROK_SPACE",
                    "scummvm_mapper_r" to "RETROK_RETURN",
                )),
            shortName = "ScummVM", pointerInput = true, directoryContent = true),
        // OpenLara plays Tomb Raider I-III from the game folder; the title level in DATA/ (data/ for
        // II and III) is the entry, the levels, cutscenes, FMV and audio beside it are staged with it.
        GameSystem("tombraider", "Tomb Raider (OpenLara)", emptySet(),
            GameCore("openlara", "OpenLara", "BSD-2-Clause", hardware = true, supportsVulkan = false,
                saveStates = false, rewind = false, netplay = false, cheats = false, achievements = false),
            shortName = "Tomb Raider", directoryContent = true),
        // vitaQuake 3 plays Quake III Arena from baseq3 (Team Arena from missionpack, beside baseq3);
        // pak0.pk3 is the entry. Its savestates hold the running game; rewinding is not offered.
        GameSystem("quake3", "Quake III Arena", emptySet(),
            GameCore("vitaquake3", "vitaQuake 3", "GPL-2.0", hardware = true, supportsVulkan = false,
                rewind = false, netplay = false, cheats = false, achievements = false),
            shortName = "Quake III", directoryContent = true),
        // Cannonball reads the unpacked OutRun ROM files (matched by checksum) from the folder of
        // its entry: the sound ROM epr-10187.88, or an empty .game file placed among them.
        GameSystem("cannonball", "OutRun (Cannonball)", setOf("game"),
            GameCore("cannonball", "Cannonball", "Cannonball (non-commercial)", freeLicense = false,
                netplay = false, cheats = false, achievements = false),
            shortName = "OutRun", directoryContent = true),
        // REminiscence plays the DOS version of Flashback from its data folder (LEVEL1.MAP; the
        // demo's DEMO_UK.ABA).
        GameSystem("flashback", "Flashback (REminiscence)", emptySet(),
            GameCore("reminiscence", "REminiscence", "GPL-3.0", netplay = false, cheats = false,
                achievements = false),
            shortName = "Flashback", directoryContent = true),
        // XRick has Rick Dangerous' graphics built in and reads its sounds from data.zip, which it
        // opens itself: a ZIP in a Rick Dangerous (or xrick) folder is the game.
        GameSystem("rickdangerous", "Rick Dangerous (XRick)", emptySet(),
            GameCore("xrick", "XRick", "GPL-3.0", netplay = false, cheats = false, achievements = false),
            shortName = "Rick Dangerous", archiveContent = setOf("zip")),
        // Mr. Boom is a complete game inside the core and reads no content: mrboom.desktop (the
        // libretro database's launcher) or any non-empty .mrboom file is its library entry.
        GameSystem("mrboom", "Mr. Boom", setOf("mrboom"),
            GameCore("mrboom", "Mr. Boom", "MIT", cheats = false, achievements = false),
            shortName = "Mr. Boom"),
        GameSystem("vectrex", "GCE Vectrex", setOf("vec"),
            GameCore("vecx", "VecX", "GPL-3.0", hardware = true, supportsVulkan = false,
                cheats = false, netplay = false), shortName = "Vectrex"),
        GameSystem("odyssey2", "Magnavox Odyssey² / Philips Videopac+", emptySet(),
            GameCore("o2em", "O2EM", "Artistic License", needsBios = true, cheats = false,
                achievements = false, netplay = false),
            bios = listOf(
                GameBios("o2rom.bin", "562d5ebf9e030a40d6fabfc2f33139fd", "Odyssey² G7000"),
                GameBios("c52.bin", "f1071cdb0b6b10dde94d3bc8a6146387", "Videopac G7000 (France)"),
                GameBios("g7400.bin", "c500ff71236068e0dc0d0603d265ae76", "Videopac+ G7400"),
                GameBios("jopac.bin", "279008e4a0db2dc5f1c048853b033828", "Jopac G7400"),
            ), shortName = "Odyssey²"),
        GameSystem("colecovision", "ColecoVision", setOf("col", "cv"),
            GameCore("gearcoleco", "Gearcoleco", "GPL-3.0", needsBios = true, cheats = false,
                netplay = false),
            bios = listOf(GameBios("colecovision.rom", "2c66f5911e5b42b8ebe113403548eee7",
                "ColecoVision OS-7", emptySet())), shortName = "ColecoVision"),
        GameSystem("pokemini", "Pokémon Mini", setOf("min"),
            GameCore("pokemini", "PokeMini", "GPL-3.0", netplay = false, cheats = false),
            bios = listOf(GameBios("bios.min", "1e4fb124a3a886865acb574f388c803d", "Pokémon Mini")),
            shortName = "Pokémon Mini"),
        GameSystem("intellivision", "Mattel Intellivision", setOf("int"),
            GameCore("freeintv", "FreeIntv", "GPL-2.0-or-later", rewind = false, netplay = false, cheats = false),
            bios = listOf(
                GameBios("exec.bin", "62e761035cb657903761800f4437b8af", "Intellivision EXEC", emptySet()),
                GameBios("grom.bin", "0cd5946c6473e42e8e4c2137785e427f", "Intellivision GROM", emptySet()),
            ),
            shortName = "Intellivision"),
        GameSystem("jaguar", "Atari Jaguar / Jaguar CD", setOf("j64", "jag", "abs", "cof"),
            GameCore("virtualjaguar", "Virtual Jaguar", "GPL-3.0", netplay = false,
                defaultOptions = buildMap {
                    put("virtualjaguar_alt_inputs", "enabled")
                    for (port in 1..2) {
                        val prefix = "virtualjaguar_p${port}_retropad_analog_"
                        put(prefix + "ll", "num_7")
                        put(prefix + "lu", "num_8")
                        put(prefix + "lr", "num_9")
                        put(prefix + "rl", "star")
                        put(prefix + "rr", "hash")
                    }
                }),
            shortName = "Jaguar"),
        GameSystem("3do", "3DO Interactive Multiplayer", emptySet(),
            GameCore("opera", "Opera", "LGPL/Non-commercial", freeLicense = false,
                needsBios = true, rewind = false, netplay = false, cheats = false, achievements = false),
            bios = listOf(
                GameBios("panafz1.bin", "f47264dd47fe30f73ab3c010015c155b", "Panasonic FZ-1"),
                GameBios("panafz10.bin", "51f2f43ae2f3508a14d9f56597e2d3ce", "Panasonic FZ-10"),
                GameBios("panafz10-norsa.bin", "1477bda80dc33731a65468c1f5bcbee9", "Panasonic FZ-10 (no RSA)"),
                GameBios("panafz10e-anvil.bin", "a48e6746bd7edec0f40cff078f0bb19f", "Panasonic FZ-10E"),
                GameBios("panafz10e-anvil-norsa.bin", "cf11bbb5a16d7af9875cca9de9a15e09", "Panasonic FZ-10E (no RSA)"),
                GameBios("goldstar.bin", "8639fd5e549bd6238cfee79e3e749114", "GoldStar GDO-101M"),
                GameBios("sanyotry.bin", "35fa1a1ebaaeea286dc5cd15487c13ea", "Sanyo Try"),
                GameBios("panafz1j.bin", "a496cfdded3da562759be3561317b605", "Panasonic FZ-1J"),
                GameBios("panafz1j-norsa.bin", "f6c71de7470d16abe4f71b1444883dc8", "Panasonic FZ-1J (no RSA)"),
            ), shortName = "3DO"),
        GameSystem("sega32x", "Sega 32X", setOf("32x"),
            GameCore("picodrive", "PicoDrive", "MAME (non-commercial)", freeLicense = false),
            shortName = "32X"),
        // A ROM set is a ZIP (or FBNeo 7z) named after the game: never unpacked, played as it is.
        // Non-merged sets are self-contained; a split clone also needs its parent next to it.
        GameSystem("arcade", "Arcade (FinalBurn Neo / MAME 2003-Plus)", emptySet(),
            GameCore("fbneo", "FinalBurn Neo", "FBNeo (non-commercial)", freeLicense = false),
            bios = FBNEO_BIOS,
            alternatives = listOf(GameCore("mame2003_plus", "MAME 2003-Plus", "MAME (non-commercial)",
                freeLicense = false, extensions = setOf("zip"))),
            shortName = "Arcade", archiveContent = setOf("zip", "7z")),
        // DOSBox Pure mounts a ZIP or DOSZ as drive C and boots the game it finds there.
        GameSystem("dos", "MS-DOS", setOf("dosz"),
            GameCore("dosbox_pure", "DOSBox Pure", "GPL-2.0", rewind = false, netplay = false, cheats = false),
            shortName = "DOS", archiveContent = setOf("zip")),
        // Without a Kickstart, PUAE boots its built-in AROS replacement (fewer games run).
        GameSystem("amiga", "Commodore Amiga", setOf("adf", "adz", "dms", "fdi", "ipf", "hdf", "hdz", "lha", "uae"),
            GameCore("puae", "PUAE", "GPL-2.0", netplay = false, achievements = false),
            bios = listOf(
                GameBios("kick34005.A500", "82a21c1890cae844b3df741f2762d48d", "Kickstart 1.3 (A500)"),
                GameBios("kick40063.A600", "e40a5dfb3d017ba8779faba30cbd1c8e", "Kickstart 3.1 (A600)"),
                GameBios("kick40068.A1200", "646773759326fbac3b2311fd8c8793ee", "Kickstart 3.1 (A1200)"),
                GameBios("kick40060.CD32", "5f8924d013dd57a89cf349f4cdedc6b1", "CD32 Kickstart 3.1"),
                GameBios("kick40060.CD32.ext", "bb72565701b1b6faece07d68ea5da639", "CD32 extended ROM"),
                GameBios("kick34005.CDTV", "89da1838a24460e4b93f4f0c5d92d48d", "CDTV extended ROM"),
            ),
            shortName = "Amiga"),
        // Hatari has no built-in TOS: a TOS image named tos.img must be in the system folder.
        GameSystem("atarist", "Atari ST / STE / TT / Falcon", setOf("st", "msa", "stx", "dim"),
            GameCore("hatari", "Hatari", "GPL-2.0-or-later", needsBios = true, netplay = false, achievements = false),
            bios = listOf(GameBios("tos.img", "c1c57ce48e8ee4135885cee9e63a68a2", "Atari TOS", emptySet())),
            shortName = "Atari ST"),
        GameSystem("a800", "Atari 400 / 800 / XL / XE", setOf("xfd", "atr", "dcm", "atx", "car", "xex"),
            ATARI800,
            bios = listOf(
                GameBios("ATARIOSB.ROM", "4177f386a3bac989a981d3fe3388cb6c", "Atari 400/800 OS B"),
                GameBios("ATARIOSA.ROM", "eb1f32f5d9f382db1bbfb8d7f9cb343a", "Atari 400/800 OS A"),
                GameBios("ATARIXL.ROM", "06daac977823773a3eea3422fd26a703", "Atari XL/XE OS"),
                GameBios("ATARIBAS.ROM", "0bac0c6a50104045d902df4503a4c30b", "Atari BASIC"),
            ),
            shortName = "Atari 8-bit"),
        // fMSX has no free replacement BIOS; the machine model chooses which of these it opens.
        GameSystem("msx", "MSX / MSX2 / MSX2+", setOf("mx1", "mx2"),
            GameCore("fmsx", "fMSX", "fMSX (non-commercial)", freeLicense = false, needsBios = true,
                netplay = false, achievements = false),
            bios = listOf(
                GameBios("MSX.ROM", "364a1a579fe5cb8dba54519bcfcdac0d", "MSX BIOS"),
                GameBios("MSX.ROM", "aa95aea2563cd5ec0a0919b44cc17d47", "MSX BIOS"),
                GameBios("MSX2.ROM", "ec3a01c91f24fbddcbcab0ad301bc9ef", "MSX2 BIOS"),
                GameBios("MSX2EXT.ROM", "2183c2aff17cf4297bdb496de78c2e8a", "MSX2 extended BIOS"),
                GameBios("MSX2P.ROM", "847cc025ffae665487940ff2639540e5", "MSX2+ BIOS"),
                GameBios("MSX2P.ROM", "6d8c0ca64e726c82a4b726e9b01cdf1e", "MSX2+ BIOS"),
                GameBios("MSX2PEXT.ROM", "7c8243c71d8f143b2531f01afa6a05dc", "MSX2+ extended BIOS"),
                GameBios("DISK.ROM", "80dcd1ad1a4cf65d64b7ba10504e8190", "MSX disk ROM"),
                GameBios("FMPAC.ROM", "6f69cc8b5ed761b03afd78000dfb0e19", "FM-PAC"),
                GameBios("MSXDOS2.ROM", "6418d091cd6907bbcf940324339e43bb", "MSX-DOS 2"),
                GameBios("PAINTER.ROM", "403cdea1cbd2bb24fae506941f8f655e", "Yamaha Painter"),
                GameBios("KANJI.ROM", "febe8782b466d7c3b16de6d104826b34", "Kanji font"),
            ),
            shortName = "MSX"),
        // Fuse brings the 48K, 128K, +2 and +3 ROMs (Amstrad permits their redistribution).
        GameSystem("zxspectrum", "Sinclair ZX Spectrum", setOf("tzx", "z80", "rzx", "scl", "trd", "szx", "dck"),
            GameCore("fuse", "Fuse", "GPL-3.0", netplay = false, achievements = false),
            shortName = "ZX Spectrum"),
        // Caprice32 includes the CPC 464/664/6128 and AMSDOS ROMs.
        GameSystem("cpc", "Amstrad CPC / GX4000", setOf("cdt", "cpr"),
            GameCore("cap32", "Caprice32", "GPL-2.0-or-later", netplay = false, achievements = false),
            shortName = "Amstrad CPC"),
        // NP2kai's BIOS emulation boots without firmware; the real dumps improve compatibility.
        GameSystem("pc98", "NEC PC-9801 / PC-9821", setOf("d98", "98d", "fdd", "tfd", "hdi", "thd", "nhd", "hdd", "hdn"),
            GameCore("np2kai", "Neko Project II Kai", "MIT", netplay = false, achievements = false),
            bios = listOf(
                GameBios("np2kai/bios.rom", "cd237e16e7e77c06bb58540e9e9fca68", "PC-98 BIOS"),
                GameBios("np2kai/FONT.ROM", "38d32748ae49d1815b0614970849fd40", "PC-98 font ROM"),
                GameBios("np2kai/font.bmp", "7da1e5b7c482d4108d22a5b09631d967", "PC-98 font bitmap"),
                GameBios("np2kai/itf.rom", "72ea51443070f0e9212bfc9b793ee28e", "PC-98 ITF ROM"),
                GameBios("np2kai/sound.rom", "524473c1a5a03b17e21d86a0408ff827", "PC-9801-26K sound ROM"),
                GameBios("np2kai/2608_BD.WAV", "d94546e70f17fd899be8df3544ab6cbb", "YM2608 bass drum"),
                GameBios("np2kai/2608_SD.WAV", "d71004351c8bbfdad53b18222c061d49", "YM2608 snare drum"),
                GameBios("np2kai/2608_TOP.WAV", "593cff6597ab9380d822b8f824fd2c28", "YM2608 top cymbal"),
                GameBios("np2kai/2608_HH.WAV", "08c54a0c1f774a5538a848a6665a34b4", "YM2608 hi-hat"),
                GameBios("np2kai/2608_TOM.WAV", "96a4ead13f364734f79b0c58af2f0e1f", "YM2608 tom"),
                GameBios("np2kai/2608_RIM.WAV", "465ea0768b27da404aec45dfc501404b", "YM2608 rim shot"),
            ),
            shortName = "PC-98"),
        // PX68k has no replacement IPL or character ROM.
        GameSystem("x68000", "Sharp X68000", emptySet(),
            GameCore("px68k", "PX68k", "PX68k (non-commercial)", freeLicense = false, needsBios = true,
                netplay = false, achievements = false),
            bios = listOf(
                GameBios("keropi/iplrom.dat", "7fd4caabac1d9169e289f0f7bbf71d8e", "X68000 IPL ROM", emptySet()),
                GameBios("keropi/cgrom.dat", "cb0a5cfcf7247a7eab74bb2716260269", "X68000 character ROM", emptySet()),
                GameBios("keropi/iplrom30.dat", "f373003710ab4322642f527f567e020a", "X68030 IPL ROM"),
            ),
            shortName = "X68000"),
        // QUASI88 falls back to cisc's PC-8801 pseudo BIOS; the original ROMs run more software.
        GameSystem("pc88", "NEC PC-8801", setOf("u88"),
            GameCore("quasi88", "QUASI88", "BSD-3-Clause / MAME (non-commercial)", freeLicense = false,
                netplay = false, achievements = false),
            bios = listOf(
                GameBios("quasi88/n88.rom", "4f984e04a99d56c4cfe36115415d6eb8", "PC-8801 N88-BASIC"),
                GameBios("quasi88/n88_0.rom", "e28fe3f520bea594350ea8fb00395370", "PC-8801 N88 4th ROM 0"),
                GameBios("quasi88/n88_1.rom", "a8e298da7ac947669bcb1ff25cee0a83", "PC-8801 N88 4th ROM 1"),
                GameBios("quasi88/n88_2.rom", "9d03154fd9abfc28c4e6d4dc705e6e23", "PC-8801 N88 4th ROM 2"),
                GameBios("quasi88/n88_3.rom", "e1791f8154f1cdf22b576a1a365b6e1f", "PC-8801 N88 4th ROM 3"),
                GameBios("quasi88/n88n.rom", "2ff07b8769367321128e03924af668a0", "PC-8801 N-BASIC"),
                GameBios("quasi88/disk.rom", "793f86784e5608352a5d7f03f03e0858", "PC-8801 disk ROM"),
                GameBios("quasi88/n88knj1.rom", "d81c6d5d7ad1a4bbbd6ae22a01257603", "PC-8801 kanji ROM 1"),
                GameBios("quasi88/n88knj2.rom", "898a3b7b6c3326e8b2069765bca2b944", "PC-8801 kanji ROM 2"),
                GameBios("quasi88/n88jisho.rom", "2e548679423370262f36cbde38a22789", "PC-8801 dictionary ROM"),
            ),
            shortName = "PC-88"),
        GameSystem("neogeo", "SNK Neo Geo AES / MVS", setOf("neo"),
            GEOLITH,
            bios = listOf(
                GameBios("aes.zip", "9d2ff2333e23910cf56f7f785609d36a", "Neo Geo AES BIOS"),
                GameBios("neogeo.zip", "00dad01abdbf8ea9e79ad2fe11bdb182", "Neo Geo MVS/AES BIOS"),
                GameBios("irrmaze.zip", "0e369df30a70e45547cef9e4078dc511", "The Irritating Maze BIOS"),
            ),
            shortName = "Neo Geo"),
        // NeoCD reads the console BIOS and the LO ROM from its neocd subfolder.
        GameSystem("neogeocd", "SNK Neo Geo CD", emptySet(),
            GameCore("neocd", "NeoCD", "LGPL-3.0", needsBios = true, netplay = false),
            bios = listOf(
                GameBios("neocd/neocd_f.rom", "8834880c33164ccbe6476b559f3e37de", "Neo Geo CD front loader BIOS"),
                GameBios("neocd/neocd_sf.rom", "043d76d5f0ef836500700c34faef774d", "Neo Geo CD front loader BIOS (SMKDAN)"),
                GameBios("neocd/front-sp1.bin", "5c2366f25ff92d71788468ca492ebeca", "Neo Geo CD front loader BIOS (MAME)"),
                GameBios("neocd/neocd_t.rom", "de3cf45d227ad44645b22aa83b49f450", "Neo Geo CD top loader BIOS"),
                GameBios("neocd/neocd_st.rom", "f6325a33c6d63ea4b9162a3fa8c32727", "Neo Geo CD top loader BIOS (SMKDAN)"),
                GameBios("neocd/top-sp1.bin", "122aee210324c72e8a11116e6ef9c0d0", "Neo Geo CD top loader BIOS (MAME)"),
                GameBios("neocd/neocd_z.rom", "11526d58d4c524daef7d5d677dc6b004", "Neo Geo CDZ BIOS"),
                GameBios("neocd/neocd_sz.rom", "971ee8a36fb72da57aed01758f0a37f5", "Neo Geo CDZ BIOS (SMKDAN)"),
                GameBios("neocd/neocd.bin", "f39572af7584cb5b3f70ae8cc848aba2", "Neo Geo CDZ BIOS (MAME)"),
                GameBios("neocd/uni-bioscd.rom", "08ca8b2dba6662e8024f9e789711c6fc", "Universe BIOS CD"),
                GameBios("neocd/ng-lo.rom", "e255264d85d5765013b1b2fa8109dd53", "Neo Geo LO ROM"),
                GameBios("neocd/000-lo.lo", "fc7599f3f871578fe9a0453662d1c966", "Neo Geo LO ROM (MAME)"),
                GameBios("neocd.zip", "006a881532f2caffc3fe9fb5593f2ed5", "Neo Geo CD BIOS set (Geolith)"),
                GameBios("neocdz.zip", "66bf2aeb1b870eac603925601e48af82", "Neo Geo CDZ BIOS set (Geolith)"),
            ),
            alternatives = listOf(GEOLITH),
            shortName = "Neo Geo CD"),
        // Fantasy consoles: cartridges are single files.
        GameSystem("tic80", "TIC-80", setOf("tic"),
            GameCore("tic80", "TIC-80", "MIT", netplay = false, achievements = false),
            shortName = "TIC-80"),
        // PICO-8 carts come as .p8 or as .p8.png images; a PNG is only a cart in a PICO-8 folder.
        GameSystem("pico8", "PICO-8 (Retro8)", setOf("p8"),
            GameCore("retro8", "Retro8", "GPL-3.0", netplay = false, achievements = false),
            shortName = "PICO-8"),
        GameSystem("wasm4", "WASM-4", setOf("wasm"),
            GameCore("wasm4", "WASM-4", "ISC", netplay = false, achievements = false),
            shortName = "WASM-4"),
        GameSystem("pcfx", "NEC PC-FX", setOf("toc"),
            GameCore("mednafen_pcfx", "Beetle PC-FX", "GPL-2.0-or-later", needsBios = true, netplay = false),
            bios = listOf(GameBios("pcfx.rom", "08e36edbea28a017f79f8d4f7ff9b6d7", "PC-FX BIOS", emptySet())),
            shortName = "PC-FX"),
    )

    /** Display order is independent of registration/default-core order. */
    val alphabetical: List<GameSystem> = all.sortedWith(
        compareBy<GameSystem> { it.name.lowercase(Locale.ROOT) }.thenBy { it.id }
    )

    /** Menus and chips display short names, so sort by exactly those labels. */
    fun sortIdsByName(ids: Iterable<String>): List<String> = ids.distinct().filter { byId(it) != null }.sortedWith(
        compareBy<String> { (byId(it)?.shortName ?: it).lowercase(Locale.ROOT) }.thenBy { it }
    )

    // Content recognized by its file name where the extension is generic (a Windows executable:
    // Cave Story ships DoConfig.exe and others beside it, which are never games).
    private val namedContent = mapOf("doukutsu.exe" to "cavestory",
        // OpenLara's title levels: Tomb Raider (PC, PlayStation, Saturn), Tomb Raider II and III.
        "title.phd" to "tombraider", "title.psx" to "tombraider", "title.sat" to "tombraider",
        "title.tr2" to "tombraider",
        // Flashback (DOS) and its demo.
        "level1.map" to "flashback", "demo_uk.aba" to "flashback",
        // The libretro database's entries: an OutRun sound ROM, Mr. Boom's launcher file.
        "epr-10187.88" to "cannonball", "mrboom.desktop" to "mrboom")

    /** Archives may hold a game (also a disc with its tracks); the system is decided by the files inside. */
    val archiveExtensions = GameArchives.extensions

    private val commodoreIds = setOf("c64", "c128", "vic20", "plus4", "pet", "cbm2")

    /**
     * Shared suffixes still have a bounded set of compatible systems. A folder assignment
     * resolves that ambiguity; it never makes a disc image playable by a cartridge core.
     * Keep these separate from the unambiguous extension defaults above.
     */
    private val sharedFormats: Map<String, Set<String>> = mapOf(
        "wad" to setOf("doom", "wii"),
        "pak" to setOf("quake", "quake2"),
        // Doom mods unless the folder is Quake III's (baseq3, missionpack).
        "pk3" to setOf("doom", "quake3"),
        "iso" to setOf("psx", "psp", "ps2", "saturn", "gamecube", "wii", "3do", "dos", "amiga"),
        "rvz" to setOf("gamecube", "wii"),
        "chd" to setOf("psx", "psp", "ps2", "saturn", "dreamcast", "3do", "jaguar", "dos", "amiga", "pcfx", "neogeocd"),
        "cue" to setOf("psx", "saturn", "dreamcast", "3do", "jaguar", "dos", "amiga", "pcfx", "neogeocd"),
        "ccd" to setOf("saturn", "pcfx"),
        "cdi" to setOf("dreamcast", "jaguar"),
        "m3u" to (setOf("psx", "ps2", "saturn", "dreamcast", "gamecube", "wii", "doom", "dos", "amiga",
            "atarist", "a800", "msx", "zxspectrum", "cpc", "x68000", "pc88") + commodoreIds),
        // Home-computer disk and tape images shared by several machines (Amiga stays the default).
        "dsk" to setOf("cpc", "zxspectrum", "msx"),
        "sna" to setOf("cpc", "zxspectrum"),
        "cas" to setOf("msx", "a800"),
        "fdi" to setOf("amiga", "msx", "pc98"),
        // Japanese computer floppy and hard-disk images.
        "d88" to setOf("pc98", "x68000", "pc88"), "88d" to setOf("pc98", "x68000", "pc88"),
        "2hd" to setOf("pc98", "x68000"), "hdm" to setOf("pc98", "x68000"), "xdf" to setOf("pc98", "x68000"),
        "dup" to setOf("pc98", "x68000"), "dim" to setOf("atarist", "x68000"), "hdf" to setOf("amiga", "x68000"),
        "ipf" to setOf("amiga", "atarist", "zxspectrum"),
        "pbp" to setOf("psx", "psp"),
        "ciso" to setOf("gamecube", "wii", "ps2"),
        "cso" to setOf("psp", "ps2"),
        "zso" to setOf("psp", "ps2"),
    ) + all.first { it.id == "c64" }.extensions.associateWith { ext ->
        when (ext) {
            "prg" -> commodoreIds + "jaguar"
            "tap" -> commodoreIds + "zxspectrum"
            else -> commodoreIds
        }
    }

    // Raw dumps have no universal console identity. Require a compatible explicit assignment
    // or a recognized console directory; generic mixed folders never infer from .bin/.rom.
    private val assignedOnlyFormats = mapOf(
        // Official OpenLara demo launches a level rather than TITLE.PHD. Restrict to assigned engine folders.
        "psx" to setOf("tombraider"), "phd" to setOf("tombraider"),
        // Guest executables from the official PSP/Wii homebrew catalogue, never Android host code.
        "elf" to setOf("psp"), "dol" to setOf("wii"),
        "rom" to setOf("intellivision", "jaguar", "colecovision", "msx", "a800"),
        // Floppy and hard-disk images of a DOS installation (Hatari also mounts VHD hard disks).
        "img" to setOf("dos", "x68000"), "ima" to setOf("dos"), "vhd" to setOf("dos", "atarist"),
        "com" to setOf("a800"),
        "png" to setOf("pico8"),
        "bin" to (setOf("vectrex", "odyssey2", "colecovision", "3do", "jaguar", "intellivision", "megadrive", "sega32x", "a2600", "a5200", "a7800", "a800", "psx", "ps2", "dreamcast") + commodoreIds),
    )

    /** Extensions that belong to several consoles, or need the disc header to identify them. */
    val ambiguousExtensions: Set<String> = sharedFormats.keys

    /** A concrete ROM/descriptor, never an uninspected archive or a firmware/core file. */
    fun acceptsFile(system: GameSystem, name: String): Boolean =
        (extension(name).let { it in system.extensions || system.id in sharedFormats[it].orEmpty() ||
            system.id in assignedOnlyFormats[it].orEmpty() || it in system.archiveContent } ||
            namedContentSystem(name)?.id == system.id) &&
            !isBios(name) && !isEngineData(name) && !isCore(name)

    private val archiveContentFormats: Set<String> = all.flatMap { it.archiveContent }.toSet()

    /**
     * The system that plays [name] as the archive itself, or null when the archive is unpacked
     * like any other. Decided by the assignment, else by the nearest folder named after a system.
     */
    fun archiveContentSystem(name: String, originalPath: String, systemId: String? = null): GameSystem? {
        val ext = extension(name)
        if (ext !in archiveContentFormats || isBios(name)) return null
        if (systemId != null && systemId != "auto")
            return byId(systemId)?.takeIf { ext in it.archiveContent }
        return folderSystem(originalPath) { ext in it.archiveContent }
    }

    private fun folderSystem(originalPath: String, accepts: (GameSystem) -> Boolean): GameSystem? {
        val folders = originalPath.replace('\\', '/').lowercase(Locale.ROOT)
            .substringBeforeLast('/', "").split('/').filter(String::isNotBlank)
        for (index in folders.indices.reversed()) {
            val id = folderId(folders[index], folders.subList(0, index)) ?: continue
            byId(id)?.takeIf(accepts)?.let { return it }
        }
        return null
    }

    /** Quake and Quake II both name a mission pack "rogue": the enclosing game folder decides. */
    private fun folderId(folder: String, ancestors: List<String>): String? =
        if (folder == "rogue" && ancestors.any { folderIds[it] == "quake2" }) "quake2" else folderIds[folder]

    /**
     * Explicit library assignments are a filter, not a fallback to another console. Shared
     * disc/VICE formats may use that assignment; a Wii/GameCube ISO signature remains final.
     * Archives call this with their selected inner filename after bounded metadata probing.
     */
    fun forAssignedFile(
        name: String,
        systemId: String?,
        detected: GameSystem? = forFile(name),
        systemFromHeader: Boolean = false,
    ): GameSystem? {
        if (systemId == null || systemId == "auto") return detected?.takeIf { acceptsFile(it, name) }
        val assigned = byId(systemId) ?: return null
        if (!acceptsFile(assigned, name)) return null
        if (systemFromHeader && detected?.id != assigned.id) return null
        return assigned
    }

    /**
     * Determine the actual system after the ROM was copied from local storage or NAS.
     * GameCube/Wii ISO headers are authoritative; folders only disambiguate shared
     * extensions when no signature is available. No guessing from "game.iso".
     */
    fun forPreparedFile(file: File, originalPath: String = file.name, systemId: String? = null): GameSystem? {
        val header = if (requiresHeaderProbe(file.name)) runCatching {
            RandomAccessFile(file, "r").use { disk ->
                ByteArray(minOf(disk.length(), 0x20L).toInt()).also(disk::readFully)
            }
        }.getOrNull() else null
        return forAssignedFile(file.name, systemId, forSourceFile(file.name, originalPath, header)
            ?: forSourceFile(file.name, file.invariantSeparatorsPath, header),
            systemFromHeader = forDiscHeader(file.name, header) != null)
    }

    /** These ambiguous formats have authoritative signatures: no speculative scan preview. */
    fun requiresHeaderProbe(name: String): Boolean = extension(name) in setOf("iso", "wad")

    /** Read at most 32 bytes even when a remote seekable source returns short chunks. */
    internal fun readClassificationHeader(readAt: (Long, ByteArray, Int) -> Int): ByteArray? {
        val header = ByteArray(32)
        val scratch = ByteArray(32)
        var offset = 0
        while (offset < header.size) {
            val count = readAt(offset.toLong(), scratch, header.size - offset)
            if (count <= 0) break
            require(count <= header.size - offset) { "Invalid classification header read" }
            scratch.copyInto(header, offset, 0, count)
            offset += count
        }
        return header.copyOf(offset).takeIf { it.isNotEmpty() }
    }

    /** A verified disc or WAD signature, kept separate from a folder-name hint. */
    fun forDiscHeader(name: String, header: ByteArray?): GameSystem? {
        if (extension(name) == "wad" && header != null && header.size >= 4) {
            val magic = String(header, 0, 4, Charsets.US_ASCII)
            if (magic == "IWAD" || magic == "PWAD") return byId("doom")
            if (header.size >= 8) {
                val ints = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
                if (ints.getInt(0) == 0x20 && ints.getShort(4).toInt() in setOf(0x4973, 0x6962, 0x426b))
                    return byId("wii")
            }
        }
        if (extension(name) == "iso" && header != null && header.size >= 0x20) {
            val ints = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
            when {
                ints.getInt(0x18) == 0x5D1C9EA3 -> return byId("wii")
                ints.getInt(0x1c) == 0xC2339F3DL.toInt() -> return byId("gamecube")
            }
        }
        return null
    }

    /** Resolves ambiguous file types without copying a large source, using at most 32 header bytes. */
    fun forSourceFile(name: String, originalPath: String, header: ByteArray? = null): GameSystem? {
        forDiscHeader(name, header)?.let { return it }
        val ext = extension(name)
        if (ext in ambiguousExtensions || ext in assignedOnlyFormats) {
            folderSystem(originalPath) { acceptsFile(it, name) }?.let { return it }
        }
        if (ext in archiveContentFormats) return archiveContentSystem(name, originalPath)
        return forFile(name)
    }

    private val folderIds = mapOf(
        "jaguar" to "jaguar", "atari jaguar" to "jaguar", "jaguar cd" to "jaguar",
        "atari jaguar cd" to "jaguar", "atari - jaguar" to "jaguar", "atari - jaguar cd" to "jaguar",
        "3do" to "3do", "3do interactive multiplayer" to "3do", "the 3do company - 3do" to "3do",
        "vectrex" to "vectrex", "gce vectrex" to "vectrex", "gce - vectrex" to "vectrex",
        "odyssey2" to "odyssey2", "odyssey 2" to "odyssey2", "odyssey-2" to "odyssey2", "odyssey²" to "odyssey2",
        "magnavox - odyssey2" to "odyssey2", "magnavox odyssey2" to "odyssey2",
        "videopac" to "odyssey2", "videopac+" to "odyssey2", "philips - videopac+" to "odyssey2",
        "videopac-g7400" to "odyssey2", "videopac-g7000" to "odyssey2",
        "colecovision" to "colecovision", "coleco vision" to "colecovision", "coleco - colecovision" to "colecovision",
        "intellivision" to "intellivision", "mattel - intellivision" to "intellivision",
        "doom" to "doom", "doom2" to "doom", "doom3" to "doom3", "doom 3" to "doom3", "d3xp" to "doom3", "quake" to "quake", "id1" to "quake",
        "hipnotic" to "quake", "rogue" to "quake", "dopa" to "quake", "quoth" to "quake",
        "quake1" to "quake", "quake 1" to "quake",
        "quake2" to "quake2", "quake ii" to "quake2", "quake 2" to "quake2", "baseq2" to "quake2",
        // Quake II mission packs; "rogue" is Quake's second mission pack unless inside a Quake II folder.
        "xatrix" to "quake2", "zaero" to "quake2",
        "wolf3d" to "wolf3d", "wolfenstein 3d" to "wolf3d", "wolfenstein" to "wolf3d", "ecwolf" to "wolf3d",
        "spear of destiny" to "wolf3d", "super 3-d noah's ark" to "wolf3d",
        "cave story" to "cavestory", "cavestory" to "cavestory", "doukutsu" to "cavestory",
        "doukutsu monogatari" to "cavestory", "nxengine" to "cavestory",
        "scummvm" to "scummvm",
        "quake3" to "quake3", "quake 3" to "quake3", "quake iii" to "quake3", "quake iii arena" to "quake3",
        "baseq3" to "quake3", "missionpack" to "quake3", "quake 3 arena" to "quake3", "quake3 arena" to "quake3",
        "tomb raider" to "tombraider", "tombraider" to "tombraider", "openlara" to "tombraider",
        "outrun" to "cannonball", "cannonball" to "cannonball",
        "flashback" to "flashback", "reminiscence" to "flashback",
        "rick dangerous" to "rickdangerous", "rickdangerous" to "rickdangerous", "xrick" to "rickdangerous",
        "mrboom" to "mrboom", "mr. boom" to "mrboom", "mr boom" to "mrboom",
        "c64" to "c64", "commodore 64" to "c64",
        "c128" to "c128", "commodore 128" to "c128",
        "vic20" to "vic20", "vic-20" to "vic20",
        "plus4" to "plus4", "plus-4" to "plus4", "plus 4" to "plus4",
        "pet" to "pet", "commodore pet" to "pet",
        "cbm2" to "cbm2", "cbm-ii" to "cbm2",
        "gamecube" to "gamecube", "game cube" to "gamecube",
        "wii" to "wii", "wiiu" to "wiiu", "wii u" to "wiiu",
        "psp" to "psp", "playstation portable" to "psp",
        "ps2" to "ps2", "playstation 2" to "ps2",
        "saturn" to "saturn", "sega saturn" to "saturn",
        "dreamcast" to "dreamcast", "sega dreamcast" to "dreamcast",
        "psx" to "psx", "ps1" to "psx", "playstation" to "psx",
        "arcade" to "arcade", "mame" to "arcade", "mame2003" to "arcade", "mame2003-plus" to "arcade",
        "mame 2003-plus" to "arcade", "mame2003plus" to "arcade", "fbneo" to "arcade", "fba" to "arcade",
        "finalburn neo" to "arcade", "fbneo - arcade games" to "arcade", "neogeo" to "arcade",
        "neo geo" to "arcade", "snk - neo geo" to "arcade", "cps1" to "arcade", "cps2" to "arcade", "cps3" to "arcade",
        "dos" to "dos", "ms-dos" to "dos", "msdos" to "dos", "dosbox" to "dos", "pc dos" to "dos",
        "amiga" to "amiga", "commodore amiga" to "amiga", "commodore - amiga" to "amiga",
        "cd32" to "amiga", "amiga cd32" to "amiga", "commodore - cd32" to "amiga", "cdtv" to "amiga",
        "whdload" to "amiga",
        "atari st" to "atarist", "atarist" to "atarist", "atari - st" to "atarist", "atari ste" to "atarist",
        "atari falcon" to "atarist", "atari tt" to "atarist",
        "atari 800" to "a800", "atari800" to "a800", "atari 8-bit" to "a800", "atari - 8-bit" to "a800",
        "atari - 8-bit family" to "a800", "atari 8-bit family" to "a800", "atari xl" to "a800", "atari xe" to "a800",
        "atari 400" to "a800", "a800" to "a800",
        "msx" to "msx", "msx1" to "msx", "msx2" to "msx", "msx2+" to "msx", "msx2plus" to "msx",
        "microsoft - msx" to "msx", "microsoft - msx2" to "msx",
        "zx spectrum" to "zxspectrum", "zxspectrum" to "zxspectrum", "spectrum" to "zxspectrum",
        "sinclair - zx spectrum" to "zxspectrum", "sinclair zx spectrum" to "zxspectrum",
        "sinclair - zx spectrum +3" to "zxspectrum", "speccy" to "zxspectrum",
        "cpc" to "cpc", "amstrad cpc" to "cpc", "amstrad - cpc" to "cpc", "amstrad" to "cpc",
        "gx4000" to "cpc", "amstrad - gx4000" to "cpc",
        "pc98" to "pc98", "pc-98" to "pc98", "pc9801" to "pc98", "pc-9801" to "pc98", "pc9821" to "pc98",
        "pc-9821" to "pc98", "nec pc-98" to "pc98", "nec - pc-98" to "pc98", "np2kai" to "pc98",
        "x68000" to "x68000", "x68k" to "x68000", "sharp x68000" to "x68000", "sharp - x68000" to "x68000",
        "pc88" to "pc88", "pc-88" to "pc88", "pc8801" to "pc88", "pc-8801" to "pc88", "nec pc-8801" to "pc88",
        "nec - pc-8001 - pc-8801" to "pc88", "quasi88" to "pc88",
        "pcfx" to "pcfx", "pc-fx" to "pcfx", "nec pc-fx" to "pcfx", "nec - pc-fx" to "pcfx",
        "neogeocd" to "neogeocd", "neocd" to "neogeocd", "neo geo cd" to "neogeocd", "neogeo cd" to "neogeocd",
        "snk - neo geo cd" to "neogeocd", "neo-geo cd" to "neogeocd", "neo geo cdz" to "neogeocd",
        "tic80" to "tic80", "tic-80" to "tic80", "pico8" to "pico8", "pico-8" to "pico8",
        "wasm4" to "wasm4", "wasm-4" to "wasm4",
    )

    // Static catalog indices are constructed once. ROM browsing and NAS scans should
    // not rebuild collections proportional to the number of registered cores per file.
    private val systemsById: Map<String, GameSystem> = all.associateBy { it.id }
    // Keyed by the plain file name: firmware some cores read from a subfolder ("np2kai/bios.rom")
    // is still recognized as "bios.rom" in the file browser.
    private val biosByName: Map<String, List<Pair<GameSystem, GameBios>>> =
        all.flatMap { system -> system.bios.map { system to it } }
            .groupBy { it.second.file.substringAfterLast('/').lowercase(Locale.ROOT) }
    val cores: List<GameCore> = all.flatMap { it.cores }.distinctBy { it.id }
    private val coresById: Map<String, GameCore> = cores.associateBy { it.id }
    // A buildbot download keeps its own file name ("vitaquake2-rogue_libretro_android.so.zip").
    private val coresByBuildbotId: Map<String, GameCore> =
        cores.filter { it.buildbotId != it.id }.associateBy { it.buildbotId }
    private val coreReleaseAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    private val engineDataNames = setOf("prboom.wad", "gzdoom.pk3", "zdoom.pk3", "eos.rom", "writer.rom")

    private val byExtension: Map<String, GameSystem> =
        all.flatMap { system -> system.extensions.map { it to system } }.toMap()

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun namedContentSystem(name: String): GameSystem? =
        namedContent[name.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)]?.let(::byId)

    fun forFile(name: String): GameSystem? = namedContentSystem(name) ?: byExtension[extension(name)]

    /** Files the browser offers as games (archives included). */
    fun isGame(name: String): Boolean =
        (extension(name).let { it in byExtension || it in ambiguousExtensions || it in archiveExtensions } ||
            namedContentSystem(name) != null) &&
            !isBios(name) && !isEngineData(name) && !isCore(name)

    /** A recognized directory can disambiguate raw dumps without creating a global default. */
    fun isGame(name: String, originalPath: String): Boolean = isGame(name) ||
        (extension(name) in assignedOnlyFormats && forSourceFile(name, originalPath)?.let { acceptsFile(it, name) } == true)

    // Engine resources can be staged alongside content, but are never standalone games.
    private fun isEngineData(name: String): Boolean =
        name.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT) in engineDataNames

    fun byId(id: String): GameSystem? = systemsById[id]

    /** Firmware files by name (case-insensitive), for the file browser and imports. */
    /** Firmware candidates for a file name; a core's subfolder ("quasi88/disk.rom") is not part of it. */
    fun bios(name: String): List<Pair<GameSystem, GameBios>> =
        biosByName[name.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)].orEmpty()

    fun isBios(name: String): Boolean =
        name.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT) in biosByName

    /**
     * The core a libretro core file belongs to: "<core>_libretro_android.so" as the buildbot names
     * it, "<core>_libretro.so" as RetroArch keeps it, each also zipped. Ambient release assets
     * use "<abi>--<core>_libretro_android.so.zip". Recognition does not authenticate a local file.
     */
    fun coreForFile(name: String): GameCore? {
        val base = name.substringAfterLast('/').substringAfterLast('\\').lowercase(Locale.ROOT)
        val qualified = "--" in base
        if (qualified && (!base.endsWith("_libretro_android.so.zip") ||
            base.substringBefore("--") !in coreReleaseAbis)) return null
        val lower = (if (qualified) base.substringAfter("--") else base).removeSuffix(".zip")
        if (!lower.endsWith(".so")) return null
        val stem = lower.removeSuffix(".so").removeSuffix("_android")
        if (!stem.endsWith("_libretro")) return null
        val id = stem.removeSuffix("_libretro")
        return coresById[id] ?: coresByBuildbotId[id]
    }

    fun isCore(name: String): Boolean = coreForFile(name) != null
}
