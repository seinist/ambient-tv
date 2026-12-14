package com.ambient.tv.data.l10n

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.util.TypedValue
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/**
 * Resources that answer string, plural and array lookups from a [LanguagePack] and everything
 * else (and every untranslated text) from the APK. getString/getQuantityString, Compose
 * stringResource/pluralStringResource and Context.getString all end in the overridden methods.
 * Texts the system reads straight from the APK (launcher label, search hints) stay English.
 */
@Suppress("DEPRECATION")
internal class LanguagePackResources(
    val base: Resources,
    val pack: LanguagePack,
) : Resources(base.assets, base.displayMetrics, base.configuration) {
    private val locale: Locale = Locale.forLanguageTag(pack.tag)
    private val pluralRules by lazy { android.icu.text.PluralRules.forLocale(locale) }
    private val cache = ConcurrentHashMap<Int, Any>()
    private var syncedFrom = Configuration(base.configuration)
    // Overridden getters must not run before the fields above exist.
    private var ready = false
    init { ready = true }

    /**
     * Follows the APK Resources this overlay shares its AssetManager with. The framework updates
     * only those on a handled configuration change (display mode, density, rotation), and an
     * Activity keeps the Resources it got first, so every configuration-dependent read syncs.
     */
    fun sync() {
        if (!ready) return
        val current = base.configuration
        if (current == syncedFrom) return
        synchronized(this) {
            if (current == syncedFrom) return
            // Marked first: a read during the update must not start another one.
            syncedFrom = Configuration(current)
            super.updateConfiguration(current, base.displayMetrics)
        }
    }

    override fun getConfiguration(): Configuration { sync(); return super.getConfiguration() }
    override fun getDisplayMetrics(): android.util.DisplayMetrics { sync(); return super.getDisplayMetrics() }
    override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) { sync(); super.getValue(id, outValue, resolveRefs) }
    override fun getDimension(id: Int): Float { sync(); return super.getDimension(id) }
    override fun getDimensionPixelSize(id: Int): Int { sync(); return super.getDimensionPixelSize(id) }
    override fun getDimensionPixelOffset(id: Int): Int { sync(); return super.getDimensionPixelOffset(id) }
    override fun getDrawable(id: Int, theme: Resources.Theme?): android.graphics.drawable.Drawable { sync(); return super.getDrawable(id, theme) }
    override fun getDrawableForDensity(id: Int, density: Int, theme: Resources.Theme?): android.graphics.drawable.Drawable? {
        sync(); return super.getDrawableForDensity(id, density, theme)
    }

    /** Translation (String, plural map or array) for [id], or [MISSING]; cached per id. */
    private fun entry(id: Int): Any {
        cache[id]?.let { return it }
        val value: Any = runCatching {
            if (id ushr 24 != APP_PACKAGE_ID) return@runCatching null
            val name = base.getResourceEntryName(id)
            when (base.getResourceTypeName(id)) {
                "string" -> pack.strings[name] ?: alias(id)
                "plurals" -> pack.plurals[name]
                "array" -> pack.arrays[name]?.toTypedArray()
                else -> null
            }
        }.getOrNull() ?: MISSING
        cache[id] = value
        return value
    }

    /** `<string name="a">@string/b</string>` shows the translation of b. */
    private fun alias(id: Int): String? {
        val value = TypedValue()
        base.getValue(id, value, false)
        if (value.type != TypedValue.TYPE_REFERENCE || value.data == id) return null
        return entry(value.data) as? String
    }

    override fun getText(id: Int): CharSequence = entry(id) as? String ?: super.getText(id)

    override fun getText(id: Int, def: CharSequence?): CharSequence? = entry(id) as? String ?: super.getText(id, def)

    override fun getQuantityText(id: Int, quantity: Int): CharSequence {
        @Suppress("UNCHECKED_CAST")
        val items = entry(id) as? Map<String, String> ?: return super.getQuantityText(id, quantity)
        val keyword = runCatching { pluralRules.select(quantity.toDouble()) }.getOrDefault("other")
        return items[keyword] ?: items["other"] ?: super.getQuantityText(id, quantity)
    }

    override fun getTextArray(id: Int): Array<CharSequence> {
        @Suppress("UNCHECKED_CAST")
        val items = entry(id) as? Array<String> ?: return super.getTextArray(id)
        return Array(items.size) { items[it] }
    }

    override fun getStringArray(id: Int): Array<String> {
        @Suppress("UNCHECKED_CAST")
        val items = entry(id) as? Array<String> ?: return super.getStringArray(id)
        return items.copyOf()
    }

    companion object {
        private const val APP_PACKAGE_ID = 0x7f
        private val MISSING = Any()

        /**
         * Lookups go by resource name. A build that obfuscates resource names could not match
         * them, so the overlay switches itself off there instead of showing wrong texts.
         */
        fun namesReadable(resources: Resources): Boolean = runCatching {
            resources.getResourceEntryName(com.ambient.tv.R.string.settings_ui_language) == "settings_ui_language"
        }.getOrDefault(false)
    }
}

/** Holds the language pack of one context and the overlay built on its APK Resources. */
class LanguagePackOverlay(pack: LanguagePack? = null) {
    @Volatile private var pack: LanguagePack? = pack
    @Volatile private var overlay: LanguagePackResources? = null

    val languageTag: String? get() = pack?.tag

    fun setPack(value: LanguagePack?) {
        pack = value
        overlay = null
    }

    /** [base] itself without a pack; nothing changes for German and English. */
    fun resources(base: Resources): Resources {
        val pack = pack ?: return base
        val current = overlay
        if (current != null && current.base === base && current.pack === pack) {
            current.sync()
            return current
        }
        return synchronized(this) {
            overlay?.takeIf { it.base === base && it.pack === pack }?.also { it.sync() }
                ?: if (LanguagePackResources.namesReadable(base)) LanguagePackResources(base, pack).also { overlay = it }
                else {
                    Timber.w("Resource names are obfuscated; language pack %s disabled", pack.tag)
                    this.pack = null
                    base
                }
        }
    }
}

/** A context whose Resources follow a [LanguagePackOverlay]: the Application, or [LanguagePackContext]. */
interface LanguagePackHost {
    val languagePackOverlay: LanguagePackOverlay
    /** The APK Resources below a possible overlay. */
    val baseResources: Resources

    companion object {
        fun find(context: Context): LanguagePackHost? {
            var current: Context? = context
            repeat(16) {
                when (val node = current) {
                    is LanguagePackHost -> return node
                    is ContextWrapper -> current = node.baseContext
                    else -> return null
                }
            }
            return null
        }
    }
}

/**
 * Base context of Activities and Services. The Application must keep the ContextImpl the
 * framework gave it (manifest receivers cast it), so it overrides getResources itself.
 */
class LanguagePackContext(base: Context, pack: LanguagePack?) : ContextWrapper(base), LanguagePackHost {
    override val languagePackOverlay = LanguagePackOverlay(pack)
    override val baseResources: Resources get() = super.getResources()
    override fun getResources(): Resources = languagePackOverlay.resources(super.getResources())
}
