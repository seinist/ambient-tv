package com.ambient.tv.ui.games

import android.content.Context
import com.ambient.tv.games.GameShader
import java.io.File
import java.security.MessageDigest

/**
 * Fixed Vulkan Slang presets: the compact original effects plus a pinned subset
 * of authentic Libretro upscalers, including ScaleFX's floating-point multipass
 * chain. GLES remains the default; native WSI renders these through librashader.
 *
 * Asset names are fixed and allowlisted. No untrusted path is passed to native code.
 */
internal object GameVulkanSlangPresets {
    private const val VERSION = "v2"
    private const val MAX_FILE_BYTES = 16_384
    private const val MAX_PRESET_BYTES = 96 * 1024
    private data class Preset(val path: String, val files: List<String>)
    private fun preset(path: String, vararg sources: String) =
        Preset(path, sources.toList() + path)

    // This is the complete dependency closure. No runtime imports, downloaded
    // presets or user-controlled shader paths are accepted by the native path.
    private val supported: Map<GameShader, Preset> = mapOf(
        GameShader.GBA_COLOR to preset("frontend-gba-color.slangp", "frontend-gba-color.slang"),
        GameShader.DS_LCD to preset("frontend-ds-lcd.slangp", "frontend-ds-lcd.slang"),
        GameShader.SHARP to preset("frontend-sharp.slangp", "frontend-sharp.slang"),
        GameShader.CRT to preset("frontend-crt.slangp", "frontend-crt.slang"),
        GameShader.LCD to preset("frontend-lcd.slangp", "frontend-lcd.slang"),
        GameShader.CRT_LIGHT to preset("crt-light.slangp", "crt-light.slang"),
        GameShader.CRT_GEOMETRY to preset("crt-geometry.slangp", "crt-geometry.slang"),
        GameShader.CRT_APERTURE to preset("crt-aperture.slangp", "crt-aperture.slang"),
        GameShader.CRT_GLOW to preset("crt-glow.slangp", "crt-glow-horizontal.slang", "crt-glow-final.slang"),
        GameShader.GAMEBOY_DMG to preset("gb-dmg.slangp", "gb-dmg.slang"),
        GameShader.GBC_GRID to preset("gbc-grid.slangp", "gbc-grid.slang"),
        GameShader.NTSC_COMPOSITE to preset("ntsc.slangp", "ntsc.slang"),
        GameShader.COLOR_BOOST to preset("color-boost.slangp", "color-boost.slang"),
        GameShader.SHARP_BILINEAR to preset("sharp-bilinear.slangp", "sharp-bilinear.slang"),
        GameShader.SCALEFX to preset(
            "upstream/edge-smoothing/scalefx/scalefx.slangp",
            "upstream/stock.slang",
            "upstream/edge-smoothing/scalefx/shaders/scalefx-pass0.slang",
            "upstream/edge-smoothing/scalefx/shaders/scalefx-pass1.slang",
            "upstream/edge-smoothing/scalefx/shaders/scalefx-pass2.slang",
            "upstream/edge-smoothing/scalefx/shaders/scalefx-pass3.slang",
            "upstream/edge-smoothing/scalefx/shaders/scalefx-pass4.slang",
        ),
        GameShader.SABR to preset(
            "upstream/edge-smoothing/sabr/sabr.slangp",
            "upstream/edge-smoothing/sabr/shaders/sabr-v3.0.slang",
        ),
        GameShader.XBR_LV2 to preset(
            "upstream/edge-smoothing/xbr/other presets/xbr-lv2-standalone.slangp",
            "upstream/edge-smoothing/xbr/shaders/xbr-lv2-standalone.slang",
        ),
        GameShader.XBRZ_FREESCALE to preset(
            "upstream/edge-smoothing/xbrz/xbrz-freescale.slangp",
            "upstream/edge-smoothing/xbrz/shaders/xbrz-freescale.slang",
        ),
        GameShader.XSAL_2X to preset(
            "upstream/edge-smoothing/xsal/2xsal.slangp",
            "upstream/edge-smoothing/xsal/shaders/2xsal.slang",
            "upstream/interpolation/shaders/bicubic/bicubic-y.slang",
            "upstream/interpolation/shaders/bicubic/bicubic-x.slang",
        ),
        GameShader.SUPER_2XSAI to preset(
            "upstream/edge-smoothing/eagle/super-2xsai.slangp",
            "upstream/edge-smoothing/eagle/shaders/super-2xsai.slang",
            "upstream/interpolation/shaders/bicubic/bicubic-y.slang",
            "upstream/interpolation/shaders/bicubic/bicubic-x.slang",
        ),
        GameShader.SUPER_EAGLE to preset(
            "upstream/edge-smoothing/eagle/supereagle.slangp",
            "upstream/edge-smoothing/eagle/shaders/supereagle.slang",
        ),
        GameShader.SCALEHQ2X to preset(
            "upstream/edge-smoothing/scalehq/2xScaleHQ.slangp",
            "upstream/edge-smoothing/scalehq/shaders/2xScaleHQ.slang",
            "upstream/interpolation/shaders/bicubic/bicubic-y.slang",
            "upstream/interpolation/shaders/bicubic/bicubic-x.slang",
        ),
    )

