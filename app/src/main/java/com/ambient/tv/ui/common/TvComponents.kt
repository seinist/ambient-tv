package com.ambient.tv.ui.common

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.domain.model.MediaItem

/** Solid enough to stay readable over faded hero artwork and bright stills. */
internal val ArtworkChipFill = Color.Black.copy(alpha = 0.82f)
internal val ArtworkChipBorder = Color.White.copy(alpha = 0.30f)
private val ArtworkBadgeShape = RoundedCornerShape(6.dp)

@Composable
fun MetaBadge(
    text: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
    /** An emphasized badge for something still starting: text and border move between the accent and the plain badge colours. */
    pulse: Boolean = false,
) {
    val shape = ArtworkBadgeShape
    val accent = MaterialTheme.colorScheme.primary
    // 0 = accent, 1 = plain. Reduced effects: the plain colours stand still.
    val plain = when {
        !emphasized || !pulse -> 0f
        com.ambient.tv.ui.performance.LocalPerformanceProfile.current.reducedEffects -> 1f
        else -> androidx.compose.animation.core.rememberInfiniteTransition(label = "metaBadgePulse").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.tween(META_BADGE_PULSE_HALF_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                androidx.compose.animation.core.RepeatMode.Reverse,
            ),
            label = "metaBadgePulse",
        ).value
    }
    val foreground = if (emphasized) androidx.compose.ui.graphics.lerp(accent, Color.White, plain) else Color.White
    Box(
        modifier = modifier
            .artworkAccentSurface(
                shape = shape,
                accent = accent,
                borderColor = if (emphasized) androidx.compose.ui.graphics.lerp(accent.copy(alpha = 0.85f), Color.Transparent, plain) else Color.Transparent,
                emphasized = emphasized,
            )
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = foreground, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp), maxLines = 1, softWrap = false)
    }
}

/** Half a [MetaBadge] pulse (accent → plain); the full cycle takes twice as long. */
private const val META_BADGE_PULSE_HALF_MS = 800

/** Artwork-corner status icon using the same treatment as the "Watched" badge. */
@Composable
fun ArtworkCornerIconBadge(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val shape = ArtworkBadgeShape
    Box(
        modifier = modifier
            .artworkAccentSurface(shape, MaterialTheme.colorScheme.primary, borderColor = ArtworkChipBorder, emphasized = true)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
fun ContentRatingBadge(
    rating: String,
    modifier: Modifier = Modifier,
) {
    val display = remember(rating) { parseContentAge(rating)?.let { "$it+" } ?: rating.trim() }
    val shape = ArtworkBadgeShape
    Row(
        modifier = modifier
            .artworkAccentSurface(shape, MaterialTheme.colorScheme.primary, borderColor = ArtworkChipBorder)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Shield,
            contentDescription = display,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = display,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
            maxLines = 1,
        )
    }
}

/** Plex-style "✓ Watched" chip, styled like [ContentRatingBadge] so both share one row. */
@Composable
fun WatchedBadge(modifier: Modifier = Modifier) {
    val label = androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.media_watched_badge)
    val shape = ArtworkBadgeShape
    Row(
        modifier = modifier
            .artworkAccentSurface(shape, MaterialTheme.colorScheme.primary, borderColor = ArtworkChipBorder, emphasized = true)
            .padding(horizontal = 7.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Check,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
            maxLines = 1,
        )
    }
}

// Pattern compilation is independent of the media item. Keep the same Unicode case
// and whitespace behavior, while bare labels bypass the matcher altogether.
private val GermanFskPattern = Regex("(?i)^(?:de|fsk(?:\\s*ab)?)[\\/ _-]*(0|6|12|16|18)(?:\\s*(?:jahre?)?\\+?)?$")
private val InternationalAgePattern = Regex("(?i)^(?:DE[\\/_ -]*|FSK(?:\\s*AB)?[\\/_ -]*|PEGI[\\/_ -]*|USK[\\/_ -]*)(0|3|6|7|12|16|18)(?:\\s*(?:JAHRE?)?\\+?)?$")

/**
 * Extracts an explicit minimum age from common media rating strings. We deliberately do not
 * invent ages for classifications such as PG or R where the label itself isn't a strict age.
 */
