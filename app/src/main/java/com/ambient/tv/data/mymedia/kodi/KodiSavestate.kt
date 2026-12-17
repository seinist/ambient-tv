package com.ambient.tv.data.mymedia.kodi

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * A RetroPlayer savestate (`savestate.fbs`, file identifier `SAV_`, schema 1, 3 and 6 share field
 * ids 0–10). Read by hand from the FlatBuffers wire format, so no generated code is needed
 * (reference part C §1.3–1.5). [memory] is the raw `retro_serialize()` output.
 */
data class KodiSavestate(
    val version: Int,
    /** 0 unknown, 1 auto, 2 manual. */
    val type: Int,
    val label: String?,
    val created: String?,
    val gameFileName: String?,
    val emulatorAddonId: String?,
    val emulatorVersion: String?,
    val memory: ByteArray,
    val caption: String?,
) {
    val auto: Boolean get() = type == 1

    override fun equals(other: Any?): Boolean = other is KodiSavestate && version == other.version && type == other.type &&
        label == other.label && created == other.created && gameFileName == other.gameFileName && emulatorAddonId == other.emulatorAddonId &&
        memory.contentEquals(other.memory)
    override fun hashCode(): Int = (created.hashCode() * 31 + gameFileName.hashCode()) * 31 + memory.size
}

object KodiSavestateReader {
    const val MAX_MEMORY = 64 * 1024 * 1024

    /** True for a FlatBuffers savestate (a Kodi 18/19 `<rom>.sav` next to the ROM can also be SRAM). */
    fun isSavestate(bytes: ByteArray): Boolean =
        bytes.size >= 8 && bytes[4] == 'S'.code.toByte() && bytes[5] == 'A'.code.toByte() && bytes[6] == 'V'.code.toByte() && bytes[7] == '_'.code.toByte()

    /** Null for anything that is not a complete, uncompressed savestate. */
    fun read(bytes: ByteArray): KodiSavestate? = runCatching { parse(bytes) }.getOrNull()

    private fun parse(bytes: ByteArray): KodiSavestate? {
        if (!isSavestate(bytes)) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val size = bytes.size
        fun u32(at: Int): Long { check(at in 0..size - 4); return buffer.getInt(at).toLong() and 0xffffffffL }
        fun u16(at: Int): Int { check(at in 0..size - 2); return buffer.getShort(at).toInt() and 0xffff }
        fun u8(at: Int): Int { check(at in 0 until size); return bytes[at].toInt() and 0xff }

        val table = u32(0).toInt()
        check(table in 8..size - 4)
        val vtable = table - buffer.getInt(table)
        check(vtable in 0..size - 4)
        val vtableLength = u16(vtable)
        check(vtableLength >= 4 && vtable + vtableLength <= size)
        fun field(id: Int): Int? {
            val slot = 4 + 2 * id
            if (slot + 2 > vtableLength) return null
            val offset = u16(vtable + slot)
            return if (offset == 0) null else table + offset
        }
        fun scalar8(id: Int): Int = field(id)?.let(::u8) ?: 0
        fun vector(id: Int): Pair<Int, Int>? {
            val at = field(id) ?: return null
            val target = at + u32(at).toInt()
            check(target in 0..size - 4)
            val length = u32(target)
            check(length <= size - target - 4L)
            return (target + 4) to length.toInt()
        }
        fun string(id: Int): String? = vector(id)?.let { (start, length) -> String(bytes, start, length, Charsets.UTF_8) }?.takeIf(String::isNotBlank)

        // Compressed blobs (schema 6, field 25) are not written by any Kodi version; skip them safely.
        if (scalar8(25) != 0) return null
        val (memoryStart, memoryLength) = vector(10) ?: return null
        if (memoryLength <= 0 || memoryLength > MAX_MEMORY) return null
        return KodiSavestate(
            version = scalar8(0), type = scalar8(1), label = string(3), created = string(4), gameFileName = string(5),
            emulatorAddonId = string(8), emulatorVersion = string(9), memory = bytes.copyOfRange(memoryStart, memoryStart + memoryLength),
            caption = string(11),
        )
    }

