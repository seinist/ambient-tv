package com.ambient.tv.data.l10n

import android.content.Context
import com.ambient.tv.data.local.LanguagePreferences
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Installed language packs in the app's private storage (files/language-packs):
 * `<tag>.json` the verified pack, `<tag>.meta` origin and version, `<tag>.cache` the pack
 * compiled for the current app texts. Synchronous and without DI: the Application and every
 * Activity load their pack while attaching their base context.
 */
object LanguagePackStore {
    const val ORIGIN_GITHUB = "github"
    const val ORIGIN_FILE = "file"

    /** UI languages delivered as packs: everything selectable except German and English. */
    val PACK_TAGS: List<String> = LanguagePreferences.UI_LANGUAGE_TAGS - LanguagePreferences.BUILTIN_UI_LANGUAGE_TAGS.toSet()

    fun isPackLanguage(tag: String?): Boolean = tag != null && tag in PACK_TAGS

    data class Installed(
        val tag: String,
        val catalog: String,
        val appVersion: String,
        val origin: String,
        /** Built from exactly this app version's texts; otherwise changed texts show in English. */
        val current: Boolean,
    )

    data class InstallResult(val tag: String, val entries: Int, val outdated: Int, val current: Boolean)

    private val lock = Any()
    private val loaded = HashMap<String, LanguagePack>()
    private var index: LanguageSourceIndex? = null
    private var indexCatalog: String? = null
    private val mutableRevision = MutableStateFlow(0)
    /** Changes whenever a pack is installed or removed. */
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    private fun dir(context: Context) = File(context.filesDir, "language-packs")
    private fun file(context: Context, tag: String, suffix: String) = File(dir(context), "$tag.$suffix")

    /** Catalog of the texts in this APK (first line of the source index only). */
    fun indexCatalog(context: Context): String = synchronized(lock) {
        indexCatalog ?: context.assets.open(LanguageSourceIndex.ASSET).bufferedReader().use { reader ->
            LanguageSourceIndex.catalog(reader.readLine().orEmpty())
        }.also { indexCatalog = it }
    }

    private fun sourceIndex(context: Context): LanguageSourceIndex = synchronized(lock) {
        index ?: context.assets.open(LanguageSourceIndex.ASSET).use { input ->
            LanguageSourceIndex.parse(input.readBytes().decodeToString())
        }.also { index = it; indexCatalog = it.catalog }
    }

    fun isInstalled(context: Context, tag: String): Boolean = isPackLanguage(tag) && file(context, tag, "json").isFile

    /** True when [tag] has text: built in, or its pack is installed. */
    fun hasText(context: Context, tag: String?): Boolean =
        tag != null && (tag in LanguagePreferences.BUILTIN_UI_LANGUAGE_TAGS || isInstalled(context, tag))

    fun installed(context: Context): List<Installed> {
        val catalog = runCatching { indexCatalog(context) }.getOrNull()
        return PACK_TAGS.mapNotNull { tag -> meta(context, tag)?.let { it.copy(current = it.catalog == catalog) } }
    }

    fun installed(context: Context, tag: String): Installed? = installed(context).firstOrNull { it.tag == tag }

    private fun meta(context: Context, tag: String): Installed? {
        if (!isInstalled(context, tag)) return null
        val lines = runCatching { file(context, tag, "meta").readLines() }.getOrNull() ?: return null
        if (lines.size < 3) return null
        return Installed(tag, lines[1], lines[2], lines[0], current = false)
    }

    /**
     * The pack for [tag], compiled for the texts of this APK; null when none is installed or it
     * cannot be read. Never throws: it runs while the Application and Activities attach.
     */
    fun load(context: Context, tag: String): LanguagePack? {
        if (!isPackLanguage(tag)) return null
        return synchronized(lock) {
            loaded[tag]?.let { return@synchronized it }
            runCatching { loadLocked(context, tag) }
                .onFailure { Timber.w(it, "Language pack %s unreadable", tag) }
                .getOrNull()
                ?.also { loaded[tag] = it }
        }
    }

    private fun loadLocked(context: Context, tag: String): LanguagePack? {
        val payload = file(context, tag, "json")
        if (!payload.isFile) return null
        val catalog = indexCatalog(context)
        val cache = file(context, tag, "cache")
        if (cache.isFile) {
            runCatching {
                DataInputStream(BufferedInputStream(cache.inputStream(), 64 * 1024)).use { LanguagePack.read(it, catalog) }
            }.getOrNull()?.takeIf { it.tag == tag }?.let { return it }
        }
        // First start after install or after an app update with changed texts: compile once.
        val pack = LanguagePack.fromPayload(payload.readBytes(), sourceIndex(context))
        if (pack.tag != tag) throw IOException("Language pack $tag holds ${pack.tag}")
        writeCache(cache, pack, catalog)
        return pack
    }

    private fun writeCache(cache: File, pack: LanguagePack, catalog: String) {
        val temp = File(cache.parentFile, cache.name + ".tmp")
        runCatching {
            DataOutputStream(BufferedOutputStream(temp.outputStream(), 64 * 1024)).use { LanguagePack.write(pack, catalog, it) }
            if (!temp.renameTo(cache)) throw IOException("Cannot store language cache")
        }.onFailure { temp.delete(); Timber.w(it, "Language cache not written") }
    }

    /**
     * Verifies [archive] against the app's signing certificate and installs it. [expectedTag]
     * guards downloads; a pack picked from a file installs whichever language it contains.
     */
    fun install(context: Context, archive: ByteArray, origin: String, expectedTag: String? = null): InstallResult =
        install(context, archive, origin, expectedTag, LanguagePackSignature.forApp(context))

    internal fun install(
        context: Context, archive: ByteArray, origin: String, expectedTag: String?, signature: LanguagePackSignature,
    ): InstallResult {
        val content = LanguagePackArchive.read(archive)
        if (!signature.verify(content.payload, content.signature))
            throw InvalidLanguagePack("Language pack is not signed by this app's publisher")
        val header = LanguagePack.header(content.payload)
        if (!isPackLanguage(header.tag)) throw InvalidLanguagePack("Unknown language pack ${header.tag.take(20)}")
        if (expectedTag != null && header.tag != expectedTag) throw IOException("Language pack holds ${header.tag}, not $expectedTag")
        val pack = LanguagePack.fromPayload(content.payload, sourceIndex(context))
        synchronized(lock) {
            dir(context).mkdirs()
            val tag = header.tag
            writeAtomically(file(context, tag, "json"), content.payload)
            writeAtomically(file(context, tag, "meta"),
                listOf(origin, header.catalog, header.appVersion).joinToString("\n").toByteArray())
            file(context, tag, "cache").delete()
            writeCache(file(context, tag, "cache"), pack, indexCatalog(context))
            loaded[tag] = pack
        }
        mutableRevision.value++
        return InstallResult(header.tag, pack.entries, pack.outdated, header.catalog == indexCatalog(context))
    }

    fun remove(context: Context, tag: String) {
        if (!isPackLanguage(tag)) return
        synchronized(lock) {
            listOf("json", "meta", "cache").forEach { file(context, tag, it).delete() }
            loaded.remove(tag)
        }
        mutableRevision.value++
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) { temp.delete(); throw IOException("Cannot store language pack") }
    }
}
