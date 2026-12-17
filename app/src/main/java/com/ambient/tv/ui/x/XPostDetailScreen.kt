package com.ambient.tv.ui.x

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.DetailSkeletonActions
import com.ambient.tv.ui.common.DetailSkeletonBlock
import com.ambient.tv.ui.common.DetailSkeletonParagraph
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.PageUtilityBar
import com.ambient.tv.ui.common.StatePanel
import com.ambient.tv.ui.common.SystemBadge
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.UtilityBarClipInset
import com.ambient.tv.ui.common.scrollsBelowUtilityBar
import com.ambient.tv.ui.common.skeletonReveal
import com.ambient.tv.ui.mobile.DeviceActionRow
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.ui.mobile.handheldDetailStacks
import com.ambient.tv.x.XClip
import com.ambient.tv.x.XPost
import com.ambient.tv.x.XRepository
import com.ambient.tv.x.detailText
import com.ambient.tv.x.label
import com.ambient.tv.x.toMediaItem
import com.ambient.tv.x.xPhotoUrl
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class XPostDetailViewModel @Inject constructor(private val repository: XRepository) : ViewModel() {
    private val mutablePost = MutableStateFlow<XPost?>(null)
    val post = mutablePost.asStateFlow()
    private val mutableFailed = MutableStateFlow(false)
    val failed = mutableFailed.asStateFlow()
    private var loadedId: String? = null

    fun load(id: String, retry: Boolean = false) {
        if (loadedId == id && !retry) return
        loadedId = id
        mutableFailed.value = false
        mutablePost.value = repository.cachedPost(id)
        if (mutablePost.value != null) return
        viewModelScope.launch {
            repository.post(id).onSuccess { mutablePost.value = it }.onFailure { mutableFailed.value = true }
        }
    }
}

/**
 * The page of one X post in SmartTube's detail layout: the post's picture full-bleed and dimmed
 * behind, artwork on the left; system badge, author (like a video's title), the account with its
 * avatar (opens its media), date and duration, the post text as description and Play (focused).
 */
