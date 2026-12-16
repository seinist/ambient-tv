package com.ambient.tv.ui.x

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.notifyResult
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.x.XRepository
import com.ambient.tv.x.XUser
import com.ambient.tv.x.parseXClipKey
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch

/** The X repository for screens without a view model of their own (the shared player's OSD). */
internal object XAccess {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps { fun xRepository(): XRepository }

    fun repository(context: Context): XRepository =
        EntryPointAccessors.fromApplication(context.applicationContext, Deps::class.java).xRepository()
}

/** Follow state of [user] (null: unknown or the signed-in account) and its toggle, like SmartTube's subscription. */
@Composable
internal fun rememberXFollow(user: XUser?): Pair<Boolean?, () -> Unit> {
    val context = LocalContext.current
    val repository = remember { XAccess.repository(context) }
    val changes by repository.follows.collectAsState()
    val scope = rememberCoroutineScope()
    val following = user?.let { repository.following(it, changes) }
    return following to {
        if (user != null) scope.launch {
            val key = "x:follow:${user.id}"
            repository.toggleFollowing(user)
                ?.onSuccess { now ->
                    notifyResult(key, "x", user.name, message = if (now) R.string.x_followed else R.string.x_unfollowed,
                        kind = NoticeKind.LIBRARY)
                }
                ?.onFailure {
                    notifyResult(key, "x", user.name, success = false, kind = NoticeKind.LIBRARY,
                        failureMessage = R.string.x_follow_failed)
                }
        }
    }
}

/** Follow / Following on the post page, next to Play (SmartTube's Subscribe button). */
@Composable
internal fun XFollowButton(user: XUser) {
    val (following, toggle) = rememberXFollow(user)
    if (following == null) return
    TvActionButton(stringResource(if (following) R.string.x_following_account else R.string.x_follow),
        onClick = toggle, selected = following, icon = Icons.Filled.Subscriptions)
}

/**
 * The shared player's OSD for an X clip: the account (avatar; opens its media) and Follow, as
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
    val (following, toggle) = rememberXFollow(author)
    if (following != null) PlayerIconButton(
        Icons.Filled.Subscriptions,
        stringResource(if (following) R.string.x_following_account else R.string.x_follow),
        toggle,
        selected = following,
    )
}
