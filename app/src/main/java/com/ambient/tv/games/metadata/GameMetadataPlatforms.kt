package com.ambient.tv.games.metadata

import java.util.Locale
import okhttp3.HttpUrl

/** Explicit provider namespaces. Combined Ambient systems are split by ROM extension. */
internal data class GameMetadataPlatform(val libretro: String?, val screenScraper: Int?, val gamesDbNames: Set<String>)

internal object GameMetadataPlatforms {
    private fun platform(libretro: String?, screenScraper: Int?, vararg names: String) =
        GameMetadataPlatform(libretro, screenScraper, names.map(::normalizedPlatformName).toSet())
    private val gb = platform("Nintendo - Game Boy", 9, "Nintendo Game Boy", "Game Boy")
    private val gbc = platform("Nintendo - Game Boy Color", 10, "Nintendo Game Boy Color", "Game Boy Color")
    private val genesis = platform("Sega - Mega Drive - Genesis", 1, "Sega Genesis", "Sega Mega Drive")
    private val master = platform("Sega - Master System - Mark III", 2, "Sega Master System")
    private val gear = platform("Sega - Game Gear", 21, "Sega Game Gear")
    private val sg1000 = platform("Sega - SG-1000", 109, "Sega SG-1000")
    private val nes = platform("Nintendo - Nintendo Entertainment System", 3, "Nintendo Entertainment System (NES)", "Nintendo Entertainment System", "NES")
    private val fds = platform("Nintendo - Family Computer Disk System", 106, "Nintendo Famicom Disk System", "Famicom Disk System")
    private val pcEngine = platform("NEC - PC Engine - TurboGrafx 16", 31, "TurboGrafx 16", "TurboGrafx-16", "PC Engine")
    private val superGrafx = platform("NEC - PC Engine SuperGrafx", 105, "NEC SuperGrafx", "SuperGrafx")
    private val ngp = platform("SNK - Neo Geo Pocket", 25, "Neo Geo Pocket")
    private val ngpc = platform("SNK - Neo Geo Pocket Color", 82, "Neo Geo Pocket Color")
    private val wonderSwan = platform("Bandai - WonderSwan", 45, "WonderSwan", "Wonder Swan")
    private val wonderSwanColor = platform("Bandai - WonderSwan Color", 46, "WonderSwan Color", "Wonder Swan Color")
    private val nds = platform("Nintendo - Nintendo DS", 15, "Nintendo DS")
    // DSiWare has a separate Libretro thumbnail namespace, not a separate confirmed API ID.
    private val dsi = platform("Nintendo - Nintendo DSi", null, "Nintendo DSi")
    // Jaguar CD has a distinct provider identity; no confirmed Libretro artwork mirror.
    private val jaguarCd = platform(null, 171, "Atari Jaguar CD", "Jaguar CD")
    private val systems = mapOf(
        "snes" to platform("Nintendo - Super Nintendo Entertainment System", 4, "Super Nintendo (SNES)", "Super Nintendo Entertainment System", "Super Nintendo"),
        "gba" to platform("Nintendo - Game Boy Advance", 12, "Nintendo Game Boy Advance", "Game Boy Advance"),
        "lynx" to platform("Atari - Lynx", 28, "Atari Lynx"),
        "a2600" to platform("Atari - 2600", 26, "Atari 2600"),
        "a5200" to platform("Atari - 5200", 40, "Atari 5200"),
        "a7800" to platform("Atari - 7800", 41, "Atari 7800"),
        "vb" to platform("Nintendo - Virtual Boy", 11, "Nintendo Virtual Boy", "Virtual Boy"),
        "n64" to platform("Nintendo - Nintendo 64", 14, "Nintendo 64"),
        "psx" to platform("Sony - PlayStation", 57, "Sony Playstation", "PlayStation"),
        "ps2" to platform("Sony - PlayStation 2", 58, "Sony Playstation 2", "PlayStation 2"),
        "nds" to nds,
        "n3ds" to platform("Nintendo - Nintendo 3DS", 17, "Nintendo 3DS"),
        "gamecube" to platform("Nintendo - GameCube", 13, "Nintendo GameCube"),
        "wii" to platform("Nintendo - Wii", 16, "Nintendo Wii", "Wii"),
        "wiiu" to platform("Nintendo - Wii U", 18, "Nintendo Wii U", "Wii U"),
        "psp" to platform("Sony - PlayStation Portable", 61, "Sony PSP", "Sony PlayStation Portable", "PlayStation Portable"),
        "dreamcast" to platform("Sega - Dreamcast", 23, "Sega Dreamcast"),
        "saturn" to platform("Sega - Saturn", 22, "Sega Saturn"),
        "c64" to platform("Commodore - 64", 66, "Commodore 64"),
        "c128" to platform(null, null, "Commodore 128"),
        "vic20" to platform("Commodore - VIC-20", 73, "Commodore VIC-20", "VIC-20"),
        "plus4" to platform("Commodore - Plus-4", 99, "Commodore Plus/4", "Commodore Plus 4"),
        "pet" to platform("Commodore - PET", 240, "Commodore PET"),
        "cbm2" to platform(null, null, "Commodore CBM-II"),
        "doom" to platform("DOOM", 290, "PC", "PC (Microsoft Windows)"),
        "quake" to platform("Quake", null, "PC", "PC (Microsoft Windows)"),
        "quake2" to platform("Quake II", null, "PC", "PC (Microsoft Windows)"),
        "pokemini" to platform("Nintendo - Pokemon Mini", 211, "Pokemon Mini", "Nintendo Pokemon Mini"),
        "jaguar" to platform("Atari - Jaguar", 27, "Atari Jaguar"),
        "3do" to platform("The 3DO Company - 3DO", 29, "3DO", "3DO Interactive Multiplayer"),
        "intellivision" to platform("Mattel - Intellivision", 115, "Intellivision", "Mattel Intellivision"),
        "vectrex" to platform("GCE - Vectrex", 102, "Vectrex", "GCE Vectrex"),
        // Both models share the ScreenScraper platform; only Odyssey2 has a verified thumbnail mirror.
        "odyssey2" to platform("Magnavox - Odyssey2", 104, "Magnavox Odyssey2", "Magnavox Odyssey 2",
            "Philips Videopac", "Philips Videopac+", "Videopac G7000", "Videopac G7400"),
        "colecovision" to platform("Coleco - ColecoVision", 48, "ColecoVision", "Coleco ColecoVision"),
        "sega32x" to platform("Sega - 32X", 19, "Sega 32X"),
        "arcade" to platform("FBNeo - Arcade Games", 75, "Arcade"),
        "dos" to platform("DOS", 135, "PC", "PC (Microsoft Windows)", "PC - DOS", "MS-DOS"),
        "amiga" to platform("Commodore - Amiga", 64, "Amiga", "Commodore Amiga"),
        "atarist" to platform("Atari - ST", 42, "Atari ST"),
        "a800" to platform("Atari - 8-bit Family", 43, "Atari 800", "Atari 8-bit", "Atari XE"),
        "msx" to platform("Microsoft - MSX", 113, "MSX", "MSX2", "Microsoft MSX"),
        "zxspectrum" to platform("Sinclair - ZX Spectrum", 76, "Sinclair ZX Spectrum", "ZX Spectrum"),
        "cpc" to platform("Amstrad - CPC", 65, "Amstrad CPC"),
        "pc98" to platform("NEC - PC-98", 208, "NEC PC-98", "PC-98", "NEC PC-9801"),
        "x68000" to platform("Sharp - X68000", 79, "Sharp X68000", "X68000"),
        "pc88" to platform("NEC - PC-8001 - PC-8801", 221, "NEC PC-8801", "PC-88"),
        "pcfx" to platform("NEC - PC-FX", 72, "PC-FX", "NEC PC-FX"),
        "neogeo" to platform("SNK - Neo Geo", 142, "Neo Geo", "SNK Neo Geo AES", "SNK Neo Geo MVS"),
        "neogeocd" to platform("SNK - Neo Geo CD", 70, "Neo Geo CD", "SNK Neo Geo CD"),
        // Fantasy consoles: libretro thumbnails only, no confirmed provider platform IDs.
        "tic80" to platform("TIC-80", null, "TIC-80"),
        "pico8" to platform(null, null, "PICO-8"),
        "wasm4" to platform("WASM-4", null, "WASM-4"),
        // PC engine games: the libretro thumbnail namespaces and the PC platforms of the providers
        // (Wolfenstein 3D is a DOS release, ScreenScraper's PC Dos as for DOS).
        "wolf3d" to platform("Wolfenstein 3D", 135, "PC", "PC (Microsoft Windows)", "PC - DOS", "MS-DOS"),
        "cavestory" to platform("Cave Story", null, "PC", "PC (Microsoft Windows)"),
        // ScummVM games come from many computers; the thumbnails have their own namespace.
        "scummvm" to platform("ScummVM", null, "PC", "PC (Microsoft Windows)", "PC - DOS", "MS-DOS"),
        "tombraider" to platform("Tomb Raider", null, "PC", "PC (Microsoft Windows)", "PC - DOS", "MS-DOS"),
        "doom3" to platform("Doom 3", null, "PC", "PC (Microsoft Windows)"),
        "quake3" to platform("Quake III", null, "PC", "PC (Microsoft Windows)"),
        "flashback" to platform("Flashback", null, "PC", "PC (Microsoft Windows)", "PC - DOS", "MS-DOS"),
        "rickdangerous" to platform("Rick Dangerous", null, "PC", "PC (Microsoft Windows)", "PC - DOS", "MS-DOS"),
        "mrboom" to platform("MrBoom", null, "PC", "PC (Microsoft Windows)"),
        // Cannonball plays the arcade game OutRun.
        "cannonball" to platform("Cannonball", null, "Arcade"),
    )

