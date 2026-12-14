package com.ambient.tv.ui.x

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.BrowseStatusKind
import com.ambient.tv.ui.common.BrowseStatusPanel
import com.ambient.tv.ui.common.DetailSkeletonBlock
import com.ambient.tv.ui.common.DetailSkeletonParagraph
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.PageBackground
import com.ambient.tv.ui.common.PageUtilityBar
import com.ambient.tv.ui.common.SystemBadge
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.UtilityBarClipInset
import com.ambient.tv.ui.common.scrollsBelowUtilityBar
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.x.XClip
import com.ambient.tv.x.XPost
import com.ambient.tv.x.XRepository
import com.ambient.tv.x.xCardTitle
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
 * The page of one X post, built like Monogram's post page: system badge, text as title, the
 * account (opens its media), date, picture, Play (focused on TV) and the full post text.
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
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    LaunchedEffect(post?.id) {
        if (handheld || post == null) return@LaunchedEffect
        repeat(3) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { primaryFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        PageBackground(Modifier.fillMaxSize())
        val selected = post
        when {
            selected == null && !failed -> XPostDetailSkeleton()
            selected == null -> BrowseStatusPanel(
                title = stringResource(R.string.x_error),
                kind = BrowseStatusKind.ERROR,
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
                Column(
                    Modifier.fillMaxSize().scrollsBelowUtilityBar(94.dp).verticalScroll(rememberScrollState())
                        .padding(start = screenGutter(), end = screenGutter(), top = UtilityBarClipInset, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    SystemBadge(MediaSystem.X)
                    Text(xCardTitle(selected), style = MaterialTheme.typography.headlineLarge, maxLines = 3)
                    selected.repostedBy?.let { reposter ->
                        Text("↻ ${reposter.name}", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TvActionButton("${selected.author.name} · ${selected.author.handle}",
                        onClick = { onOpenAccount(selected.author.screenName) },
                        modifier = if (clip == null) Modifier.focusRequester(primaryFocus) else Modifier)
                    if (selected.createdAtMs > 0L) {
                        val formatted = remember(selected.createdAtMs) {
                            com.ambient.tv.ui.common.relativePublishedLabel(selected.createdAtMs, withTime = true)
                        }
                        Text(formatted, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    (clip?.media?.thumbnailUrl ?: selected.media.firstOrNull()?.thumbnailUrl)?.let { image ->
                        ArtworkImage(com.ambient.tv.x.xPhotoUrl(image, 1200), xCardTitle(selected),
                            Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Fit)
                    }
                    if (clip != null) {
                        val photo = clip.media.kind == com.ambient.tv.x.XMediaKind.PHOTO
                        TvActionButton(stringResource(if (photo) R.string.monogram_open_photo else R.string.common_play),
                            onClick = { if (photo) onOpenPhoto(clip.key, selected) else onPlay(clip.key) },
                            modifier = Modifier.focusRequester(primaryFocus))
                    }
                    selected.text.takeIf(String::isNotBlank)?.let { fullText ->
                        Text(stringResource(R.string.x_post_text), style = MaterialTheme.typography.titleMedium)
                        // Paragraphs are focus stops: D-pad down scrolls through a long post.
                        fullText.split(Regex("\\n\\s*\\n")).filter(String::isNotBlank).forEach { paragraph ->
                            var focused by remember { mutableStateOf(false) }
                            Text(paragraph.trim(), style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.fillMaxWidth()
                                    .background(
                                        if (focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                        else androidx.compose.ui.graphics.Color.Transparent,
                                        RoundedCornerShape(8.dp))
                                    .onFocusChanged { focused = it.isFocused }
                                    .focusable())
                        }
                    }
                }
            }
        }
        PageUtilityBar(onBack = onBack, onSettings = onOpenSettings,
            onDown = if (post != null || failed) ({ runCatching { primaryFocus.requestFocus() }.getOrDefault(false) }) else null,
            leftNavigatesBack = false, modifier = Modifier.align(Alignment.TopCenter))
    }
}

/** Same column, paddings and block sizes as the loaded post, so content replaces it in place. */
@Composable
private fun XPostDetailSkeleton() {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = screenGutter(), end = screenGutter(), top = 94.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        DetailSkeletonBlock(Modifier.width(96.dp).height(24.dp), radius = 12.dp)
        DetailSkeletonBlock(Modifier.fillMaxWidth(0.6f).height(34.dp))
        DetailSkeletonBlock(Modifier.width(180.dp).height(48.dp), radius = 10.dp)
        DetailSkeletonBlock(Modifier.width(140.dp).height(14.dp), radius = 5.dp)
        DetailSkeletonBlock(Modifier.fillMaxWidth().height(230.dp), radius = 12.dp)
        DetailSkeletonBlock(Modifier.width(140.dp).height(48.dp), radius = 10.dp)
        DetailSkeletonBlock(Modifier.width(160.dp).height(22.dp), radius = 6.dp)
        DetailSkeletonParagraph(lines = 5, lineHeight = 16.dp)
    }
}