@Composable
fun XPostDetailScreen(
    postId: String,
    mediaIndex: Int,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccount: (String) -> Unit,
    onPlay: (String) -> Unit,
    /** A photo of the post: the photo viewer on the post's (or its page's) photos. */
    onOpenPhoto: (String, XPost) -> Unit = { key, _ -> onPlay(key) },
    viewModel: XPostDetailViewModel = hiltViewModel(key = "x-detail:$postId"),
) {
    LaunchedEffect(postId) { viewModel.load(postId) }
    val post by viewModel.post.collectAsState()
    val failed by viewModel.failed.collectAsState()
    val primaryFocus = remember(postId) { FocusRequester() }
    val accountFocus = remember(postId) { FocusRequester() }
    // Back from the player or the account page: the action that left the post gets focus again.
    var accountOpened by androidx.compose.runtime.saveable.rememberSaveable(postId) { mutableStateOf(false) }
    val handheld = LocalHandheldUi.current
    LaunchedEffect(post?.id, failed) {
        // A failed load focuses the retry action of the error panel.
        if (handheld || (post == null && !failed)) return@LaunchedEffect
        repeat(3) {
            androidx.compose.runtime.withFrameNanos { }
            if (accountOpened && post != null && runCatching { accountFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            if (runCatching { primaryFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    val openAccount: (String) -> Unit = { handle ->
        accountOpened = true
        onOpenAccount(handle)
    }
    val visibleBackgroundVideo = com.ambient.tv.ui.player.LocalVisibleBackgroundVideo.current ||
        com.ambient.tv.ui.common.LocalHomeBackgroundVisible.current
    Box(Modifier.fillMaxSize().skeletonReveal(loading = post == null && !failed)) {
        val selected = post
        when {
            selected == null && !failed -> XPostDetailSkeleton()
            selected == null -> StatePanel(
                title = stringResource(R.string.x_error),
                actionLabel = stringResource(R.string.home_retry),
                onAction = { viewModel.load(postId, retry = true) },
                actionModifier = Modifier.focusRequester(primaryFocus),
                modifier = Modifier.fillMaxSize(),
            )
            else -> {
                // The card's own medium first; otherwise the post's first video, then its first photo.
                val clip = selected.media.indices.firstOrNull { it == mediaIndex && selected.media[it].shown }
                    ?.let { XClip(selected, it) }
                    ?: selected.media.indices.firstOrNull { selected.media[it].playable }?.let { XClip(selected, it) }
                    ?: selected.media.indices.firstOrNull { selected.media[it].viewable }?.let { XClip(selected, it) }
                val image = (clip?.media?.thumbnailUrl ?: selected.media.firstOrNull()?.thumbnailUrl)
                // A clip playing right now: status and "Open" instead of Play, like SmartTube.
                val clipItem = remember(clip?.key) { clip?.toMediaItem() }
                val detailText = remember(selected.id) { selected.detailText() }
                var textCut by remember(selected.id) { mutableStateOf(false) }
                val current = clipItem?.let { com.ambient.tv.companion.playbackIndicator(it) }
                val openCurrent = com.ambient.tv.companion.LocalOpenActivePlayback.current
                Box(Modifier.fillMaxSize()) {
                    if (!visibleBackgroundVideo) image?.let {
                        ArtworkImage(xPhotoUrl(it, 1200), selected.author.name, Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop, focusCrop = true, placeholder = false)
                    }
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = .66f)))
                    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = deviceDp(46.dp, 16.dp))) {
                        DeviceActionRow(
                            Modifier.fillMaxWidth()
                                .heightIn(min = if (handheld) 0.dp else screenHeight * .86f)
                                .padding(start = deviceDp(46.dp, 16.dp), end = deviceDp(46.dp, 16.dp),
                                    top = deviceDp(82.dp, 72.dp), bottom = deviceDp(24.dp, 16.dp)),
                            stack = handheldDetailStacks(LocalConfiguration.current.screenWidthDp),
                            horizontalArrangement = Arrangement.spacedBy(36.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (image != null) ArtworkImage(xPhotoUrl(image, 1200), selected.author.name,
                                Modifier.width(deviceDp(420.dp, 320.dp)).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)),
                                contentScale = ContentScale.Crop)
                            else DetailSkeletonBlock(Modifier.width(deviceDp(420.dp, 320.dp)).aspectRatio(16f / 9f), radius = 12.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                SystemBadge(MediaSystem.X)
                                com.ambient.tv.companion.PlaybackStatusSection(current)
                                // Posts have no title: the author takes the title's place, as on the cards.
                                Text(selected.author.name, style = MaterialTheme.typography.headlineLarge,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    selected.author.avatarUrl?.let { url ->
                                        ArtworkImage(url, selected.author.name,
                                            Modifier.size(deviceDp(32.dp, 28.dp)).clip(CircleShape), contentScale = ContentScale.Crop)
                                    }
                                    // The account opens its media, like SmartTube's channel name.
                                    TvActionButton(selected.author.handle, onClick = { openAccount(selected.author.screenName) },
                                        modifier = Modifier.focusRequester(accountFocus))
                                }
                                val meta = remember(selected.id, clip?.index) {
                                    listOfNotNull(
                                        selected.repostedBy?.let { "↻ ${it.name}" },
                                        selected.createdAtMs.takeIf { it > 0L }
                                            ?.let { com.ambient.tv.ui.common.relativePublishedLabel(it, withTime = true) },
                                        clip?.media?.durationMs?.takeIf { it > 0L }?.let { com.ambient.tv.ui.common.formatDuration(it) },
                                    )
                                }
                                if (meta.isNotEmpty()) Text(meta.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                // The post as on x.com: its text, then the quoted post (whose video it may play).
                                // Cut text is shown whole below, as Monogram shows a post's text.
                                selected.text.takeIf(String::isNotBlank)?.let {
                                    Text(it.trim(), style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 8, overflow = TextOverflow.Ellipsis,
                                        onTextLayout = { layout -> if (layout.hasVisualOverflow) textCut = true })
                                }
                                selected.quoted?.let { quote ->
                                    XQuotedPost(quote, onCut = { textCut = true })
                                }
                                // Videos, channels and Telegram posts linked in the post, openable in the app.
                                val youtubeLinks = remember(selected.id, detailText) {
                                    com.ambient.tv.ui.player.playerDetailYouTubeLinks(detailText).take(6)
                                }
                                val telegramLinks = remember(selected.id, detailText) {
                                    com.ambient.tv.ui.player.playerDetailTelegramLinks(detailText)
                                }
                                com.ambient.tv.ui.player.DescriptionLinkButtons(youtubeLinks, telegramLinks, lockHorizontal = false)
                                DeviceActionRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (clip != null) {
                                        val photo = clip.media.kind == com.ambient.tv.x.XMediaKind.PHOTO
                                        TvActionButton(
                                            stringResource(when {
                                                current != null -> R.string.playback_open
                                                photo -> R.string.monogram_open_photo
                                                else -> R.string.common_play
                                            }),
                                            onClick = {
                                                accountOpened = false
                                                when {
                                                    current != null -> openCurrent(current)
                                                    photo -> onOpenPhoto(clip.key, selected)
                                                    else -> onPlay(clip.key)
                                                }
                                            },
                                            modifier = Modifier.focusRequester(primaryFocus),
                                        )
                                    } else {
                                        TvActionButton(selected.author.name, onClick = {
                                            accountOpened = false
                                            onOpenAccount(selected.author.screenName)
                                        }, modifier = Modifier.focusRequester(primaryFocus))
                                    }
                                    // Subscribe in the app (local), like SmartTube's Subscribe beside Play.
                                    XSubscribeButton(selected.author)
                                }
                            }
                        }
                        // Below the fold, like SmartTube's chapters: the whole post when the column cut it.
                        if (textCut && detailText != null) {
                            Column(
                                Modifier.fillMaxWidth().padding(horizontal = deviceDp(46.dp, 16.dp)),
                                verticalArrangement = Arrangement.spacedBy(18.dp),
                            ) {
                                Text(stringResource(R.string.monogram_post_text), style = MaterialTheme.typography.titleMedium)
                                com.ambient.tv.ui.common.PostTextParagraphs(detailText)
                            }
                        }
                    }
                }
            }
        }
        PageUtilityBar(onBack = onBack, onSettings = onOpenSettings,
            onDown = if (post != null || failed) ({ runCatching { primaryFocus.requestFocus() }.getOrDefault(false) }) else null,
            requestInitialFocus = post == null && !failed,
            leftNavigatesBack = false, modifier = Modifier.align(Alignment.TopCenter))
    }
}

