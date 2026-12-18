package com.ambient.tv.games.metadata

/**
 * The libretro-database DATs RetroArch loads with "Update Databases": exact catalog names by
 * ROM checksum, nothing else. Libretro's box art uses the same names, so a game named from them
 * gets its cover automatically. Combined Ambient systems take the DATs of every console they
 * play. Disc-system catalogs are title-search only: the library never hashes a disc image.
 * Engine DATs describe individual WAD/PAK files, not complete installation directories.
 */
internal object GameNameDatabases {
    private const val NO_INTRO = "metadat/no-intro/"
    // Lynx and 7800 dumps usually keep their header; No-Intro lists them without it.
    private const val HEADERED = "metadat/headered/"
    private const val REDUMP = "metadat/redump/"
    // DOS catalog entries describe single files inside an installation, never a whole ZIP.
    private val titleOnly = setOf("psx", "ps2", "psp", "saturn", "dreamcast", "gamecube", "wii", "wiiu", "3do", "dos", "pcfx", "neogeocd")
    fun usesChecksums(systemId: String): Boolean = systemId !in titleOnly

    // Arcade catalogs name ROM sets: the identity is the set (ZIP) name, its CRC differs per packer.
    private val setNameCatalogs = setOf("arcade")
    fun keysBySetName(systemId: String): Boolean = systemId in setNameCatalogs

    /** Catalog key of an arcade ROM set, from its archive name ("sf2.zip" -> "S:sf2"). */
    fun setKey(filename: String): String? = filename.substringAfterLast('/').substringAfterLast('\\')
        .substringBeforeLast('.').trim().lowercase(java.util.Locale.ROOT)
        .takeIf { it.isNotEmpty() && it.length <= 64 && it.none { c -> c.isISOControl() } }?.let { "S:$it" }

