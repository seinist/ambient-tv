package com.ambient.tv.x

import android.content.SharedPreferences
import com.ambient.tv.data.local.EncryptedPrefs
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The x.com session cookies of the signed-in account, kept in the encrypted preferences. */
data class XSession(
    val authToken: String,
    val csrfToken: String,
    val userId: String?,
    val screenName: String?,
    val name: String?,
    val avatarUrl: String?,
) {
    val cookieHeader: String get() = buildString {
        append("auth_token=").append(authToken).append("; ct0=").append(csrfToken)
        userId?.let { append("; twid=u%3D").append(it) }
    }
}

@Singleton
class XAccountStore @Inject constructor(
    @EncryptedPrefs private val prefs: SharedPreferences,
) {
    private val state = MutableStateFlow(read())
    val session: StateFlow<XSession?> = state.asStateFlow()

    fun current(): XSession? = state.value

    fun save(session: XSession) {
        prefs.edit()
            .putString(KEY_AUTH, session.authToken)
            .putString(KEY_CSRF, session.csrfToken)
            .putString(KEY_USER_ID, session.userId)
            .putString(KEY_SCREEN_NAME, session.screenName)
            .putString(KEY_NAME, session.name)
            .putString(KEY_AVATAR, session.avatarUrl)
            .apply()
        state.value = session
    }

    fun clear() {
        prefs.edit().apply { KEYS.forEach(::remove) }.apply()
        state.value = null
    }

    private fun read(): XSession? {
        val auth = prefs.getString(KEY_AUTH, null)?.takeIf { it.isNotBlank() } ?: return null
        val csrf = prefs.getString(KEY_CSRF, null)?.takeIf { it.isNotBlank() } ?: return null
        return XSession(
            authToken = auth, csrfToken = csrf,
            userId = prefs.getString(KEY_USER_ID, null),
            screenName = prefs.getString(KEY_SCREEN_NAME, null),
            name = prefs.getString(KEY_NAME, null),
            avatarUrl = prefs.getString(KEY_AVATAR, null),
        )
    }

    private companion object {
        const val KEY_AUTH = "x_auth_token"
        const val KEY_CSRF = "x_ct0"
        const val KEY_USER_ID = "x_user_id"
        const val KEY_SCREEN_NAME = "x_screen_name"
        const val KEY_NAME = "x_name"
        const val KEY_AVATAR = "x_avatar"
        val KEYS = listOf(KEY_AUTH, KEY_CSRF, KEY_USER_ID, KEY_SCREEN_NAME, KEY_NAME, KEY_AVATAR)
    }
}
