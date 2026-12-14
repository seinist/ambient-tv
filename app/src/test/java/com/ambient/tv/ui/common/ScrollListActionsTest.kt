package com.ambient.tv.ui.common

import android.app.Application
import android.view.View
import androidx.compose.ui.focus.FocusRequester
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ScrollListActionsTest {
    @Test fun upFocusKeepsReverseRegistrationOrderAndWindowIsolation() {
        val actions = ScrollListActions()
        val view = View(RuntimeEnvironment.getApplication())
        val otherView = View(RuntimeEnvironment.getApplication())
        val order = mutableListOf<String>()
        fun register(owner: String, window: View, label: String) {
            actions.register(owner, window, FocusRequester()) {
                order.add(label)
                FocusRequester()
            }
        }
        register("a", view, "a")
        register("b", view, "b")
        register("other", otherView, "other")
        repeat(2) {
            order.clear()
            assertFalse(actions.requestUpFocus(view))
            assertEquals(listOf("b", "a"), order)
        }
        // Replacing an existing key updates its callback but does not move its priority.
        register("a", view, "a2")
        order.clear()
        assertFalse(actions.requestUpFocus(view))
        assertEquals(listOf("b", "a2"), order)
        actions.unregister("b")
        order.clear()
        assertFalse(actions.requestUpFocus(view))
        assertEquals(listOf("a2"), order)
    }

    @Test fun currentRequestRetainsSnapshotWhenCallbackRemovesTarget() {
        val actions = ScrollListActions()
        val view = View(RuntimeEnvironment.getApplication())
        val order = mutableListOf<String>()
        actions.register("first", view, FocusRequester()) {
            order.add("first")
            FocusRequester()
        }
        actions.register("last", view, FocusRequester()) {
            order.add("last")
            actions.unregister("first")
            FocusRequester()
        }
        assertFalse(actions.requestUpFocus(view))
        assertEquals(listOf("last", "first"), order)
        order.clear()
        assertFalse(actions.requestUpFocus(view))
        assertEquals(listOf("last"), order)
    }
}
