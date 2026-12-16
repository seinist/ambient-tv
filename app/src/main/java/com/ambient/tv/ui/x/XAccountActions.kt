package com.ambient.tv.ui.x

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.notifyResult
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.x.XRepository
import com.ambient.tv.x.XSubscriptionStore
import com.ambient.tv.x.XUser
import com.ambient.tv.x.parseXClipKey
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** X's stores for screens without a view model of their own (the shared player's OSD). */
internal object XAccess {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun xRepository(): XRepository
        fun xSubscriptions(): XSubscriptionStore
    }

    private fun deps(context: Context) = EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java)
    fun repository(context: Context): XRepository = deps(context).xRepository()
    fun subscriptions(context: Context): XSubscriptionStore = deps(context).xSubscriptions()
}

/**
 * Whether [user] is subscribed in the app and its toggle, like SmartTube's Subscribe without a
 * Google account: only the app's own list changes, never the X account.
 */
@Composable
internal fun rememberXSubscription(user: XUser?): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val store = remember { XAccess.subscriptions(context) }
    val list by store.subscriptions.collectAsState()
    val subscribed = user != null && list.any { it.id == user.id }
    return subscribed to {
        if (user != null) {
            val now = store.toggle(user)
            notifyResult("x:subscription:${user.id}", "x", user.name,
                message = if (now) R.string.youtube_subscribed else R.string.youtube_unsubscribed, kind = NoticeKind.LIBRARY)
        }
    }
}

/** Subscribe / Subscribed on the post page, next to Play (SmartTube's Subscribe button). */
@Composable
internal fun XSubscribeButton(user: XUser) {
    val (subscribed, toggle) = rememberXSubscription(user)
    TvActionButton(stringResource(if (subscribed) R.string.youtube_subscribed else R.string.youtube_subscribe),
        onClick = toggle, selected = subscribed, icon = Icons.Filled.Subscriptions)
}

/**
 * The shared player's OSD for an X clip: the account (avatar; opens its media) and Subscribe, as
 * SmartTube's player shows the channel and Subscribe. Nothing for other media.
 */
@Composable
internal fun XPlayerOsdButtons(ratingKey: String?) {
    val postId = ratingKey?.let(::parseXClipKey)?.first ?: return
    val context = LocalContext.current
    val repository = remember { XAccess.repository(context) }
    val author = remember(postId) { repository.cachedPost(postId)?.author } ?: return
    PlayerIconButton(Icons.Filled.AccountCircle, "${author.name} · ${author.handle}", {
        com.ambient.tv.launcher.LauncherIntents.post(
            com.ambient.tv.ui.navigation.Destinations.xSection(XRepository.USER_PREFIX + author.screenName))
    }, imageUrl = author.avatarUrl)
    val (subscribed, toggle) = rememberXSubscription(author)
    PlayerIconButton(
        Icons.Filled.Subscriptions,
        stringResource(if (subscribed) R.string.youtube_subscribed else R.string.youtube_subscribe),
        toggle,
        selected = subscribed,
    )
}
