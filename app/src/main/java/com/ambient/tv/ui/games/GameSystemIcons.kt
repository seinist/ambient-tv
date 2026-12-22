package com.ambient.tv.ui.games

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.ambient.tv.R

/**
 * Native Android vectors from RetroArch's XMB Monochrome theme (CC BY 4.0), with the original
 * Ambient TV C128 and original expanded-system icons retained alongside those assets.
 * Controller, handheld and computer silhouettes keep the source geometry and use the current
 * Ambient TV theme's tint. Provenance and reproduction instructions are recorded in
 * third_party_assets/game_system_icons; attribution is also available in the About settings.
 */
object GameSystemIcons {
    val supportedSystemIds: Set<String> = setOf(
        "nes", "snes", "gb", "gba", "megadrive", "pce", "ngp", "wswan", "lynx", "a2600", "vb", "n64", "psx", "nds", "n3ds", "gamecube", "wii", "wiiu", "psp", "dreamcast", "saturn", "ps2", "c64", "c128", "vic20", "plus4", "pet", "cbm2", "a7800", "a5200", "sega32x", "doom", "doom3", "quake", "quake2", "pokemini", "intellivision", "jaguar", "3do", "vectrex", "odyssey2", "colecovision", "arcade", "dos", "amiga", "atarist", "a800", "msx", "zxspectrum", "cpc", "pc98", "x68000", "pc88", "pcfx", "neogeo", "neogeocd", "tic80", "pico8", "wasm4", "wolf3d", "cavestory", "scummvm", "tombraider", "quake3", "cannonball", "flashback", "rickdangerous", "mrboom"
    )

    @DrawableRes
    fun drawable(systemId: String): Int = when (systemId) {
        "nes" -> R.drawable.game_system_nes
        "snes" -> R.drawable.game_system_snes
        "gb" -> R.drawable.game_system_gb
        "gba" -> R.drawable.game_system_gba
        "megadrive" -> R.drawable.game_system_megadrive
        "pce" -> R.drawable.game_system_pce
        "ngp" -> R.drawable.game_system_ngp
        "wswan" -> R.drawable.game_system_wswan
        "lynx" -> R.drawable.game_system_lynx
        "a2600" -> R.drawable.game_system_a2600
        "vb" -> R.drawable.game_system_vb
        "n64" -> R.drawable.game_system_n64
        "psx" -> R.drawable.game_system_psx
        "nds" -> R.drawable.game_system_nds
        "n3ds" -> R.drawable.game_system_n3ds
        "gamecube" -> R.drawable.game_system_gamecube
        "wii" -> R.drawable.game_system_wii
        "wiiu" -> R.drawable.game_system_wiiu
        "psp" -> R.drawable.game_system_psp
        "dreamcast" -> R.drawable.game_system_dreamcast
        "saturn" -> R.drawable.game_system_saturn
        "ps2" -> R.drawable.game_system_ps2
        "c64" -> R.drawable.game_system_c64
        "c128" -> R.drawable.game_system_c128
        "vic20" -> R.drawable.game_system_vic20
        "plus4" -> R.drawable.game_system_plus4
        "pet" -> R.drawable.game_system_pet
        "cbm2" -> R.drawable.game_system_cbm2
        "a7800" -> R.drawable.game_system_a7800
        "a5200" -> R.drawable.game_system_a5200
        "sega32x" -> R.drawable.game_system_sega32x
        "doom" -> R.drawable.game_system_doom
        "doom3" -> R.drawable.game_system_doom3
        "quake" -> R.drawable.game_system_quake
        "quake2" -> R.drawable.game_system_quake2
        "pokemini" -> R.drawable.game_system_pokemini
        "intellivision" -> R.drawable.game_system_intellivision
        "jaguar" -> R.drawable.game_system_jaguar
        "3do" -> R.drawable.game_system_3do
        "vectrex" -> R.drawable.game_system_vectrex
        "odyssey2" -> R.drawable.game_system_odyssey2
        "colecovision" -> R.drawable.game_system_colecovision
        "arcade" -> R.drawable.game_system_arcade
        "dos" -> R.drawable.game_system_dos
        "amiga" -> R.drawable.game_system_amiga
        "atarist" -> R.drawable.game_system_atarist
        "a800" -> R.drawable.game_system_a800
        "msx" -> R.drawable.game_system_msx
        "zxspectrum" -> R.drawable.game_system_zxspectrum
        "cpc" -> R.drawable.game_system_cpc
        "pc98" -> R.drawable.game_system_pc98
        "x68000" -> R.drawable.game_system_x68000
        "pc88" -> R.drawable.game_system_pc88
        "pcfx" -> R.drawable.game_system_pcfx
        "neogeo" -> R.drawable.game_system_neogeo
        "neogeocd" -> R.drawable.game_system_neogeocd
        "tic80" -> R.drawable.game_system_tic80
        "pico8" -> R.drawable.game_system_pico8
        "wasm4" -> R.drawable.game_system_wasm4
        "wolf3d" -> R.drawable.game_system_wolf3d
        "cavestory" -> R.drawable.game_system_cavestory
        "scummvm" -> R.drawable.game_system_scummvm
        "tombraider" -> R.drawable.game_system_tombraider
        "quake3" -> R.drawable.game_system_quake3
        "cannonball" -> R.drawable.game_system_cannonball
        "flashback" -> R.drawable.game_system_flashback
        "rickdangerous" -> R.drawable.game_system_rickdangerous
        "mrboom" -> R.drawable.game_system_mrboom
        else -> R.drawable.game_library_console
    }
}

@Composable
fun gameSystemVector(systemId: String): ImageVector =
    ImageVector.vectorResource(GameSystemIcons.drawable(systemId))
