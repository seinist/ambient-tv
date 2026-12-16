package com.ambient.tv.x

import com.ambient.tv.data.local.AppPreferences
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** One locally subscribed X account (kept in the app, never sent to X). */
@Serializable
data class XSubscription(
    val id: String,
    val screenName: String,
    val name: String,
    val avatarUrl: String? = null,
    val addedAtMs: Long = 0L,
) {
    fun toUser() = XUser(id, screenName, name, avatarUrl)
}

/**
 * Local subscriptions to X accounts, like SmartTube's subscriptions without a Google account:
 * Subscribe on a post page, an account page or in the player only adds the account here. Nothing
 * changes on X; the "Subscriptions" section reads the subscribed accounts' media.
 */
@Singleton
class XSubscriptionStore @Inject constructor(private val preferences: AppPreferences) {
    private val state = MutableStateFlow(decode(preferences.xSubscriptionsJson))
    /** Newest subscription first. */
    val subscriptions: StateFlow<List<XSubscription>> = state.asStateFlow()
    @Volatile private var storedRaw = preferences.xSubscriptionsJson

    init {
        // A restored settings backup writes the preference directly: follow it.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default).launch {
            preferences.changes().collect { reload() }
        }
    }

    fun isSubscribed(userId: String): Boolean = state.value.any { it.id == userId }

    /** Subscribes or unsubscribes [user]; returns whether it is subscribed afterwards. */
    @Synchronized fun toggle(user: XUser, nowMs: Long = System.currentTimeMillis()): Boolean {
        val current = state.value
        val subscribed = current.none { it.id == user.id }
        val next = if (subscribed) {
            listOf(XSubscription(user.id, user.screenName, user.name, user.avatarUrl, nowMs)) + current
        } else current.filterNot { it.id == user.id }
        write(next)
        return subscribed
    }

    /** A restored backup or another change of the stored list. */
    @Synchronized fun reload() {
        val raw = preferences.xSubscriptionsJson
        if (raw == storedRaw) return
        storedRaw = raw
        state.value = decode(raw)
    }

    private fun write(list: List<XSubscription>) {
        val raw = encode(list)
        storedRaw = raw
        state.value = list
        preferences.xSubscriptionsJson = raw
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(XSubscription.serializer())

        fun encode(list: List<XSubscription>): String = if (list.isEmpty()) "" else json.encodeToString(serializer, list)

        fun decode(raw: String?): List<XSubscription> =
            raw?.takeIf { it.isNotBlank() }?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }
                ?.filter { it.id.isNotBlank() && it.screenName.isNotBlank() }?.distinctBy { it.id }.orEmpty()
    }
}
