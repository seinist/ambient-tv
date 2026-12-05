package com.ambient.tv.data.telegram

import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.modules.SystemModuleHost
import java.io.File
import org.monogram.mtproto.MtprotoNativeLoader

/**
 * Decides where libmonogram_mtproto.so is loaded from (hook added by
 * scripts/patch_monogram_leave.py): a verified, downloaded engine package if one is selected,
 * otherwise the library in the APK. Monogram opens the library twice, through its generated
 * binding and through System.loadLibrary; this runs before either and is safe to run repeatedly.
 */
internal object TelegramEngineLoader {
    private const val LIBRARY = "libmonogram_mtproto.so"
    // The generated binding reads this property for the library to open.
    private const val BINDING_OVERRIDE = "uniffi.component.monogram_mtproto.libraryOverride"
    private var outcome: Result<Unit>? = null

    /**
     * Only when a package can be involved; a build that embeds the library and never
     * downloaded anything registers nothing, so Monogram loads exactly as before.
     */
    fun install() {
        val engine = SystemModule.MONOGRAM
        if (!SystemModuleAvailability.external(engine) && !SystemModuleHost.hasPackageStorage) return
        MtprotoNativeLoader.hostLibraryLoader = Runnable { synchronized(this) { (outcome ?: load().also { outcome = it }).getOrThrow() } }
    }

    private fun load(): Result<Unit> {
        val engine = SystemModule.MONOGRAM
        var external = false
        return runCatching<Unit> {
            val loaded = SystemModuleHost.loadSelected(engine)
            external = loaded != null
            if (loaded != null) {
                val library = File(checkNotNull(loaded.nativeDirectory) { "Monogram package has no libraries" }, LIBRARY)
                System.setProperty(BINDING_OVERRIDE, library.absolutePath)
            } else System.loadLibrary("monogram_mtproto")
        }.also { result ->
            if (external || result.exceptionOrNull() !is UnsatisfiedLinkError)
                SystemModuleAvailability.reportProbe(engine, external = true, success = result.isSuccess)
            else SystemModuleAvailability.reportBundledProbe(engine, result.isSuccess)
        }.recoverCatching { error ->
            // The binding treats any failure as "library missing" and uses its stub.
            throw if (error is UnsatisfiedLinkError) error
            else UnsatisfiedLinkError("Telegram engine package unavailable: ${error.javaClass.simpleName}")
        }
    }
}
