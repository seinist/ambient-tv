package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/**
 * A callback with a fixed identity that always runs the latest composition's [block].
 *
 * For a local function of a composable handed to a child or an effect (`::seek`), pass
 * `@DontMemoize { seek(it) }` here instead of the function reference: the Compose compiler
 * memoizes a reference to a local function without the values that function captures, so the
 * child kept calling the first composition's copy. YouTube's debounced seek commit then still
 * checked the previous video's player after Next Up and dropped every seek.
 */
@Composable
fun <T> rememberLatestCallback(block: (T) -> Unit): (T) -> Unit {
    val latest = rememberUpdatedState(block)
    return remember { { value: T -> latest.value(value) } }
}

/** [rememberLatestCallback] for a callback without an argument. */
@Composable
fun rememberLatestAction(block: () -> Unit): () -> Unit {
    val latest = rememberUpdatedState(block)
    return remember { { latest.value() } }
}
