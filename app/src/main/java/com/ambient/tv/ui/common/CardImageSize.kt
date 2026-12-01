package com.ambient.tv.ui.common

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import coil3.size.Dimension
import coil3.size.Size
import coil3.size.SizeResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** Pixel density of a 1080p TV interface (xhdpi). Card images never decode larger than at this density. */
internal const val CARD_IMAGE_1080_DENSITY = 2f

/**
 * Decode size of a card measured at [maxWidth] x [maxHeight] px on a [density] screen when card
 * images are limited to 1080p: the size the same card has on a 1080p interface. Unchanged at or
 * below that density; an unbounded side stays undefined (Coil keeps the aspect ratio).
 */
internal fun cardImage1080Size(maxWidth: Int, maxHeight: Int, density: Float): Size {
    val scale = if (density > CARD_IMAGE_1080_DENSITY) CARD_IMAGE_1080_DENSITY / density else 1f
    fun dimension(px: Int): Dimension =
        if (px == Constraints.Infinity || px <= 0) Dimension.Undefined
        else Dimension((px * scale).toInt().coerceAtLeast(1))
    return Size(dimension(maxWidth), dimension(maxHeight))
}

/** Avoid constructing a new Coil Size when layout repeats the same constraints. */
internal class CardImageSizeProjection(private val density: Float) {
    private var initialized = false
    private var width = 0
    private var height = 0

    fun update(maxWidth: Int, maxHeight: Int): Size? {
        if (initialized && width == maxWidth && height == maxHeight) return null
        val projected = cardImage1080Size(maxWidth, maxHeight, density)
        width = maxWidth
        height = maxHeight
        initialized = true
        return projected
    }
}

/**
 * Like AsyncImage's own constraints resolver, but scaled down to [cardImage1080Size]. Reads the
 * constraints during measurement, so the first frame is not delayed by a size callback.
 */
internal class CardImage1080SizeResolver(private val density: Float) : SizeResolver {
    private val size = MutableStateFlow<Size?>(null)
    private val projection = CardImageSizeProjection(density)

    override suspend fun size(): Size = size.filterNotNull().first()

    // The modifier belongs to this resolver; both survive ordinary card recomposition.
    // Only the layout thread writes projection, while Coil reads the published flow.
    private val layoutModifier = Modifier.layout { measurable, constraints ->
        projection.update(constraints.maxWidth, constraints.maxHeight)?.let { size.value = it }
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    fun modifier(): Modifier = layoutModifier
}
