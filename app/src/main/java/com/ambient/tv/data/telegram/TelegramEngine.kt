package com.ambient.tv.data.telegram

import com.ambient.tv.BuildConfig
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability

/**
 * The Telegram (Monogram MTProto) engine, libmonogram_mtproto.so.
 *
 * [available] is the question every screen asks instead of the build flag: the Monogram code is
 * compiled in and its engine is on this installation. Equal to BuildConfig.MONOGRAM_NATIVE in
 * the Full build. In a Modular build without the engine nothing of Telegram is shown.
 */
object TelegramEngine {
    val available: Boolean
        get() = BuildConfig.MONOGRAM_NATIVE && SystemModuleAvailability.present(SystemModule.MONOGRAM)
}
