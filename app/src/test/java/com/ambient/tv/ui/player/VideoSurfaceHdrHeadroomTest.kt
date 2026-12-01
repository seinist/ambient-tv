package com.ambient.tv.ui.player

import android.app.Application
import android.content.Context
import android.view.SurfaceView
import com.ambient.tv.ui.display.UI_HDR_HEADROOM_CAP
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VideoSurfaceHdrHeadroomTest {
    private class RecordingSurface(context: Context) : SurfaceView(context) {
        val writes = mutableListOf<Float>()
        var failNext = false
        override fun setDesiredHdrHeadroom(desiredHeadroom: Float) {
            writes += desiredHeadroom
            if (failNext) {
                failNext = false
                error("injected platform failure")
            }
        }
    }

    @Test fun onlyChangedEffectiveRequestsReachEachSurface() {
        val first = RecordingSurface(RuntimeEnvironment.getApplication())
        val second = RecordingSurface(RuntimeEnvironment.getApplication())
        repeat(100) {
            first.applyUiHdrHeadroom(0f)
        }
        assertEquals(listOf(0f), first.writes)
        repeat(100) {
            first.applyUiHdrHeadroom(2f)
            first.applyUiHdrHeadroom(4f)
        }
        assertEquals(listOf(0f, 2f), first.writes)
        first.applyUiHdrHeadroom(1.5f)
        first.applyUiHdrHeadroom(Float.NaN)
        first.applyUiHdrHeadroom(1f)
        assertEquals(listOf(0f, 2f, 1.5f, 0f), first.writes)
        second.applyUiHdrHeadroom(2f)
        assertEquals(listOf(2f), second.writes)
    }

    @Test fun failedPlatformWriteIsNotCached() {
        val view = RecordingSurface(RuntimeEnvironment.getApplication())
        view.applyUiHdrHeadroom(0f)
        view.failNext = true
        assertTrue(runCatching { view.applyUiHdrHeadroom(2f) }.isFailure)
        // A failed setter may already have modified the native state. Returning
        // to the previously successful request must therefore perform a write.
        view.applyUiHdrHeadroom(0f)
        view.applyUiHdrHeadroom(2f)
        view.applyUiHdrHeadroom(2f)
        assertEquals(listOf(0f, 2f, 0f, 2f), view.writes)
    }

    @Test fun ratioOnlyChangesPreserveExistingVideoPlanePolicy() {
        for (ui in listOf(1.0001f, 1.25f, 1.9f, 2f, 4f)) {
            assertEquals(UI_HDR_HEADROOM_CAP, videoSurfaceHdrBudget(ui, false), 0f)
            assertEquals(0f, videoSurfaceHdrBudget(ui, true), 0f)
        }
        for (ui in listOf(-1f, 0f, 1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(0f, videoSurfaceHdrBudget(ui, false), 0f)
            assertEquals(0f, videoSurfaceHdrBudget(ui, true), 0f)
        }
    }
}
