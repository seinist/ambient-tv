package com.ambient.tv.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build

/** How far a device feature can be used. LIMITED: works, but "Automatisch" avoids it. */
enum class CapabilityLevel { SUPPORTED, LIMITED, UNSUPPORTED }

/** One hardware video decoder family as the device declares it. */
data class DecoderCapability(
    val codec: String,
    val hardware: Boolean,
    val uhd: Boolean,
    val uhd60: Boolean,
    val tenBit: Boolean,
)

/**
 * Facts about this device that do not change while it runs: the GPU APIs, hardware decoders,
 * display and CPU architecture. The audio output is deliberately not part of it: what a
 * soundbar or receiver accepts changes when it is switched on, so audio stays a live check
 * per playback, plus failures remembered per output signature
 * ([com.ambient.tv.ui.player.AudioOutputFailureMemory]).
 */
data class DeviceCapabilityProfile(
    val fingerprint: String,
    val abis: List<String>,
    val abi64: Boolean,
    /** GLES version as major * 10 + minor (32 = 3.2). */
    val glEs: Int,
    /** VK_MAKE_API_VERSION from FEATURE_VULKAN_HARDWARE_VERSION; 0 = no Vulkan. */
    val vulkanApi: Int,
    val vulkanLevel: Int,
    val decoders: List<DecoderCapability>,
    val dolbyVisionDecoder: Boolean,
    val hdrTypes: List<Int>,
    val maxRefreshHz: Float,
) {
    val vulkanMajor: Int get() = vulkanApi ushr 22 and 0x7f
    val vulkanMinor: Int get() = vulkanApi ushr 12 and 0x3ff

    /** Cores and the frontend's Vulkan presentation need Vulkan 1.1. */
    val gameVulkan: CapabilityLevel get() = when {
        vulkanApi == 0 -> CapabilityLevel.UNSUPPORTED
        vulkanMajor > 1 || vulkanMinor >= 1 -> CapabilityLevel.SUPPORTED
        else -> CapabilityLevel.UNSUPPORTED
    }

    /** GLES 3.0 is the floor for hardware cores; 3.1 (compute) and 3.2 widen what runs. */
    val gameGles: CapabilityLevel get() = when {
        glEs >= 31 -> CapabilityLevel.SUPPORTED
        glEs >= 30 -> CapabilityLevel.LIMITED
        else -> CapabilityLevel.UNSUPPORTED
    }

    fun decoder(codec: String): DecoderCapability? = decoders.firstOrNull { it.codec == codec }

    /** One line for the diagnostic log. */
    fun logLine(): String = "Device profile abi=${abis.joinToString(",")} gles=${glEs / 10}.${glEs % 10} " +
        "vulkan=${if (vulkanApi == 0) "none" else "$vulkanMajor.$vulkanMinor"} level=$vulkanLevel " +
        decoders.joinToString(" ") { d ->
            "${d.codec}=" + (if (!d.hardware) "sw" else listOfNotNull("hw",
                "4k".takeIf { d.uhd }, "4k60".takeIf { d.uhd60 }, "10bit".takeIf { d.tenBit }).joinToString("+"))
        } + " dv=$dolbyVisionDecoder hdr=${hdrTypes.joinToString(",")} refresh=${"%.0f".format(maxRefreshHz)}"
}

/** Codec families the player cares about and the 10-bit profile that matters for each. */
internal val PROFILE_CODECS = listOf(
    Triple("h264", "video/avc", null),
    Triple("hevc", "video/hevc", MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10),
    Triple("vp9", "video/x-vnd.on2.vp9", MediaCodecInfo.CodecProfileLevel.VP9Profile2),
    Triple("av1", "video/av01", MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10),
)

object DeviceCapabilities {
    @Volatile private var cached: DeviceCapabilityProfile? = null
    @Volatile private var vulkanApi: Int? = null

