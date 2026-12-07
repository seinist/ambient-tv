package com.ambient.tv.car

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/** Browsable metadata only: the service resolves opaque IDs through its authenticated catalog. */
internal fun CarAudioEntry.toMedia3Item(): MediaItem {
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setIsPlayable(playable)
        .setIsBrowsable(!playable)
    // Live radio uses our read-only provider so HTTP, authenticated and ticketed logos work
    // without exposing their server URLs. Other providers retain their public HTTPS artwork.
    artworkUrl?.let(Uri::parse)?.takeIf {
        it.scheme.equals("https", ignoreCase = true) || CarAudioArtwork.mediaId(it) != null
    }?.let(metadata::setArtworkUri)
    return MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(metadata.build())
        .build()
}

/** Non-secret, process-local admission captured by the service, never copied from client extras. */
private const val CAR_SPOTIFY_ACCOUNT = "ambient.car.spotify.selection.account"

internal fun isCarSpotifySelectionCurrent(admitted: Long?, current: Long?, entry: Long? = null): Boolean =
    admitted != null && admitted == current && (entry == null || admitted == entry)

internal fun MediaItem.withCarSpotifyAccount(account: Long): MediaItem = buildUpon()
    .setRequestMetadata(MediaItem.RequestMetadata.Builder()
        .setExtras(Bundle().apply { putLong(CAR_SPOTIFY_ACCOUNT, account) }).build())
    .build()

internal fun MediaItem.carSpotifyAccount(): Long? =
    requestMetadata.extras?.takeIf { it.containsKey(CAR_SPOTIFY_ACCOUNT) }?.getLong(CAR_SPOTIFY_ACCOUNT)