internal fun parseGermanFskAge(rating: String): Int? {
    val value = rating.trim()
    return when (value) {
        "0" -> 0
        "6" -> 6
        "12" -> 12
        "16" -> 16
        "18" -> 18
        else -> GermanFskPattern.matchEntire(value)?.groups?.get(1)?.value?.toIntOrNull()
    }
}

internal fun parseContentAge(rating: String): Int? {
    val value = rating.trim()
    val normalized = value.uppercase()
    return when (normalized) {
        "0" -> 0
        "3" -> 3
        "6" -> 6
        "7", "TV-Y7" -> 7
        "12", "12A" -> 12
        "PG-13" -> 13
        "TV-14" -> 14
        "15" -> 15
        "16" -> 16
        "NC-17" -> 17
        "18" -> 18
        else -> InternationalAgePattern.matchEntire(value)?.groups?.get(1)?.value?.toIntOrNull()
    }
}

internal fun normalizeRatingToFive(score: Double, maxScore: Double): Double? {
    if (!score.isFinite() || !maxScore.isFinite() || maxScore <= 0.0) return null
    return (score / maxScore * 5.0).coerceIn(0.0, 5.0)
}

@Composable
fun RatingScoreBadge(
    score: Double,
    modifier: Modifier = Modifier,
    maxScore: Double = 10.0,
    label: String? = null,
) {
    val fiveStarScore = normalizeRatingToFive(score, maxScore) ?: return
    val roundedStars = kotlin.math.round(fiveStarScore).toInt().coerceIn(0, 5)
    // Include the formatting locale rather than assuming it is the UI language.
    val formatLocale = java.util.Locale.getDefault(java.util.Locale.Category.FORMAT)
    val scoreText = remember(fiveStarScore, formatLocale) { "%.1f/5".format(formatLocale, fiveStarScore) }
    val labelSmall = MaterialTheme.typography.labelSmall
    val starStyle = remember(labelSmall) { labelSmall.copy(fontSize = 10.sp) }
    val shape = ArtworkBadgeShape
    Row(
        modifier = modifier
            .artworkAccentSurface(shape, MaterialTheme.colorScheme.primary, borderColor = ArtworkChipBorder)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        label?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                color = Color.White.copy(alpha = 0.78f),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                maxLines = 1,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(1.dp)) {
            repeat(5) { index ->
                Text(
                    text = if (index < roundedStars) "★" else "☆",
                    color = if (index < roundedStars) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.55f),
                    style = starStyle,
                    maxLines = 1,
                )
            }
        }
        Text(
            text = scoreText,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
            maxLines = 1,
        )
    }
}


@Composable
fun PrimaryRatingScoreBadge(
    item: MediaItem,
    modifier: Modifier = Modifier,
) {
    when {
        item.rating != null -> RatingScoreBadge(item.rating, modifier = modifier, maxScore = 10.0)
        item.audienceRating != null -> RatingScoreBadge(item.audienceRating, modifier = modifier, maxScore = 10.0)
        item.criticRating != null -> RatingScoreBadge(item.criticRating, modifier = modifier, maxScore = 100.0)
    }
}

// Badges wrap instead of being clipped: on a phone in portrait, year + runtime + age rating + up
// to three scores are wider than the column beside a cover (detail „more“ dialog).
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetaBadgeRow(
    badges: List<String>,
    contentRating: String? = null,
    rating: Double? = null,
    audienceRating: Double? = null,
    criticRating: Double? = null,
    modifier: Modifier = Modifier,
) {
    if (badges.isEmpty() && contentRating.isNullOrBlank() && rating == null && audienceRating == null && criticRating == null) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        var shown = 0
        for (badge in badges) {
            MetaBadge(badge)
            if (++shown == 6) break
        }
        contentRating?.takeIf { it.isNotBlank() }?.let { ContentRatingBadge(it) }
        rating?.let { RatingScoreBadge(it) }
        audienceRating?.let {
            RatingScoreBadge(
                score = it,
                maxScore = 10.0,
                label = androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.score_audience),
            )
        }
        criticRating?.let {
            RatingScoreBadge(
                score = it,
                maxScore = 100.0,
                label = androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.score_critics),
            )
        }
    }
}
