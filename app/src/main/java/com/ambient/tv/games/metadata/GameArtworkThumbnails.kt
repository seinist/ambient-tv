package com.ambient.tv.games.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.intercept.Interceptor
import coil3.key.Keyer
import coil3.request.ImageResult
import coil3.request.Options
import coil3.size.pxOrElse
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okio.Buffer
import okio.Path.Companion.toOkioPath

/** A stored game cover drawn at card size; see [GameArtworkThumbInterceptor]. */
@ConsistentCopyVisibility
data class GameArtworkThumb internal constructor(val file: File, internal val root: File)

/**
 * Card-sized requests for stored game artwork read a small cached copy instead of the original.
 *
 * Covers are validated up to 8 MiB / 16 MP and Coil keeps no disk copy of local files, so every
 * memory-cache miss (opening the library again, scrolling back, a cache trimmed by a game)
 * decoded each full original again and the grid filled in card by card. The first card-sized
 * load now stores a downscaled copy in the shared image disk cache, like Files thumbnails.
 * Stored covers are written once under a new name; the canonical owned path identifies the picture.
 * Equal identities share a flight and recheck disk after waiting; unrelated images retain two decode slots.
 * Detail pages and other large requests keep the original.
 */
class GameArtworkThumbInterceptor(private val root: File) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val candidate = gameArtworkLocalFile(chain.request.data) ?: return chain.proceed()
        val edge = maxOf(chain.size.width.pxOrElse { 0 }, chain.size.height.pxOrElse { 0 })
        if (edge !in 1..GAME_ARTWORK_THUMB_MAX_REQUEST) return chain.proceed()
        val file = runInterruptible(Dispatchers.IO) { ownedArtworkThumbFile(root, candidate) }
            ?: return chain.proceed()
        return chain.withRequest(chain.request.newBuilder().data(GameArtworkThumb(file, root)).build()).proceed()
    }
}

/**
 * Candidate artwork path (File, absolute path or file URI), or null. This is a lexical filter
 * only; the interceptor validates actual ownership on IO before constructing a thumbnail request.
 */
internal fun gameArtworkLocalFile(data: Any?): File? {
    val path = when (data) {
        is File -> data.path
        is String -> when {
            data.startsWith("file://") -> android.net.Uri.parse(data).path
            data.startsWith("/") -> data
            else -> null
        }
        is android.net.Uri -> data.takeIf { it.scheme == "file" }?.path
        else -> null
    } ?: return null
    return if (storedArtworkPath.matches(path) && path.split('/').none { it == "." || it == ".." }) File(path) else null
}

class GameArtworkThumbKeyer : Keyer<GameArtworkThumb> {
    override fun key(data: GameArtworkThumb, options: Options): String = thumbKey(data.file)
}