    private val softwarePixel = preset("software-pixel.slangp", "software-pixel.slang")

    private val pqSharpBilinear = preset("sharp-bilinear-pq.slangp", "sharp-bilinear-pq.slang")
    private val pqColorBoost = preset("color-boost-pq.slangp", "color-boost-pq.slang")
    private val hlgSharpBilinear = preset("sharp-bilinear-hlg.slangp", "sharp-bilinear-hlg.slang")
    private val hlgColorBoost = preset("color-boost-hlg.slangp", "color-boost-hlg.slang")
    // No scRGB input option is advertised until the core + fallback contracts exist.
    private val scrgbSharpBilinear = preset("sharp-bilinear-scrgb.slangp", "sharp-bilinear-scrgb.slang")
    private val scrgbColorBoost = preset("color-boost-scrgb.slangp", "color-boost-scrgb.slang")
    private val pqCrtLight = preset("crt-light-pq.slangp", "crt-light-pq.slang")
    private val pqCrtGeometry = preset("crt-geometry-pq.slangp", "crt-geometry-pq.slang")
    private val pqCrtAperture = preset("crt-aperture-pq.slangp", "crt-aperture-pq.slang")
    private val pqCrtGlow = preset("crt-glow-pq.slangp", "crt-glow-horizontal-pq.slang", "crt-glow-final-pq.slang")
    private val pqNtsc = preset("ntsc-pq.slangp", "ntsc-pq.slang")
    private val hlgCrtLight = preset("crt-light-hlg.slangp", "crt-light-hlg.slang")
    private val hlgCrtGeometry = preset("crt-geometry-hlg.slangp", "crt-geometry-hlg.slang")
    private val hlgCrtAperture = preset("crt-aperture-hlg.slangp", "crt-aperture-hlg.slang")
    private val hlgCrtGlow = preset("crt-glow-hlg.slangp", "crt-glow-horizontal-hlg.slang", "crt-glow-final-hlg.slang")
    private val hlgNtsc = preset("ntsc-hlg.slangp", "ntsc-hlg.slang")
    private val scrgbCrtLight = preset("crt-light-scrgb.slangp", "crt-light-scrgb.slang")
    private val scrgbCrtGeometry = preset("crt-geometry-scrgb.slangp", "crt-geometry-scrgb.slang")
    private val scrgbCrtAperture = preset("crt-aperture-scrgb.slangp", "crt-aperture-scrgb.slang")
    private val scrgbCrtGlow = preset("crt-glow-scrgb.slangp", "crt-glow-horizontal-scrgb.slang", "crt-glow-final-scrgb.slang")
    private val scrgbNtsc = preset("ntsc-scrgb.slangp", "ntsc-scrgb.slang")
    private val pqSabr = preset("hdr-derived/sabr-pq.slangp", "hdr-derived/sabr-pq.slang")
    private val pqXbrLv2 = preset("hdr-derived/xbr-lv2-pq.slangp", "hdr-derived/xbr-lv2-pq.slang")
    private val pqXbrzFreescale = preset("hdr-derived/xbrz-freescale-pq.slangp", "hdr-derived/xbrz-freescale-pq.slang")
    private val pqSuperEagle = preset("hdr-derived/super-eagle-pq.slangp", "hdr-derived/super-eagle-pq.slang")
    private val hlgSabr = preset("hdr-derived/sabr-hlg.slangp", "hdr-derived/sabr-hlg.slang")
    private val hlgXbrLv2 = preset("hdr-derived/xbr-lv2-hlg.slangp", "hdr-derived/xbr-lv2-hlg.slang")
    private val hlgXbrzFreescale = preset("hdr-derived/xbrz-freescale-hlg.slangp", "hdr-derived/xbrz-freescale-hlg.slang")
    private val hlgSuperEagle = preset("hdr-derived/super-eagle-hlg.slangp", "hdr-derived/super-eagle-hlg.slang")
    private val scrgbSabr = preset("hdr-derived/sabr-scrgb.slangp", "hdr-derived/sabr-scrgb.slang")
    private val scrgbXbrLv2 = preset("hdr-derived/xbr-lv2-scrgb.slangp", "hdr-derived/xbr-lv2-scrgb.slang")
    private val scrgbXbrzFreescale = preset("hdr-derived/xbrz-freescale-scrgb.slangp", "hdr-derived/xbrz-freescale-scrgb.slang")
    private val scrgbSuperEagle = preset("hdr-derived/super-eagle-scrgb.slangp", "hdr-derived/super-eagle-scrgb.slang")
    private val pqXsal2x = preset("hdr-derived/xsal-2x-pq.slangp", "hdr-derived/xsal-2x-pq.slang", "hdr-derived/bicubic-y-pq.slang", "hdr-derived/bicubic-x-pq.slang")
    private val pqSuper2xsai = preset("hdr-derived/super-2xsai-pq.slangp", "hdr-derived/super-2xsai-pq.slang", "hdr-derived/bicubic-y-pq.slang", "hdr-derived/bicubic-x-pq.slang")
    private val pqScalehq2x = preset("hdr-derived/scalehq-2x-pq.slangp", "hdr-derived/scalehq-2x-pq.slang", "hdr-derived/bicubic-y-pq.slang", "hdr-derived/bicubic-x-pq.slang")
    private val hlgXsal2x = preset("hdr-derived/xsal-2x-hlg.slangp", "hdr-derived/xsal-2x-hlg.slang", "hdr-derived/bicubic-y-hlg.slang", "hdr-derived/bicubic-x-hlg.slang")
    private val hlgSuper2xsai = preset("hdr-derived/super-2xsai-hlg.slangp", "hdr-derived/super-2xsai-hlg.slang", "hdr-derived/bicubic-y-hlg.slang", "hdr-derived/bicubic-x-hlg.slang")
    private val hlgScalehq2x = preset("hdr-derived/scalehq-2x-hlg.slangp", "hdr-derived/scalehq-2x-hlg.slang", "hdr-derived/bicubic-y-hlg.slang", "hdr-derived/bicubic-x-hlg.slang")
    private val scrgbXsal2x = preset("hdr-derived/xsal-2x-scrgb.slangp", "hdr-derived/xsal-2x-scrgb.slang", "hdr-derived/bicubic-y-scrgb.slang", "hdr-derived/bicubic-x-scrgb.slang")
    private val scrgbSuper2xsai = preset("hdr-derived/super-2xsai-scrgb.slangp", "hdr-derived/super-2xsai-scrgb.slang", "hdr-derived/bicubic-y-scrgb.slang", "hdr-derived/bicubic-x-scrgb.slang")
    private val scrgbScalehq2x = preset("hdr-derived/scalehq-2x-scrgb.slangp", "hdr-derived/scalehq-2x-scrgb.slang", "hdr-derived/bicubic-y-scrgb.slang", "hdr-derived/bicubic-x-scrgb.slang")
    private val pqScalefx = preset("hdr-derived/scalefx-pq.slangp", "upstream/stock.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass0.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass1.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass2.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass3.slang", "hdr-derived/scalefx-final-pq.slang")
    private val hlgScalefx = preset("hdr-derived/scalefx-hlg.slangp", "upstream/stock.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass0.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass1.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass2.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass3.slang", "hdr-derived/scalefx-final-hlg.slang")
    private val scrgbScalefx = preset("hdr-derived/scalefx-scrgb.slangp", "upstream/stock.slang", "hdr-derived/scalefx-metric-scrgb.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass1.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass2.slang", "upstream/edge-smoothing/scalefx/shaders/scalefx-pass3.slang", "hdr-derived/scalefx-final-scrgb.slang")
    private val pqGbDmg = preset("gb-dmg-pq.slangp", "gb-dmg-pq.slang")
    private val pqGbcGrid = preset("gbc-grid-pq.slangp", "gbc-grid-pq.slang")
    private val hlgGbDmg = preset("gb-dmg-hlg.slangp", "gb-dmg-hlg.slang")
    private val hlgGbcGrid = preset("gbc-grid-hlg.slangp", "gbc-grid-hlg.slang")
    private val scrgbGbDmg = preset("gb-dmg-scrgb.slangp", "gb-dmg-scrgb.slang")
    private val scrgbGbcGrid = preset("gbc-grid-scrgb.slangp", "gbc-grid-scrgb.slang")
    private val pqPresets = mapOf(GameShader.SHARP_BILINEAR to pqSharpBilinear, GameShader.COLOR_BOOST to pqColorBoost, GameShader.CRT_LIGHT to pqCrtLight, GameShader.CRT_GEOMETRY to pqCrtGeometry, GameShader.CRT_APERTURE to pqCrtAperture, GameShader.CRT_GLOW to pqCrtGlow, GameShader.NTSC_COMPOSITE to pqNtsc, GameShader.SABR to pqSabr, GameShader.XBR_LV2 to pqXbrLv2, GameShader.XBRZ_FREESCALE to pqXbrzFreescale, GameShader.SUPER_EAGLE to pqSuperEagle, GameShader.XSAL_2X to pqXsal2x, GameShader.SUPER_2XSAI to pqSuper2xsai, GameShader.SCALEHQ2X to pqScalehq2x, GameShader.SCALEFX to pqScalefx, GameShader.GAMEBOY_DMG to pqGbDmg, GameShader.GBC_GRID to pqGbcGrid)
    private val hlgPresets = mapOf(GameShader.SHARP_BILINEAR to hlgSharpBilinear, GameShader.COLOR_BOOST to hlgColorBoost, GameShader.CRT_LIGHT to hlgCrtLight, GameShader.CRT_GEOMETRY to hlgCrtGeometry, GameShader.CRT_APERTURE to hlgCrtAperture, GameShader.CRT_GLOW to hlgCrtGlow, GameShader.NTSC_COMPOSITE to hlgNtsc, GameShader.SABR to hlgSabr, GameShader.XBR_LV2 to hlgXbrLv2, GameShader.XBRZ_FREESCALE to hlgXbrzFreescale, GameShader.SUPER_EAGLE to hlgSuperEagle, GameShader.XSAL_2X to hlgXsal2x, GameShader.SUPER_2XSAI to hlgSuper2xsai, GameShader.SCALEHQ2X to hlgScalehq2x, GameShader.SCALEFX to hlgScalefx, GameShader.GAMEBOY_DMG to hlgGbDmg, GameShader.GBC_GRID to hlgGbcGrid)

