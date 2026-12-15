package com.ambient.tv.ui.player

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import com.ambient.tv.util.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The YouTube player hands its local seek functions to children and a debounce that keep the
 * first callback they got. After Next Up the same composable plays another video: the kept
 * callback must reach the new player, not the first one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LatestCallbackTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun keptCallbackRunsTheLatestCompositionsLocalFunction() {
        val player = mutableStateOf("first")
        val commits = mutableListOf<String>()
        var kept: ((Long) -> Unit)? = null
        val identities = mutableListOf<(Long) -> Unit>()
        rule.setContent {
            Host(player.value, commits) { callback ->
                identities += callback
                // Like YouTubeSeekCommit's debounce: started once, keeps what it got.
                LaunchedEffect(Unit) { kept = callback }
            }
        }
        rule.runOnIdle { kept!!(1_000L) }
        rule.runOnIdle { player.value = "next" }
        rule.runOnIdle { kept!!(2_000L) }

        assertEquals(listOf("first@1000", "next@2000"), commits)
        // A fixed identity: children taking it can still skip recomposition.
        assertSame(identities.first(), identities.last())
    }

    @Composable
    private fun Host(player: String, commits: MutableList<String>, child: @Composable ((Long) -> Unit) -> Unit) {
        fun commitSeek(target: Long) { commits += "$player@$target" }
        child(rememberLatestCallback(@DontMemoize { target: Long -> commitSeek(target) }))
    }
}