class GameArtworkThumbFetcher(
    private val data: GameArtworkThumb,
    private val options: Options,
    private val imageLoader: ImageLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val key = thumbKey(data.file)
        val diskCache = imageLoader.diskCache
        fun cached(): FetchResult? {
            if (diskCache == null || !options.diskCachePolicy.readEnabled) return null
            val snapshot = diskCache.openSnapshot(key) ?: return null
            return SourceFetchResult(
                source = ImageSource(snapshot.data, diskCache.fileSystem, key, snapshot),
                mimeType = null,
                dataSource = DataSource.DISK,
            )
        }
        suspend fun requireOwned() {
            if (runInterruptible(Dispatchers.IO) { ownedArtworkThumbFile(data.root, data.file) } != data.file)
                throw IOException("Game artwork is missing or no longer owned")
        }

        requireOwned()
        cached()?.let { return it }
        return flights.withFlight(key) {
            requireOwned()
            // Another card or image loader may have filled the shared disk cache while
            // this request waited. Do not consume a decoder permit on a cache hit.
            cached()?.let { return@withFlight it }
            val thumb = generation.withPermit {
                runInterruptible(Dispatchers.IO) {
                    if (ownedArtworkThumbFile(data.root, data.file) != data.file)
                        throw IOException("Game artwork is missing or no longer owned")
                    makeGameArtworkThumb(data.file)
                }
            }
            currentCoroutineContext().ensureActive()
            requireOwned()
            if (thumb == null) return@withFlight original()
            if (diskCache != null && options.diskCachePolicy.writeEnabled) {
                diskCache.openEditor(key)?.let { editor ->
                    var committed = false
                    try {
                        diskCache.fileSystem.write(editor.data) { write(thumb) }
                        currentCoroutineContext().ensureActive()
                        editor.commit()
                        committed = true
                    } catch (_: IOException) {
                        // A disk-cache write failure must not discard a valid decoded thumb.
                    } finally {
                        if (!committed) {
                            // Preserve cancellation or the original write failure even if cleanup fails.
                            try { editor.abort() } catch (_: IOException) {}
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            SourceFetchResult(ImageSource(Buffer().write(thumb), options.fileSystem), null, DataSource.DISK)
        }
    }

    /** Already small, unreadable here or not decodable: the original, as before. */
    private fun original(): FetchResult {
        if (!data.file.isFile) throw IOException("Game artwork is missing")
        return SourceFetchResult(ImageSource(data.file.toOkioPath(), options.fileSystem), null, DataSource.DISK)
    }

    class Factory : Fetcher.Factory<GameArtworkThumb> {
        override fun create(data: GameArtworkThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            GameArtworkThumbFetcher(data, options, imageLoader)
    }

    private companion object {
        /** A whole grid entering at once must not decode every original in parallel. */
        val generation = Semaphore(2)
        val flights = GameArtworkThumbFlights()
    }
}

/** files/game_artwork/<SHA-256 of the ROM id>/<kind>-<uuid>.<ext>; no other directory or "..". */
private val storedArtworkPath = Regex("""^/[^\u0000]*/files/game_artwork/[0-9a-f]{64}/[A-Za-z0-9_.-]+$""")

/** Largest requested card edge served from the small copy; larger requests use the original. */
internal const val GAME_ARTWORK_THUMB_MAX_REQUEST = 720
/** Longest edge of the stored copy: never below a served request, so cards are not upscaled. */
internal const val GAME_ARTWORK_THUMB_EDGE = 720

private fun thumbKey(file: File) = "game-artwork-thumb:v2:${file.path}"

/** Downscaled, upright JPEG (PNG when transparent); null when the original is small enough already. */
internal fun makeGameArtworkThumb(file: File): ByteArray? {
    checkThumbnailInterrupt()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    checkThumbnailInterrupt()
    val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
    if (!GameArtworkFiles.validDimensions(bounds.outWidth, bounds.outHeight) || longEdge <= GAME_ARTWORK_THUMB_EDGE) return null
    var sample = 1
    while (longEdge / (sample * 2) >= GAME_ARTWORK_THUMB_EDGE) sample *= 2
    var bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    try {
        checkThumbnailInterrupt()
        val scale = GAME_ARTWORK_THUMB_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height)
        if (scale < 1f) {
            val scaled = Bitmap.createScaledBitmap(bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
            if (scaled !== bitmap) {
                val previous = bitmap
                bitmap = scaled
                previous.recycle()
            }
        }
        checkThumbnailInterrupt()
        val orientation = try {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: IOException) { ExifInterface.ORIENTATION_NORMAL }
        val upright = applyOrientation(bitmap, orientation)
        if (upright !== bitmap) {
            val previous = bitmap
            bitmap = upright
            previous.recycle()
        }
        checkThumbnailInterrupt()
        return ByteArrayOutputStream().use { out ->
            val transparent = bitmap.hasAlpha() && hasTransparentPixel(bitmap)
            checkThumbnailInterrupt()
            val compressed = bitmap.compress(if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
            checkThumbnailInterrupt()
            if (compressed && out.size() > 0) out.toByteArray() else null
        }
    } finally {
        bitmap.recycle()
    }
}

private fun checkThumbnailInterrupt() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
}

private fun hasTransparentPixel(bitmap: Bitmap): Boolean {
    val row = IntArray(bitmap.width)
    for (y in 0 until bitmap.height) {
        checkThumbnailInterrupt()
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        if (row.any { (it ushr 24) != 0xFF }) return true
    }
    return false
}

private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}
