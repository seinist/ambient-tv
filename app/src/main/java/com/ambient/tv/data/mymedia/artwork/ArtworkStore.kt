package com.ambient.tv.data.mymedia.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.util.boundedBytes
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Imported pictures of "My Media" (plan section 7): posters, logos and episode stills, scaled down
 * to tile size and stored as WebP on internal storage, so the library looks complete while its
 * sources are offline and no reference ever points into a Kodi backup. Backdrops and portraits
 * stay links unless the user asks to keep them too.
 *
 * Files are named after the hash of what they came from, so importing the same picture twice
 * reuses the file. Shown with `file://` URLs, which the image loader reads directly.
 */
@Singleton
class ArtworkStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val access: FileAccess,
    @com.ambient.tv.di.SharedOkHttp connectionPool: okhttp3.ConnectionPool,
    @com.ambient.tv.di.SharedOkHttp dispatcher: okhttp3.Dispatcher,
) {
    /** Target box per picture kind (plan section 7). */
    enum class Size(val width: Int, val height: Int, val keepAlpha: Boolean = false) {
        POSTER(342, 513),
        LOGO(400, 400, keepAlpha = true),
        THUMB(400, 225),
        BACKDROP(1280, 720),
        PORTRAIT(185, 278),
    }

    private val client = OkHttpClient.Builder().connectionPool(connectionPool).dispatcher(dispatcher)
        .callTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(com.ambient.tv.diagnostics.DiagnosticHttpInterceptor)
        .let(com.ambient.tv.network.CredentialRedirectGuard::install).build()
    private val decodes = Semaphore(2)

    val directory: File get() = File(context.filesDir, FOLDER).apply { mkdirs() }

    fun file(name: String): File = File(directory, name)

    /** URL the image loader shows for a stored [name]; null when the file is gone. */
    fun url(name: String): String? = file(name).takeIf(File::isFile)?.let { "file://" + it.absolutePath }

    fun exists(name: String): Boolean = file(name).isFile

    /** Bytes used by stored pictures. */
    fun usedBytes(): Long = directory.listFiles()?.sumOf { it.length() } ?: 0L

    /** Deletes every stored picture; the library keeps where they came from and reloads them on demand. */
    fun clear(): Long {
        var freed = 0L
        directory.listFiles()?.forEach { freed += it.length(); it.delete() }
        return freed
    }

    /** Deletes the stored files that no artwork row names any more. */
    fun prune(keep: Set<String>): Long {
        var freed = 0L
        directory.listFiles()?.forEach { if (it.name !in keep) { freed += it.length(); it.delete() } }
        return freed
    }

    fun delete(name: String) { file(name).delete() }

    /** Downloads [url] and stores it at [size]; returns the stored name. */
    suspend fun importRemote(url: String, size: Size): String {
        require(url.startsWith("https://") || url.startsWith("http://"))
        val name = nameFor("remote:$url", size)
        if (exists(name)) return name
        val bytes = runInterruptible(Dispatchers.IO) {
            client.newCall(Request.Builder().url(url).header("Accept", "image/*").build()).execute().use { response ->
                if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
                response.body.boundedBytes(MAX_SOURCE_BYTES.toLong(), "Picture")
            }
        }
        return store(bytes, size, name)
    }

    /**
     * Reads a picture next to the video (sidecar) from its source and stores it at [size];
     * [version] (size and change time) makes a replaced file a new picture.
     */
    suspend fun importSidecar(source: FileSource, path: String, size: Size, version: String = ""): String {
        val name = nameFor("sidecar:${source.id}:$path:$version", size)
        if (exists(name)) return name
        val bytes = access.readBytes(source, path, MAX_SOURCE_BYTES)
        return store(bytes, size, name)
    }

    /** Stores picture bytes that are already in memory (Kodi's thumbnail cache, embedded covers). */
    suspend fun importBytes(key: String, bytes: ByteArray, size: Size): String {
        val name = nameFor(key, size)
        if (exists(name)) return name
        return store(bytes, size, name)
    }

    private suspend fun store(bytes: ByteArray, size: Size, name: String): String = decodes.withPermit {
        runInterruptible(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Not a picture" }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= size.width && bounds.outHeight / (sample * 2) >= size.height) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = if (size.keepAlpha) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
            }) ?: throw java.io.IOException("Picture could not be decoded")
            val scale = minOf(size.width.toFloat() / decoded.width, size.height.toFloat() / decoded.height, 1f)
            val scaled = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1), true) else decoded
            val target = file(name)
            val temp = File(target.parentFile, "$name.tmp")
            try {
                temp.outputStream().use { out ->
                    @Suppress("DEPRECATION")
                    val format = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                    check(scaled.compress(format, QUALITY, out)) { "Picture could not be stored" }
                }
                if (!temp.renameTo(target)) throw java.io.IOException("Picture could not be stored")
            } finally {
                temp.delete()
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
            }
            name
        }
    }

    private fun nameFor(key: String, size: Size): String {
        val digest = MessageDigest.getInstance("SHA-1").digest("$key|${size.name}".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) } + ".webp"
    }

    companion object {
        /** Below filesDir; the storage page reads its size without the store. */
        const val FOLDER = "my_media/artwork"
        private const val MAX_SOURCE_BYTES = 12 * 1024 * 1024
        private const val QUALITY = 82
    }
}