    private val scrgbPresets = mapOf(
        GameShader.SHARP_BILINEAR to scrgbSharpBilinear, GameShader.COLOR_BOOST to scrgbColorBoost,
        GameShader.CRT_LIGHT to scrgbCrtLight, GameShader.CRT_GEOMETRY to scrgbCrtGeometry,
        GameShader.CRT_APERTURE to scrgbCrtAperture, GameShader.CRT_GLOW to scrgbCrtGlow,
        GameShader.NTSC_COMPOSITE to scrgbNtsc,
        GameShader.SABR to scrgbSabr, GameShader.XBR_LV2 to scrgbXbrLv2, GameShader.XBRZ_FREESCALE to scrgbXbrzFreescale, GameShader.SUPER_EAGLE to scrgbSuperEagle,
        GameShader.XSAL_2X to scrgbXsal2x, GameShader.SUPER_2XSAI to scrgbSuper2xsai, GameShader.SCALEHQ2X to scrgbScalehq2x,
        GameShader.SCALEFX to scrgbScalefx,
        GameShader.GAMEBOY_DMG to scrgbGbDmg, GameShader.GBC_GRID to scrgbGbcGrid,
    )

    fun supports(shader: GameShader, selectedPack: String?, transfer: GameVulkanTransferMode = GameVulkanTransferMode.SDR,
                 softwareSource: Boolean = false): Boolean =
        selectedPack == null && !com.ambient.tv.games.GameShaderPackMigration.isExternal(shader) && when (transfer) {
            GameVulkanTransferMode.SDR -> shader in supported || (softwareSource && shader == GameShader.PIXEL)
            GameVulkanTransferMode.PQ_BT2020 -> shader in pqPresets
            GameVulkanTransferMode.HLG_BT2020 -> shader in hlgPresets
            GameVulkanTransferMode.SCRGB_LINEAR -> shader in scrgbPresets
        }

