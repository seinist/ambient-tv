package com.ambient.tv.ui.x

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.ui.graphics.vector.ImageVector
import com.ambient.tv.R
import com.ambient.tv.x.XSection

/** One X menu entry: the section key, its title and icon. Shared by the TV sidebar and the phone menu. */
internal data class XMenuEntry(val key: String, val title: Int, val icon: ImageVector)

internal fun xSectionTitle(section: XSection): Int = when (section) {
    XSection.FOR_YOU -> R.string.x_section_for_you
    XSection.FOLLOWING -> R.string.x_section_following
    XSection.VIDEOS -> R.string.x_section_videos
    // Local subscriptions, named like SmartTube's.
    XSection.SUBSCRIPTIONS -> R.string.nav_youtube_subscriptions
    XSection.ACCOUNTS -> R.string.x_section_accounts
}

internal fun xSectionIcon(section: XSection): ImageVector = when (section) {
    XSection.FOR_YOU -> Icons.Filled.AutoAwesome
    XSection.FOLLOWING -> Icons.Filled.Subscriptions
    // Same mark as Monogram's "Videos".
    XSection.VIDEOS -> Icons.Filled.OndemandVideo
    XSection.SUBSCRIPTIONS -> Icons.Filled.Star
    XSection.ACCOUNTS -> Icons.Filled.People
}

internal fun xMenuEntries(): List<XMenuEntry> = XSection.entries.map { XMenuEntry(it.key, xSectionTitle(it), xSectionIcon(it)) }
