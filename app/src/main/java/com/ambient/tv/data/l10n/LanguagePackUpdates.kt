package com.ambient.tv.data.l10n

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Once per app start: fetches the pack of the UI language in use when it is missing (first start
 * on a French device, a restored backup) and moves installed packs to this app version's texts.
 */
@Singleton
class LanguagePackUpdates @Inject constructor(
    @ApplicationContext private val context: Context,
    private val channel: LanguagePackChannel,
) {
    private val started = AtomicBoolean(false)

    /** True when the pack for [activeTag] was installed just now (the UI still shows English). */
    suspend fun onAppStart(activeTag: String?): Boolean {
        if (!channel.available || !started.compareAndSet(false, true)) return false
        var installedActive = false
        if (activeTag != null && LanguagePackStore.isPackLanguage(activeTag) && !LanguagePackStore.isInstalled(context, activeTag)) {
            installedActive = attempt("install $activeTag") { channel.install(activeTag); true } == true
        }
        for (pack in LanguagePackStore.installed(context)) {
            if (!pack.current) attempt("update ${pack.tag}") { channel.updateToCurrent(pack.tag) }
        }
        return installedActive
    }

    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? = try {
        block()
    } catch (error: CancellationException) {
        started.set(false)
        throw error
    } catch (error: Exception) {
        Timber.i(error, "Language pack %s failed", what)
        null
    }
}