/** SmartTube's detail skeleton: same row, artwork and column as the loaded post. */
@Composable
private fun XPostDetailSkeleton() {
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    Column(
        Modifier.fillMaxSize().scrollsBelowUtilityBar(deviceDp(82.dp, 72.dp)).verticalScroll(rememberScrollState())
            .padding(bottom = deviceDp(46.dp, 16.dp)),
    ) {
        DeviceActionRow(
            Modifier.fillMaxWidth()
                .heightIn(min = if (LocalHandheldUi.current) 0.dp else screenHeight * .86f)
                .padding(start = deviceDp(46.dp, 16.dp), end = deviceDp(46.dp, 16.dp),
                    top = UtilityBarClipInset, bottom = deviceDp(24.dp, 16.dp)),
            stack = handheldDetailStacks(LocalConfiguration.current.screenWidthDp),
            horizontalArrangement = Arrangement.spacedBy(36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DetailSkeletonBlock(Modifier.width(deviceDp(420.dp, 320.dp)).aspectRatio(16f / 9f), radius = 12.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                DetailSkeletonBlock(Modifier.width(110.dp).height(25.dp), radius = 6.dp)
                DetailSkeletonBlock(Modifier.fillMaxWidth(0.6f).height(40.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DetailSkeletonBlock(Modifier.size(deviceDp(32.dp, 28.dp)), radius = 16.dp)
                    DetailSkeletonBlock(Modifier.width(150.dp).height(48.dp), radius = 10.dp)
                }
                DetailSkeletonBlock(Modifier.fillMaxWidth(0.4f).height(15.dp), radius = 5.dp)
                DetailSkeletonParagraph(lines = 4)
                DetailSkeletonActions()
            }
        }
    }
}

/**
 * The quoted post under the text, as x.com shows it: a framed block with its account and text.
 * [onCut] reports text the block had to shorten (the page then shows the post in full below).
 */
@Composable
private fun XQuotedPost(quote: XPost, onCut: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .35f), RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            quote.author.avatarUrl?.let { url ->
                ArtworkImage(url, quote.author.name, Modifier.size(20.dp).clip(CircleShape), contentScale = ContentScale.Crop)
            }
            Text(quote.author.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        quote.text.takeIf(String::isNotBlank)?.let {
            Text(it.trim(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4, overflow = TextOverflow.Ellipsis,
                onTextLayout = { layout -> if (layout.hasVisualOverflow) onCut() })
        }
    }
}