    /** Returns null when a built-in preset is absent/damaged; GLES still plays the game. */
    @Synchronized
    fun prepare(context: Context, shader: GameShader, selectedPack: String?,
                transfer: GameVulkanTransferMode = GameVulkanTransferMode.SDR,
                softwareSource: Boolean = false): String? {
        if (!supports(shader, selectedPack, transfer, softwareSource)) return null
        val preset = when (transfer) {
            GameVulkanTransferMode.PQ_BT2020 -> pqPresets[shader]
            GameVulkanTransferMode.HLG_BT2020 -> hlgPresets[shader]
            GameVulkanTransferMode.SCRGB_LINEAR -> scrgbPresets[shader]
            GameVulkanTransferMode.SDR -> if (softwareSource && shader == GameShader.PIXEL) softwarePixel else supported[shader]
        } ?: return null
        var external = false
        val result = runCatching {
            val module = com.ambient.tv.modules.SystemModuleHost.loadSelected(com.ambient.tv.modules.SystemModule.SHADERS)
            external = module != null
            // Native code opens this SONAME in the host linker namespace. A
            // complete package has already loaded it before any preset is used.
            if (module?.nativeDirectory == null) {
                if (!com.ambient.tv.modules.SystemModuleAvailability.bundled(com.ambient.tv.modules.SystemModule.SHADERS))
                    return@runCatching null
                System.loadLibrary("librashader_capi")
            }
            if (RetroCoreRuntime.isolated) {
                val path = module?.nativeDirectory?.resolve("liblibrashader_capi.so")?.absolutePath
                    ?: "liblibrashader_capi.so"
                val probe = com.ambient.tv.ui.player.backend.VulkanNativeProbe
                if (!probe.available) return@runCatching null
                val resolver = probe.sharedShaderResolver(path)
                if (resolver == 0L) return@runCatching null
                RetroCoreRuntime.core.bindSharedShader(resolver)
            }
            if (module != null) {
                val directory = File(module.assets, "games/slang")
                val prefix = directory.canonicalPath + File.separator
                var bytes = 0L
                for (filename in preset.files) {
                    val file = File(directory, filename)
                    check(file.canonicalPath.startsWith(prefix) && file.isFile &&
                        file.length() in 1L..MAX_FILE_BYTES.toLong())
                    bytes += file.length()
                    check(bytes <= MAX_PRESET_BYTES)
                }
                // The verified process-leased materialized tree is immutable.
                // Never overwrite shared bundled-cache files with another module version.
                return@runCatching File(directory, preset.path).absolutePath
            }
            val directory = File(context.noBackupFilesDir, "games/vulkan-slang/$VERSION")
            if (!directory.isDirectory && !directory.mkdirs())
                error("Cannot prepare Vulkan shader storage")
            val directoryPrefix = directory.canonicalPath + File.separator
            var presetBytes = 0
            preset.files.forEach { filename ->
                val source = context.assets.open("games/slang/$filename").use { input ->
                    input.readBytes().also { check(it.size in 1..MAX_FILE_BYTES) }
                }
                presetBytes += source.size
                check(presetBytes <= MAX_PRESET_BYTES)
                val target = File(directory, filename)
                check(target.canonicalPath.startsWith(directoryPrefix))
                val parent = checkNotNull(target.parentFile)
                if (!parent.isDirectory && !parent.mkdirs()) error("Cannot prepare shader directory")
                val matches = target.isFile && target.length() == source.size.toLong() &&
                    MessageDigest.isEqual(digest(target.readBytes()), digest(source))
                if (!matches) {
                    val partial = File(parent, ".${target.name}.tmp")
                    try {
                        partial.outputStream().use { it.write(source) }
                        if (!partial.renameTo(target)) error("Cannot replace $filename")
                    } finally {
                        partial.delete()
                    }
                }
            }
            File(directory, preset.path).absolutePath
        }.getOrNull()
        com.ambient.tv.modules.SystemModuleAvailability.reportProbe(com.ambient.tv.modules.SystemModule.SHADERS, external, result != null)
        return result
    }

    private fun digest(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)
}
