package com.ambient.tv.moonlight

import com.ambient.tv.BuildConfig
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability

/**
 * Experimental setup may exist without a compiled native streaming backend.
 *
 * Every screen asks these two questions instead of the build flags, so that a Modular build shows
 * nothing of Moonlight while its engine is absent. In the Full build both equal the build flags.
 */
object MoonlightFeature {
    private val engine = SystemModule.MOONLIGHT

    /** The streaming backend is compiled in and its engine is on this device. */
    val nativeAvailable: Boolean
        get() = BuildConfig.MOONLIGHT_NATIVE && SystemModuleAvailability.present(engine)

    /** Setup and settings are shown. A build that expects the engine as a download needs it present. */
    val setupAvailable: Boolean
        get() = if (SystemModuleAvailability.external(engine)) nativeAvailable else BuildConfig.MOONLIGHT_EXPERIMENTAL

    fun configured(preferences: AppPreferences): Boolean = nativeAvailable && preferences.hasMoonlightHosts
}