    /** Cheap (PackageManager only): usable on the main thread, e.g. for game panels. */
    fun vulkanApi(context: Context): Int = vulkanApi ?: run {
        val pm = context.applicationContext.packageManager
        val value = runCatching {
            pm.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version ?: 0
        }.getOrDefault(0)
        vulkanApi = value
        value
    }

    /** Vulkan for games (core renderer and native presentation): Vulkan 1.1 or newer. */
    fun gameVulkan(context: Context): Boolean {
        val api = vulkanApi(context)
        return api != 0 && ((api ushr 22 and 0x7f) > 1 || (api ushr 12 and 0x3ff) >= 1)
    }

    /** Measured once per process (MediaCodecList takes some milliseconds); call off the main thread. */
    fun profile(context: Context): DeviceCapabilityProfile = cached ?: synchronized(this) {
        cached ?: measure(context.applicationContext).also { profile ->
            cached = profile
            val prefs = context.applicationContext.getSharedPreferences("device_profile", Context.MODE_PRIVATE)
            val changed = prefs.getString("fingerprint", null) != profile.fingerprint
            if (changed) prefs.edit().putString("fingerprint", profile.fingerprint).apply()
            DiagnosticLog.info("device", profile.logLine() + if (changed) " (new device, firmware or app version)" else "")
        }
    }

    /** Forget the measurement (Einstellungen › "Erneut prüfen"). */
    fun invalidate() {
        cached = null
        vulkanApi = null
    }

    private fun measure(context: Context): DeviceCapabilityProfile {
        val pm = context.packageManager
        val glEs = runCatching {
            val info = (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo
            val v = info.reqGlEsVersion
            (v ushr 16) * 10 + (v and 0xffff)
        }.getOrDefault(0)
        val level = runCatching {
            pm.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL }?.version ?: 0
        }.getOrDefault(0)
        val codecs = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filterNot { it.isEncoder } }
            .getOrDefault(emptyList())
        val decoders = PROFILE_CODECS.map { (name, mime, tenBitProfile) ->
            val matching = codecs.filter { info -> info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
            val hardware = matching.filter { it.isHardwareAccelerated }
            val caps = hardware.mapNotNull { runCatching { it.getCapabilitiesForType(mime) }.getOrNull() }
            DecoderCapability(
                codec = name,
                hardware = hardware.isNotEmpty(),
                uhd = caps.any { c -> runCatching { c.videoCapabilities?.isSizeSupported(3840, 2160) == true }.getOrDefault(false) },
                uhd60 = caps.any { c -> runCatching { c.videoCapabilities?.areSizeAndRateSupported(3840, 2160, 60.0) == true }.getOrDefault(false) },
                tenBit = tenBitProfile != null && caps.any { c -> c.profileLevels.any { it.profile == tenBitProfile } },
            )
        }
        val dolbyVision = codecs.any { info -> info.isHardwareAccelerated &&
            info.supportedTypes.any { it.equals("video/dolby-vision", ignoreCase = true) } }
        val display = runCatching {
            (context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager)
                .getDisplay(android.view.Display.DEFAULT_DISPLAY)
        }.getOrNull()
        @Suppress("DEPRECATION")
        val hdrTypes = runCatching { display?.hdrCapabilities?.supportedHdrTypes?.toList() }.getOrNull().orEmpty()
        val refresh = runCatching { display?.supportedModes?.maxOfOrNull { it.refreshRate } }.getOrNull() ?: 0f
        return DeviceCapabilityProfile(
            fingerprint = Build.FINGERPRINT + "|" + com.ambient.tv.BuildConfig.VERSION_CODE,
            abis = Build.SUPPORTED_ABIS.toList(),
            abi64 = Build.SUPPORTED_64_BIT_ABIS.isNotEmpty(),
            glEs = glEs,
            vulkanApi = vulkanApi(context),
            vulkanLevel = level,
            decoders = decoders,
            dolbyVisionDecoder = dolbyVision,
            hdrTypes = hdrTypes,
            maxRefreshHz = refresh,
        )
    }
}