    /** The official thumbnail repos use the same namespaces with spaces replaced by underscores. */
    val libretroThumbnailRepositories: Map<String, String> = (systems.values + listOf(
        gb, gbc, genesis, master, gear, sg1000, nes, fds, pcEngine, superGrafx, ngp, ngpc, wonderSwan, wonderSwanColor, dsi,
    )).mapNotNull { it.libretro }.distinct().associateWith { it.replace(' ', '_') }

    fun forQuery(query: GameMetadataQuery): List<GameMetadataPlatform> {
        val extension = query.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (query.systemId) {
            "nds" -> if (extension == "dsi") listOf(dsi, nds) else listOf(nds, dsi)
            "nes" -> when (extension) {
                "fds" -> listOf(fds)
                "nes", "unf", "unif" -> listOf(nes)
                else -> listOf(nes, fds)
            }
            "gb" -> when (extension) { "gbc" -> listOf(gbc); "gb", "dmg" -> listOf(gb); else -> listOf(gb, gbc) }
            "megadrive" -> when (extension) { "sms" -> listOf(master); "gg" -> listOf(gear); "sg" -> listOf(sg1000)
                "md", "gen", "smd", "68k" -> listOf(genesis); else -> listOf(genesis, master, gear, sg1000) }
            "pce" -> when (extension) {
                "sgx" -> listOf(superGrafx)
                "pce" -> listOf(pcEngine)
                else -> listOf(pcEngine, superGrafx)
            }
            "ngp" -> if (extension == "ngc") listOf(ngpc) else if (extension == "ngp") listOf(ngp) else listOf(ngp, ngpc)
            "jaguar" -> {
                // A named inner suffix (Game.chd.zip) is stronger evidence than an opaque ZIP.
                // Keep both namespaces for archives whose content cannot be inferred.
                var filename = query.filename
                var suffix = extension
                repeat(2) {
                    if (suffix in setOf("zip", "7z", "rar", "gz")) {
                        val inner = filename.substringBeforeLast('.')
                        val next = inner.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (next in setOf("cue", "cdi", "chd", "j64", "jag", "abs", "cof", "prg", "rom", "bin",
                                "zip", "7z", "rar", "gz")) {
                            filename = inner
                            suffix = next
                        }
                    }
                }
                when (suffix) {
                    "cue", "cdi", "chd" -> listOf(jaguarCd)
                    "zip", "7z", "rar", "gz" -> listOfNotNull(systems["jaguar"], jaguarCd)
                    else -> listOfNotNull(systems["jaguar"])
                }
            }
            "wswan" -> if (extension == "wsc") listOf(wonderSwanColor) else if (extension == "ws") listOf(wonderSwan) else listOf(wonderSwan, wonderSwanColor)
            else -> listOfNotNull(systems[query.systemId])
        }
    }

