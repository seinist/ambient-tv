package com.ambient.tv.modules

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.ZoneOffset
import java.util.Locale

/**
 * The signed integer is a publication identity, not an Android versionCode.
 * New Full APKs and their module packages carry the same reserved UTC millisecond
 * stamp. Legacy channel run IDs have no trusted wall-clock interpretation.
 */
internal object SystemModuleVersion {
    private const val BASE = 8_000_000_000_000_000L
    private const val MIN_MS = 946_684_800_000L
    private const val MAX_MS = 253_402_300_799_999L

    fun stampMillis(version: Long): Long? = version.takeIf { it in BASE + MIN_MS..BASE + MAX_MS }?.minus(BASE)

    /** The old local builder signed Unix seconds; use the entire second conservatively. */
    private fun legacyLocalEnd(version: Long): Long? = version.takeIf { it in MIN_MS / 1000..MAX_MS / 1000 }
        ?.let { it * 1000 + 999 }

    fun latestPossibleBuildMillis(tag: String, version: Long): Long? = stampMillis(version)
        ?: if (SystemModuleChannel.isLocalTag(tag)) legacyLocalEnd(version) else null

    /** Only the signed new namespace can establish a channel build's chronological age. */
    fun newerThan(candidate: SystemModuleBuild, selection: SystemModuleSelection): Boolean {
        if (!SystemModuleChannel.isLocalTag(selection.tag)) return candidate.version > selection.build.version
        val next = stampMillis(candidate.version) ?: return false
        val installed = latestPossibleBuildMillis(selection.tag, selection.build.version) ?: return false
        return next > installed
    }

    fun newerThanBundled(tag: String, version: Long, bundledVersion: Long): Boolean {
        val bundled = stampMillis(bundledVersion) ?: return false
        // For a legacy local stamp, the START of the second must be newer.
        val selected = stampMillis(version) ?: if (SystemModuleChannel.isLocalTag(tag))
            legacyLocalEnd(version)?.minus(999) else null
        return selected != null && selected > bundled
    }

    fun display(version: Long): String = stampMillis(version)?.let {
        DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS 'UTC'", Locale.ROOT)
            .withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(it))
    } ?: version.toString()

    fun samePayload(first: SystemModuleBuild, second: SystemModuleBuild): Boolean =
        first == second.copy(version = first.version)

    /** A compatible, identical signed package is not an update merely because it was re-published. */
    fun shouldOffer(selection: SystemModuleSelection, candidate: SystemModuleBuild, fits: Boolean,
                    bundledVersion: Long?): Boolean {
        val current = selection.build
        if (current.module != candidate.module || samePayload(current, candidate)) return false
        if (bundledVersion != null && !newerThanBundled("modules-channel", candidate.version, bundledVersion)) return false
        // A local selection may only cross channels with proof of a later build, even
        // for repair. The explicit System libraries download action still works.
        if (SystemModuleChannel.isLocalTag(selection.tag)) return newerThan(candidate, selection)
        return newerThan(candidate, selection) || (!fits && candidate.version >= current.version)
    }
}

/** Snapshot of one exact installed pointer; no trust is inferred from this metadata. */
@Serializable
internal data class SystemModuleSelection(val id: String, val tag: String, val build: SystemModuleBuild)

/** A cached offer belongs to this specific APK installation and package, not just an ID/version. */
@Serializable
internal data class SystemModuleUpdateOffer(
    val hostIdentity: String,
    val selection: SystemModuleSelection,
    val candidate: SystemModuleBuild,
) {
    fun identity(): String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(Json.encodeToString(this).encodeToByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
}

