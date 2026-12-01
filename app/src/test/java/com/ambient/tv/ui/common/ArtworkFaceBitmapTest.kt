package com.ambient.tv.ui.common

import android.app.Application
import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkFaceBitmapTest {
    @Test fun analysisHonorsLockedPreviewNetworkPolicyWithoutChangingDecodeOrDiskAccess() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val url = "https://artwork.test/banner.jpg"
        val headers = mapOf("Authorization" to "test-credential")
        val online = artworkFocusAnalysisRequest(context, url, headers, cacheOnly = false)
        val locked = artworkFocusAnalysisRequest(context, url, headers, cacheOnly = true)
        assertEquals(url, online.data)
        assertEquals(url, locked.data)
        assertEquals(coil3.request.CachePolicy.DISABLED, locked.networkCachePolicy)
        assertTrue(online.networkCachePolicy.readEnabled)
        for (request in listOf(online, locked)) {
            assertEquals(coil3.request.CachePolicy.DISABLED, request.memoryCachePolicy)
            assertTrue(request.diskCachePolicy.readEnabled)
        }
        kotlinx.coroutines.runBlocking {
            assertEquals(online.sizeResolver.size(), locked.sizeResolver.size())
        }
    }

    @Test fun analysisPixelsMatchPreviousConversionAndOnlyOwnedBitmapsAreRecycled() {
        for (config in listOf(Bitmap.Config.RGB_565, Bitmap.Config.ARGB_8888)) {
            for (width in listOf(6, 7)) {
                val source = Bitmap.createBitmap(width, 5, config)
                for (y in 0 until source.height) for (x in 0 until source.width) {
                    source.setPixel(x, y, android.graphics.Color.argb(
                        if (config == Bitmap.Config.RGB_565) 255 else (x * 41 + y * 17) % 256,
                        x * 39, y * 53, (x * 17 + y * 41) % 256,
                    ))
                }
                val evenWidth = width and 1.inv()
                val oldCrop = if (config == Bitmap.Config.RGB_565 && evenWidth == width) source
                    else Bitmap.createBitmap(source, 0, 0, evenWidth, source.height)
                val previous = if (oldCrop === source && config == Bitmap.Config.RGB_565) source
                    else checkNotNull(oldCrop.copy(Bitmap.Config.RGB_565, false))
                var temporary: Bitmap? = null
                try {
                    assertEquals(true, withArtworkFaceBitmap(source) { actual ->
                        temporary = actual
                        assertEquals(evenWidth, actual.width)
                        assertEquals(source.height, actual.height)
                        assertEquals(Bitmap.Config.RGB_565, actual.config)
                        assertTrue("Analysis input pixels must remain identical", previous.sameAs(actual))
                        if (config == Bitmap.Config.RGB_565 && width == evenWidth) assertSame(source, actual)
                        true
                    })
                    val actual = checkNotNull(temporary)
                    assertFalse(source.isRecycled)
                    assertEquals(actual !== source, actual.isRecycled)
                } finally {
                    if (previous !== source && previous !== oldCrop) previous.recycle()
                    if (oldCrop !== source) oldCrop.recycle()
                    source.recycle()
                }
            }
        }
    }

    @Test fun releasesTemporaryOnFailureWithoutRecyclingSource() {
        val source = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)
        var temporary: Bitmap? = null
        val error = IllegalStateException("detector failure")
        try {
            val result = runCatching {
                withArtworkFaceBitmap(source) { bitmap ->
                    temporary = bitmap
                    throw error
                }
            }
            assertSame(error, result.exceptionOrNull())
            assertTrue(checkNotNull(temporary).isRecycled)
            assertFalse(source.isRecycled)
        } finally {
            source.recycle()
        }
    }

    @Test fun rejectsTooSmallInputWithoutInvokingDetector() {
        for ((width, height) in listOf(1 to 5, 5 to 1)) {
            val source = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
            try {
                assertNull(withArtworkFaceBitmap(source) { error("must not analyze") })
                assertFalse(source.isRecycled)
            } finally {
                source.recycle()
            }
        }
    }
}