    private val files: Map<String, List<String>> = mapOf(
        "nes" to listOf(NO_INTRO + "Nintendo - Nintendo Entertainment System", NO_INTRO + "Nintendo - Family Computer Disk System"),
        "snes" to listOf(NO_INTRO + "Nintendo - Super Nintendo Entertainment System"),
        "gb" to listOf(NO_INTRO + "Nintendo - Game Boy", NO_INTRO + "Nintendo - Game Boy Color"),
        "gba" to listOf(NO_INTRO + "Nintendo - Game Boy Advance"),
        "n64" to listOf(NO_INTRO + "Nintendo - Nintendo 64"),
        "nds" to listOf(NO_INTRO + "Nintendo - Nintendo DS", NO_INTRO + "Nintendo - Nintendo DSi"),
        "n3ds" to listOf(NO_INTRO + "Nintendo - Nintendo 3DS", NO_INTRO + "Nintendo - New Nintendo 3DS"),
        "psx" to listOf(REDUMP + "Sony - PlayStation"),
        "ps2" to listOf(REDUMP + "Sony - PlayStation 2"),
        "psp" to listOf(REDUMP + "Sony - PlayStation Portable", NO_INTRO + "Sony - PlayStation Portable (PSN)"),
        "saturn" to listOf(REDUMP + "Sega - Saturn"),
        "dreamcast" to listOf(REDUMP + "Sega - Dreamcast"),
        "gamecube" to listOf(REDUMP + "Nintendo - GameCube"),
        "wii" to listOf(REDUMP + "Nintendo - Wii"),
        "wiiu" to listOf("dat/Nintendo - Wii U"),
        "pet" to listOf("metadat/tosec/Commodore - PET"),
        "vb" to listOf(NO_INTRO + "Nintendo - Virtual Boy"),
        "megadrive" to listOf(NO_INTRO + "Sega - Mega Drive - Genesis", NO_INTRO + "Sega - Master System - Mark III",
            NO_INTRO + "Sega - Game Gear", NO_INTRO + "Sega - SG-1000"),
        "sega32x" to listOf(NO_INTRO + "Sega - 32X"),
        "pce" to listOf(NO_INTRO + "NEC - PC Engine - TurboGrafx 16", NO_INTRO + "NEC - PC Engine SuperGrafx"),
        "ngp" to listOf(NO_INTRO + "SNK - Neo Geo Pocket", NO_INTRO + "SNK - Neo Geo Pocket Color"),
        "wswan" to listOf(NO_INTRO + "Bandai - WonderSwan", NO_INTRO + "Bandai - WonderSwan Color"),
        "lynx" to listOf(HEADERED + "Atari - Lynx", NO_INTRO + "Atari - Lynx"),
        "a2600" to listOf(NO_INTRO + "Atari - 2600"),
        "a5200" to listOf(NO_INTRO + "Atari - 5200"),
        "doom" to listOf("dat/DOOM"),
        "quake" to listOf("dat/Quake"),
        "quake2" to listOf("dat/Quake II"),
        "pokemini" to listOf(NO_INTRO + "Nintendo - Pokemon Mini"),
        "jaguar" to listOf(NO_INTRO + "Atari - Jaguar", REDUMP + "Atari - Jaguar CD"),
        "3do" to listOf(REDUMP + "The 3DO Company - 3DO"),
        "intellivision" to listOf(NO_INTRO + "Mattel - Intellivision"),
        "vectrex" to listOf(NO_INTRO + "GCE - Vectrex"),
        "odyssey2" to listOf(NO_INTRO + "Magnavox - Odyssey2", NO_INTRO + "Philips - Videopac+"),
        "colecovision" to listOf(NO_INTRO + "Coleco - ColecoVision"),
        "a7800" to listOf(HEADERED + "Atari - 7800", NO_INTRO + "Atari - 7800"),
        "c64" to listOf(NO_INTRO + "Commodore - 64"),
        "vic20" to listOf(NO_INTRO + "Commodore - VIC-20"),
        "plus4" to listOf(NO_INTRO + "Commodore - Plus-4"),
        "arcade" to listOf("metadat/fbneo-split/FBNeo - Arcade Games", "metadat/mame-nonmerged/MAME 2003-Plus"),
        "dos" to listOf("dat/DOS"),
        "amiga" to listOf(NO_INTRO + "Commodore - Amiga", "metadat/tosec/Commodore - Amiga"),
        "atarist" to listOf(NO_INTRO + "Atari - ST", "metadat/tosec/Atari - ST"),
        "a800" to listOf(NO_INTRO + "Atari - 8-bit Family", "metadat/tosec/Atari - 8-bit Family"),
        "msx" to listOf(NO_INTRO + "Microsoft - MSX", NO_INTRO + "Microsoft - MSX2"),
        "zxspectrum" to listOf(NO_INTRO + "Sinclair - ZX Spectrum +3", "metadat/tosec/Sinclair - ZX Spectrum"),
        "cpc" to listOf("metadat/tosec/Amstrad - CPC", "metadat/tosec/Amstrad - GX4000"),
        "pc98" to listOf("metadat/tosec/NEC - PC-98", REDUMP + "NEC - PC-98"),
        "x68000" to listOf(NO_INTRO + "Sharp - X68000", "metadat/tosec/Sharp - X68000"),
        "pc88" to listOf("metadat/tosec/NEC - PC-88"),
        "pcfx" to listOf(REDUMP + "NEC - PC-FX"),
        "neogeo" to listOf("dat/SNK - Neo Geo"),
        "neogeocd" to listOf(REDUMP + "SNK - Neo Geo CD"),
        "tic80" to listOf("dat/TIC-80"),
        "pico8" to listOf("dat/PICO-8"),
        "wasm4" to listOf("dat/WASM-4"),
        "wolf3d" to listOf("dat/Wolfenstein 3D"),
        "cavestory" to listOf("dat/Cave Story"),
        // Keyed by the CRC of the .scummvm file's game id ("monkey").
        "scummvm" to listOf("dat/ScummVM"),
        "tombraider" to listOf("dat/Tomb Raider"),
        "quake3" to listOf("dat/Quake III"),
        "cannonball" to listOf("dat/Cannonball"),
        "flashback" to listOf("dat/Flashback"),
        "rickdangerous" to listOf("dat/Rick Dangerous"),
        "mrboom" to listOf("dat/MrBoom"),
    ).mapValues { (_, names) -> names.map { "$it.dat" } }

    /** Paths below libretro-database's root; empty for a system without one. */
    fun files(systemId: String): List<String> = files[systemId].orEmpty()

    // The upstream root dat/ directory is not a general download endpoint. Permit only
    // the exact registered catalogs, including the engine title catalogs.
    val rootDatFiles: Set<String> = files.values.flatten().filter { it.startsWith("dat/") }.toSet()

    /** libretro's per-field metadata folders and the value key each DAT uses. */
    val factFields: List<Pair<String, String>> = listOf(
        "genre" to "genre", "developer" to "developer", "publisher" to "publisher",
        "franchise" to "franchise", "maxusers" to "users", "releaseyear" to "releaseyear",
    )

    /**
     * Metadata DATs for [systemId] (genre, developer, ...), keyed like the name catalogs:
     * folder → paths. Same console names as the No-Intro/Redump catalogs; a missing file
     * upstream is simply absent. Engine catalogs (dat/...) have none.
     */
    fun factFiles(systemId: String): Map<String, List<String>> {
        val consoles = files(systemId).filter { it.startsWith("metadat/") }
            .map { it.substringAfterLast('/') }.distinct()
        if (consoles.isEmpty()) return emptyMap()
        return factFields.associate { (folder, _) -> folder to consoles.map { "metadat/$folder/$it" } }
    }

    val systems: Set<String> get() = files.keys
}
