package com.ambient.tv.games

import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.modules.SystemModuleHost
import com.swordfish.libretrodroid.AmbientNativeLoader

/**
 * The game engine (liblibretrodroid.so) that runs every libretro core.
 *
 * [present] is the one question every screen asks before it shows anything of games: RomM, the
 * local game library, the game settings pages. Always true in the Full build. In a Modular build
 * without the engine it is false and games do not appear anywhere except under "Add system".
 */
object GameEngine {
    private val engine = SystemModule.LIBRETRODROID

    val present: Boolean
        get() = SystemModuleAvailability.present(engine)

    /**
     * Registers where the library is loaded from when LibretroDroid initializes
     * (scripts/patches/libretrodroid/1002): a verified, downloaded engine package if one is
     * selected, otherwise the library in the APK exactly as before. Loads nothing by itself.
     */
    fun install() {
        AmbientNativeLoader.loader = Runnable {
            var external = false
            try {
                external = SystemModuleHost.loadSelected(engine) != null
                if (!external) System.loadLibrary("libretrodroid")
            } catch (e: UnsatisfiedLinkError) {
                report(external, false)
                throw e
            } catch (e: Exception) {
                // A selected package that fails verification or activation is not replaced by the
                // embedded library in this process: part of its native code may already have run.
                report(true, false)
                throw UnsatisfiedLinkError("Game engine package unavailable: ${e.javaClass.simpleName}")
            }
            report(external, true)
        }
    }

    private fun report(external: Boolean, success: Boolean) {
        if (external) SystemModuleAvailability.reportProbe(engine, external = true, success = success)
        else SystemModuleAvailability.reportBundledProbe(engine, success)
    }
}