    /** Creation time: the `yyyyMMdd_HHmmss` file name (UTC) first, then the stored W3C or RFC 1123 date. */
    fun createdAt(fileName: String?, state: KodiSavestate): Long? {
        fileName?.substringBeforeLast('.')?.let { stem ->
            Regex("^(\\d{8}_\\d{6})$").find(stem)?.let { match ->
                runCatching {
                    java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC"); isLenient = false }
                        .parse(match.groupValues[1])?.time
                }.getOrNull()?.let { return it }
            }
        }
        val created = state.created ?: return null
        return runCatching { java.time.Instant.parse(created).toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.ZonedDateTime.parse(created, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
    }
}

/**
 * Kodi game add-on (`game.libretro.<x>`) to the libretro core Ambient uses (reference part C §5 and
 * the appendix with all 174 add-ons). Only names that differ are listed; every other add-on carries
 * its core's library name. [equivalents] maps a core to the Ambient build of the same emulator.
 */
object KodiGameClientMap {
    private val RENAMED = mapOf(
        "beetle-bsnes" to "mednafen_snes", "beetle-cygne" to "mednafen_wswan", "beetle-gba" to "mednafen_gba",
        "beetle-lynx" to "mednafen_lynx", "beetle-ngp" to "mednafen_ngp", "beetle-pce" to "mednafen_pce",
        "beetle-pce-fast" to "mednafen_pce_fast", "beetle-pcfx" to "mednafen_pcfx", "beetle-psx" to "mednafen_psx",
        "beetle-psx-hw" to "mednafen_psx_hw", "beetle-saturn" to "mednafen_saturn", "beetle-supergrafx" to "mednafen_supergrafx",
        "beetle-vb" to "mednafen_vb", "beetle-wswan" to "mednafen_wswan",
        "bsnes2014-accuracy" to "bsnes2014_accuracy", "bsnes2014-balanced" to "bsnes2014_balanced", "bsnes2014-performance" to "bsnes2014_performance",
        "bsnes-hd" to "bsnes_hd_beta", "bsnes-mercury-accuracy" to "bsnes_mercury_accuracy",
        "bsnes-mercury-balanced" to "bsnes_mercury_balanced", "bsnes-mercury-performance" to "bsnes_mercury_performance",
        "dosbox-core" to "dosbox_core", "dosbox-pure" to "dosbox_pure", "ep128emu" to "ep128emu_core",
        "fbalpha2012-cps1" to "fbalpha2012_cps1", "fbalpha2012-cps2" to "fbalpha2012_cps2", "fbalpha2012-cps3" to "fbalpha2012_cps3",
        "fbalpha2012-neogeo" to "fbalpha2012_neogeo", "galaxy" to "galaksija", "genplus" to "genesis_plus_gx",
        "genplus-wide" to "genesis_plus_gx_wide", "lrps2" to "pcsx2", "mame2014" to "mame2015", "meowpc98" to "nekop2",
        "mupen64plus" to "mupen64plus_next", "mupen64plus-nx" to "mupen64plus_next", "nx" to "nxengine",
        "parallext" to "parallel_n64", "pcsx-rearmed" to "pcsx_rearmed", "reicast" to "flycast", "smsplus-gx" to "smsplus",
        "supafaust" to "mednafen_supafaust", "uae2021" to "puae2021", "uae" to "puae", "vba-next" to "vba_next",
        "vice" to "vice_x64", "vram-test" to "testsw_vram", "xmil" to "x1",
    )

    /**
     * Ambient builds of the same emulator: their states are expected to load; the core decides,
     * and a state it rejects stays a harmless entry (reference part C, "Unverified").
     */
    private val EQUIVALENTS = mapOf(
        "mupen64plus_next" to "mupen64plus_next_gles3",
        "mednafen_psx" to "mednafen_psx_hw",
    )

    /** libretro core library of a Kodi add-on id ("game.libretro.genplus" → "genesis_plus_gx"). */
    fun libretroCore(addonId: String): String? {
        val suffix = addonId.trim().lowercase(Locale.ROOT).removePrefix("game.libretro.").takeIf { it.isNotEmpty() && it != addonId.trim().lowercase(Locale.ROOT) }
            ?: return null
        return RENAMED[suffix] ?: suffix.replace('-', '_')
    }

    /** The Ambient core id for a Kodi add-on, or null when Ambient has no build of that emulator. */
    fun ambientCore(addonId: String, available: Set<String>): String? {
        val core = libretroCore(addonId) ?: return null
        return core.takeIf { it in available } ?: EQUIVALENTS[core]?.takeIf { it in available }
    }

    /** Kodi 22 game folder key: the last three path components (reference part C §1.1). */
    fun folderKey(path: String): String {
        val parts = path.replace('\\', '/').split('/').filter(String::isNotEmpty).toMutableList()
        // A SAF document id ("1234-ABCD:roms") or a drive letter is not part of the key.
        if (parts.isNotEmpty() && ':' in parts[0]) parts[0] = parts[0].substringAfter(':')
        return parts.filter(String::isNotEmpty).takeLast(3).joinToString("/")
    }

    /** Kodi 22 game folder name `<file name>_<crc32>` for [path]. */
    fun folderName(path: String): String {
        val name = path.replace('\\', '/').substringAfterLast('/')
        return name + "_" + KodiCrc.hex(KodiCrc.compute(folderKey(path).toByteArray(Charsets.UTF_8)))
    }
}
