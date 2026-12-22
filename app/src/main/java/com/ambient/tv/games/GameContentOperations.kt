package com.ambient.tv.games

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class GameContentStage { CHECKING, DOWNLOADING, EXTRACTING, INDEXING, REMOVING }
internal data class GameContentProgress(val title: String, val stage: GameContentStage, val percent: Int? = null)
internal enum class GameContentOutcome { SUCCESS, CANCELLED, FAILED }
internal sealed interface GameContentOperationState {
    data object Idle : GameContentOperationState
    data class Running(val id: String, val title: String, val removing: Boolean, val progress: GameContentProgress) : GameContentOperationState
    data class Finished(val id: String, val title: String, val removing: Boolean,
                        val outcome: GameContentOutcome, val error: String? = null) : GameContentOperationState
}

/** One app-owned transfer, independent of the lifetime of the Settings composable. */
internal class GameContentOperations(private val scope: CoroutineScope) {
    private val lock = Any()
    private val mutable = MutableStateFlow<GameContentOperationState>(GameContentOperationState.Idle)
    val state = mutable.asStateFlow()
    private var active: Job? = null
    private var activeToken: Any? = null

    fun start(id: String, title: String, removing: Boolean,
              action: suspend ((GameContentProgress) -> Unit) -> Unit): Boolean = synchronized(lock) {
        if (active != null) return false
        val initial = GameContentOperationState.Running(id, title, removing,
            GameContentProgress(title, if (removing) GameContentStage.REMOVING else GameContentStage.CHECKING))
        val token = Any()
        activeToken = token
        var failure: Exception? = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action { progress ->
                    synchronized(lock) {
                        if (activeToken === token)
                            mutable.value = initial.copy(progress = progress)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Game content %s failed: %s", if (removing) "removal" else "installation", id)
                failure = error
            }
        }
        // Publish only after the cancel handle exists: StateFlow can resume an
        // unconfined observer synchronously, including a reentrant cancel/start.
        active = job
        mutable.value = initial
        job.invokeOnCompletion { cause ->
            synchronized(lock) {
                if (active === job) {
                    val error = cause ?: failure
                    val outcome = when (error) {
                        null -> GameContentOutcome.SUCCESS
                        is CancellationException -> GameContentOutcome.CANCELLED
                        else -> GameContentOutcome.FAILED
                    }
                    active = null
                    activeToken = null
                    mutable.value = GameContentOperationState.Finished(id, title, removing, outcome,
                        if (outcome == GameContentOutcome.FAILED) error?.localizedMessage ?: error?.javaClass?.simpleName else null)
                }
            }
        }
        job.start()
        true
    }

    fun cancel() { synchronized(lock) { active }?.cancel() }
    fun dismiss() {
        synchronized(lock) { if (active == null) mutable.value = GameContentOperationState.Idle }
    }
}
