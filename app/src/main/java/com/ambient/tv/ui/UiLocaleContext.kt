package com.ambient.tv.ui

import android.content.Context
import android.os.LocaleList
import com.ambient.tv.data.l10n.LanguagePack
import com.ambient.tv.data.l10n.LanguagePackContext
import com.ambient.tv.data.l10n.LanguagePackHost
import com.ambient.tv.data.l10n.LanguagePackStore
import com.ambient.tv.data.local.LanguagePreferences
import java.util.Locale

/**
 * Applies only the app UI locale. Metadata/audio Auto continue to use Resources.getSystem().
 * German and English come from the APK; every other UI language from its installed language
 * pack ([LanguagePackContext]). Without the pack Android shows the English default texts.
 */
object UiLocaleContext {
    private const val PREFS_NAME = "ambient_settings"
    private const val KEY_UI_LANGUAGE = "ui_language"

    fun uiLanguageKey(context: Context): String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_UI_LANGUAGE, LanguagePreferences.AUTO)
            ?: LanguagePreferences.AUTO

    /** UI language the app shows for [key] (Auto: the device language), null when unsupported. */
    fun effectiveTag(key: String, systemLocale: Locale): String? =
        LanguagePreferences.uiLanguageTag(if (key == LanguagePreferences.AUTO) systemLocale else localeOf(key))

    private fun localeOf(key: String): Locale = Locale.forLanguageTag(key.replace('_', '-'))

    private fun packFor(context: Context, tag: String?): LanguagePack? =
        tag?.takeIf(LanguagePackStore::isPackLanguage)?.let { LanguagePackStore.load(context, it) }

    /** A UI language has text when it is built into the APK or its pack is installed. */
    private fun hasText(tag: String?, pack: LanguagePack?): Boolean =
        tag != null && (!LanguagePackStore.isPackLanguage(tag) || pack != null)

    /**
     * Base context for Activities: UI locale plus the language pack overlay. Without a pack it is
     * the configured context itself; a language change recreates the Activity anyway.
     */
    fun wrap(base: Context): Context {
        val (configured, pack) = configure(base)
        return if (pack == null) configured else LanguagePackContext(configured, pack)
    }

    /**
     * Services keep their own base context (and with it the device locale, as before); only a
     * language pack for the UI language is laid over it, so their notifications show its texts.
     */
    fun wrapService(base: Context): Context {
        val tag = effectiveTag(uiLanguageKey(base), base.resources.configuration.locales[0])
        val pack = packFor(base, tag) ?: return base
        return LanguagePackContext(base, pack)
    }

    /**
     * Context with the UI locale and the pack for it. The Application attaches the context
     * itself and puts the pack into its own [LanguagePackHost.languagePackOverlay].
     */
    fun configure(base: Context): Pair<Context, LanguagePack?> {
        val key = uiLanguageKey(base)
        val system = base.resources.configuration.locales[0]
        val tag = effectiveTag(key, system)
        val pack = packFor(base, tag)
        val hasText = hasText(tag, pack)
        val configured = if (key == LanguagePreferences.AUTO) {
            // Auto keeps the device language, but a right-to-left system language without text
            // (no pack installed) falls back to English text, which must not be mirrored.
            if (layoutLocale(system, hasText) == system) base else {
                val config = android.content.res.Configuration(base.resources.configuration)
                config.setLayoutDirection(layoutLocale(system, hasText))
                base.createConfigurationContext(config)
            }
        } else {
            val locale = localeOf(key)
            val config = android.content.res.Configuration(base.resources.configuration)
            config.setLocale(locale)
            config.setLocales(LocaleList(locale))
            config.setLayoutDirection(layoutLocale(locale, hasText))
            base.createConfigurationContext(config)
        }
        return configured to pack
    }

    /**
     * Locale whose direction the layout follows: right to left only for a UI language the app
     * has text for (Arabic with its pack), never for one that would show English.
     */
    internal fun layoutLocale(locale: Locale, hasText: Boolean): Locale {
        val rtl = android.text.TextUtils.getLayoutDirectionFromLocale(locale) == android.view.View.LAYOUT_DIRECTION_RTL
        return if (!rtl || hasText) locale else Locale.ENGLISH
    }

    /** Keep Application-context strings in sync immediately; the Activity itself is recreated. */
    @Suppress("DEPRECATION")
    fun applyToResources(context: Context, languageKey: String) {
        val locale = if (languageKey == LanguagePreferences.AUTO) {
            android.content.res.Resources.getSystem().configuration.locales[0]
        } else {
            localeOf(languageKey)
        }
        val tag = LanguagePreferences.uiLanguageTag(locale)
        val pack = packFor(context, tag)
        val host = LanguagePackHost.find(context)
        val resources = host?.baseResources ?: context.resources
        val config = android.content.res.Configuration(resources.configuration)
        config.setLocale(locale)
        config.setLocales(LocaleList(locale))
        config.setLayoutDirection(layoutLocale(locale, hasText(tag, pack)))
        resources.updateConfiguration(config, resources.displayMetrics)
        host?.languagePackOverlay?.setPack(pack)
    }
}
