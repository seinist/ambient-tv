package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackPollVisibilityTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun existingRendererLoopObservesReplacementLifecycleWithoutChangingItsStateReference() {
        lateinit var first: Owner
        lateinit var second: Owner
        rule.runOnUiThread {
            first = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
            second = Owner().apply { registry.currentState = Lifecycle.State.CREATED }
        }
        val owner = mutableStateOf<LifecycleOwner>(first)
        lateinit var observed: State<Boolean>
        rule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner.value) {
                val visible = rememberAppVisible()
                SideEffect { observed = visible }
                Box {}
            }
        }
        lateinit var original: State<Boolean>
        rule.runOnIdle {
            original = observed
            assertTrue(original.value)
            first.registry.currentState = Lifecycle.State.STARTED
        }
        rule.runOnIdle {
            assertTrue(original.value)
            owner.value = second
        }
        rule.runOnIdle {
            assertSame(original, observed)
            assertFalse(original.value)
            first.registry.currentState = Lifecycle.State.RESUMED
        }
        rule.runOnIdle {
            assertFalse(original.value)
            second.registry.currentState = Lifecycle.State.STARTED
        }
        rule.runOnIdle {
            assertTrue(original.value)
            second.registry.currentState = Lifecycle.State.CREATED
        }
        rule.runOnIdle { assertFalse(original.value) }
    }
}
