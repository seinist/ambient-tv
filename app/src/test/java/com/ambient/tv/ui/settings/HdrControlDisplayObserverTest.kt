package com.ambient.tv.ui.settings

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.Display
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager

/** Real view/display callbacks; injected capabilities avoid assuming an emulator is physically HDR. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1920dp-h1080dp-land-mdpi")
class HdrControlDisplayObserverTest {
    private val sdr = HdrControlDisplayFacts()
    private val hdr = HdrControlDisplayFacts(true, true, 1.5f, 600f, true)

    @Test fun idleControlsReceiveDisplayChangesAndIgnoreEqualFacts() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { activity ->
            val root = FrameLayout(activity.get())
            val view = View(activity.get())
            activity.get().setContentView(root)
            root.addView(view)
            idle()
            val display = checkNotNull(view.display)
            var current = sdr
            val published = mutableListOf<HdrControlDisplayFacts>()
            val observer = HdrControlDisplayObserver(view, { published += it }) {
                if (it == null) sdr else current
            }
            observer.use {
                observer.start()
                assertEquals(listOf(sdr), published)
                current = hdr
                changeMode(display, 3840)
                assertEquals(listOf(sdr, hdr), published)
                changeMode(display, 2560)
                assertEquals(listOf(sdr, hdr), published)
                current = hdr.copy(ratio = 1.25f)
                changeMode(display, 1920)
                assertEquals(listOf(sdr, hdr, current), published)
            }
        }
    }

    @Test fun detachReattachAndCloseReleaseObservation() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { activity ->
            val root = FrameLayout(activity.get())
            val view = View(activity.get())
            activity.get().setContentView(root)
            root.addView(view)
            idle()
            val display = checkNotNull(view.display)
            var current = hdr
            var reads = 0
            val published = mutableListOf<HdrControlDisplayFacts>()
            val observer = HdrControlDisplayObserver(view, { published += it }) {
                reads++
                if (it == null) sdr else current
            }
            observer.use {
                observer.start()
                observer.start()
                assertEquals(listOf(hdr), published)
                root.removeView(view)
                idle()
                assertEquals(listOf(hdr, sdr), published)
                val detachedReads = reads
                current = hdr.copy(ratio = 2f)
                changeMode(display, 3840)
                observer.refresh() // active-video fallback must not resurrect a detached display
                assertEquals(detachedReads, reads)
                root.addView(view)
                idle()
                assertEquals(listOf(hdr, sdr, current), published)
                observer.close()
                val closedReads = reads
                root.removeView(view)
                root.addView(view)
                idle()
                changeMode(display, 1920)
                observer.refresh()
                assertEquals(closedReads, reads)
                assertEquals(3, published.size)
            }
        }
    }

    @Test fun removedDisplayCannotBeResurrectedByActiveVideoFallback() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { activity ->
            val view = View(activity.get())
            activity.get().setContentView(view)
            idle()
            val display = checkNotNull(view.display)
            val published = mutableListOf<HdrControlDisplayFacts>()
            val observer = HdrControlDisplayObserver(view, { published += it }) {
                if (it == null) sdr else hdr
            }
            observer.use {
                observer.start()
                assertEquals(listOf(hdr), published)
                // Model the delivery gap between removal notification and View display replacement.
                observer.onDisplayRemoved(display.displayId)
                observer.refresh()
                observer.onDisplayChanged(display.displayId)
                assertEquals(listOf(hdr, sdr), published)
                observer.onDisplayAdded(display.displayId)
                assertEquals(listOf(hdr, sdr, hdr), published)
            }
        }
    }

    @Test fun rawInvalidationIncludesEqualFactsAndFencesRemovedDisplayUntilAdded() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { activity ->
            val root = FrameLayout(activity.get())
            val view = View(activity.get())
            activity.get().setContentView(root)
            root.addView(view)
            idle()
            val display = checkNotNull(view.display)
            var signals = 0
            val published = mutableListOf<HdrControlDisplayFacts>()
            val observer = HdrControlDisplayObserver(view, { published += it }) {
                if (it == null) sdr else hdr
            }
            observer.onInvalidated = { signals++ }
            observer.use {
                assertNull(observer.currentDisplay())
                observer.start()
                assertEquals(display.displayId, observer.currentDisplay()?.displayId)
                val before = signals
                observer.onDisplayChanged(display.displayId)
                assertEquals(before + 1, signals)
                assertEquals(listOf(hdr), published)
                observer.onDisplayRemoved(display.displayId)
                assertNull(observer.currentDisplay())
                observer.refresh()
                assertNull(observer.currentDisplay())
                observer.onDisplayAdded(display.displayId)
                assertEquals(display.displayId, observer.currentDisplay()?.displayId)
                root.removeView(view)
                idle()
                assertNull(observer.currentDisplay())
                observer.close()
                val closed = signals
                observer.refresh()
                observer.onDisplayChanged(display.displayId)
                assertEquals(closed, signals)
            }
        }
    }

    @Test fun missingDisplayDoesNotInventHdrCapabilities() {
        assertEquals(sdr, readHdrControlDisplayFacts(null))
    }

    private fun changeMode(display: Display, width: Int) {
        val mode = ShadowDisplayManager.ModeBuilder.modeBuilder(display.mode.modeId)
            .setWidth(width).setHeight(1080).setRefreshRate(60f).build()
        ShadowDisplayManager.setSupportedModes(display.displayId, mode)
        idle()
        assertEquals(width, display.mode.physicalWidth)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