    fun supports(query: GameMetadataQuery, provider: String): Boolean = supports(forQuery(query), provider)

    private fun supports(platforms: List<GameMetadataPlatform>, provider: String): Boolean = platforms.any { platform ->
        when (provider) {
            GameMetadataProviderIds.LIBRETRO -> platform.libretro != null
            GameMetadataProviderIds.SCREENSCRAPER -> platform.screenScraper != null
            GameMetadataProviderIds.THEGAMESDB -> platform.gamesDbNames.isNotEmpty()
            else -> false
        }
    }

    /** Ordered candidates for automatic refresh. Never query an unconfigured service or an unrelated platform. */
    fun automaticProviders(query: GameMetadataQuery, preferred: String, available: List<String>): List<String> {
        if (preferred == "none" || available.isEmpty()) return emptyList()
        val platforms = forQuery(query)
        return (listOf(preferred) + available).distinct()
            .filter { it in available && supports(platforms, it) }
    }

    /** Legacy single-provider selection for callers that only need platform compatibility. */
    fun automaticProvider(query: GameMetadataQuery, preferred: String, available: List<String>): String =
        automaticProviders(query, preferred, available).firstOrNull() ?: preferred

    fun libretroCandidates(query: GameMetadataQuery, catalogTitles: List<String> = emptyList()): List<GameMetadataCandidate> {
        val systems = forQuery(query).mapNotNull { it.libretro }
        if (systems.isEmpty()) return emptyList()
        val pinned = query.providerGameId?.split('|', limit = 2)?.takeIf { it.size == 2 && it[0] in systems }
        // A PAK root may carry a meaningful engine/mission title even though every
        // physical primary file is named pak0.pak. Never reintroduce the old generic
        // artwork candidate after a meaningful lookup fails.
        val enginePrimary = isEnginePrimaryPack(query.systemId, query.filename)
        fun meaningful(name: String): Boolean = !enginePrimary ||
            name.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit) !in setOf("pak0", "pak0pak", "pak0pk3")
        val catalog = catalogTitles.asSequence().map { it.trim().take(256) }
            .filter { it.isNotBlank() && meaningful(it) }.distinct().take(30).toSet()
        val names = if (pinned != null) listOf(pinned[1]) else {
            val catalogFilename = gameCatalogFilename(query.systemId, query.filename)
            (catalog + listOfNotNull(
                query.canonicalTitle?.takeIf(String::isNotBlank), query.title.takeIf(String::isNotBlank),
                query.filename.substringAfterLast('/').substringBeforeLast('.').takeIf(String::isNotBlank),
                catalogFilename.takeIf(String::isNotBlank),
                gameMetadataSearchName(query.title).takeIf(String::isNotBlank),
                gameMetadataSearchName(catalogFilename).takeIf(String::isNotBlank),
            )).map { it.trim().take(256) }.filter { it.isNotBlank() && meaningful(it) }
                .distinct().take(if (catalog.isEmpty()) 6 else 30)
        }
        val selectedSystems = pinned?.let { listOf(it[0]) } ?: systems
        return boundedGameMetadataCandidates(names, selectedSystems, if (catalog.isEmpty()) 12 else 30) { name, system ->
            val imageName = name.map { if (it in "&*/:`<>?\\|\"" || it.isISOControl()) '_' else it }.joinToString("") + ".png"
            fun image(type: String) = HttpUrl.Builder().scheme("https").host("thumbnails.libretro.com")
                .addPathSegment(system).addPathSegment(type).addPathSegment(imageName).build().toUri().toASCIIString()
                // Encode release-tag brackets for the strict persisted-URL URI parser.
                .replace("[", "%5B").replace("]", "%5D")
            GameMetadataCandidate(GameMetadata(
                title = name, canonicalTitle = name, provider = GameMetadataProviderIds.LIBRETRO,
                providerGameId = system + "|" + name, coverUrl = image("Named_Boxarts"),
                backdropUrl = image("Named_Snaps"), titleScreenUrl = image("Named_Titles"),
                sourceUrl = "https://github.com/libretro-thumbnails/libretro-thumbnails",
                region = query.region, language = query.language,
            ), exactMatch = pinned != null || query.canonicalTitle == name, catalogMatch = name in catalog)
        }
    }
}

internal fun normalizedPlatformName(value: String): String = value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
