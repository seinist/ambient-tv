package com.ambient.tv.games.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GameArtworkThumbnailDecodeTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun thumbnailsPreserveDimensionsAndAlphaAndSkipAlreadySmallImages() {
        for (color in listOf(Color.BLUE, Color.argb(128, 12, 34, 56))) {
            val file = temporary.newFile()
            val bitmap = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            val thumb = requireNotNull(makeGameArtworkThumb(file))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(thumb, 0, thumb.size, bounds)
            assertEquals(720, bounds.outWidth)
            assertEquals(360, bounds.outHeight)
            assertEquals(if (Color.alpha(color) == 255) "image/jpeg" else "image/png", bounds.outMimeType)
        }
        val small = temporary.newFile()
        val bitmap = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        try {
            small.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        assertNull(makeGameArtworkThumb(small))
    }

    @Test fun alreadyInterruptedWorkerDoesNotDecodeArtwork() {
        val file = temporary.newFile()
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedException::class.java) { makeGameArtworkThumb(file) }
        } finally { Thread.interrupted() }
    }
}
