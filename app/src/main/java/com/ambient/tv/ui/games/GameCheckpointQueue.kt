package com.ambient.tv.ui.games

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Match GameStorage's real namespace: local or RomM server, save key, and independent file kind. */
internal data class GameCheckpointTarget(val serverKey: String?, val saveKey: String, val part: Part) {
    enum class Part { SRAM, AUTO }
}

/** A reservation exists before native capture starts, so reopening also waits for that capture. */
internal class GameCheckpointTicket<T> internal constructor(private val result: CompletableFuture<T>) {
    val pending: Boolean get() = !result.isDone
    fun complete(value: T): Boolean = result.complete(value)
    fun fail(error: Throwable) { result.completeExceptionally(error) }
}

/**
 * Serial checkpoint persistence with bounded capture and read barriers. A late capture can
 * never overwrite a newer operation on the same file, but must still save unrelated files.
 * Target watermarks exist only while operations referencing that target are outstanding.
 */
internal class GameCheckpointQueue(
    private val writer: ExecutorService,
    private val captureTimeoutMs: Long = 8_000,
    private val barrierTimeoutMs: Long = 20_000,
    private val onFailure: (Throwable) -> Unit = {},
) {
    private class TargetState(var references: Int = 0, var applied: Long = 0)
    private val lock = Any()
    private var sequence = 0L
    private val states = HashMap<GameCheckpointTarget, TargetState>()
    private class Pending(val capture: CompletableFuture<*>?, val persisted: CompletableFuture<Unit> = CompletableFuture())
    private val pending = HashMap<Long, Pending>()
    private var failure: Throwable? = null

    init {
        require(captureTimeoutMs >= 0 && barrierTimeoutMs > 0)
    }

    private fun report(error: Throwable) {
        synchronized(lock) { if (failure == null) failure = error }
        runCatching { onFailure(error) }
    }

    // Called with lock held: sequence assignment and executor submission have one ordering.
    private fun retain(targets: Set<GameCheckpointTarget>): Long {
        require(targets.isNotEmpty())
        val number = Math.addExact(sequence, 1)
        sequence = number
        targets.forEach { states.getOrPut(it) { TargetState() }.references++ }
        return number
    }

    private fun release(number: Long, targets: Set<GameCheckpointTarget>) {
        val completed = synchronized(lock) {
            val operation = checkNotNull(pending.remove(number))
            targets.forEach { target ->
                val state = checkNotNull(states[target])
                if (--state.references == 0) states.remove(target)
            }
            operation.persisted
        }
        completed.complete(Unit)
    }

    private fun eligible(number: Long, targets: Set<GameCheckpointTarget>) = synchronized(lock) {
        targets.filterTo(linkedSetOf()) { number > checkNotNull(states[it]).applied }
    }

    private fun advance(number: Long, targets: Set<GameCheckpointTarget>) = synchronized(lock) {
        targets.forEach {
            val state = checkNotNull(states[it])
            state.applied = maxOf(state.applied, number)
        }
    }

    /** [select] omits files not present in the capture; omitted files do not fence older saves. */
    fun <T> reserve(
        targets: Set<GameCheckpointTarget>,
        select: ((T) -> Set<GameCheckpointTarget>)? = null,
        captureFailure: ((T) -> Throwable?)? = null,
        write: (T, Set<GameCheckpointTarget>) -> Unit,
    ): GameCheckpointTicket<T> {
        val owned = targets.toSet()
        val result = CompletableFuture<T>()
        synchronized(lock) {
            val number = retain(owned)
            pending[number] = Pending(result)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(captureTimeoutMs)
            fun finish(value: T?, error: Throwable?) {
                try {
                    if (error != null) report(error)
                    else {
                        @Suppress("UNCHECKED_CAST")
                        val captured = value as T
                        captureFailure?.invoke(captured)?.let(::report)
                        val selected = select?.invoke(captured) ?: owned
                        require(owned.containsAll(selected)) { "Unreserved checkpoint target" }
                        val active = eligible(number, selected)
                        if (active.isNotEmpty()) {
                            // Even a failed write may have partially changed its files. Do not
                            // let an older capture overwrite them after an ambiguous failure.
                            try { write(captured, active) } finally { advance(number, active) }
                        }
                    }
                } catch (error: Throwable) {
                    report(error)
                } finally {
                    release(number, owned)
                }
            }
            try {
                writer.execute {
                    val value = try {
                        result.get((deadline - System.nanoTime()).coerceAtLeast(0), TimeUnit.NANOSECONDS)
                    } catch (_: TimeoutException) {
                        // Free the writer, not the reservation. Late completion re-enters FIFO.
                        result.whenComplete { captured, error ->
                            try {
                                synchronized(lock) { writer.execute { finish(captured, error) } }
                            } catch (rejected: Throwable) {
                                report(rejected)
                                release(number, owned)
                            }
                        }
                        return@execute
                    } catch (error: Exception) {
                        result.completeExceptionally(error)
                        finish(null, error)
                        return@execute
                    }
                    finish(value, null)
                }
            } catch (rejected: Throwable) {
                result.completeExceptionally(rejected)
                release(number, owned)
                throw rejected
            }
        }
        return GameCheckpointTicket(result)
    }

    fun execute(target: GameCheckpointTarget, write: () -> Unit) {
        val owned = setOf(target)
        synchronized(lock) {
            val number = retain(owned)
            pending[number] = Pending(null)
            try {
                writer.execute {
                    try {
                        write()
                    } catch (error: Throwable) {
                        report(error)
                    } finally {
                        advance(number, owned)
                        release(number, owned)
                    }
                }
            } catch (rejected: Throwable) {
                release(number, owned)
                throw rejected
            }
        }
    }

    /** IO-only. A completed late capture may enqueue behind the first barrier: drain again
     * within the original timeout rather than incorrectly reporting that capture as unfinished.
     */
    fun awaitPendingWrites() {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(barrierTimeoutMs)
        fun waitFor(future: java.util.concurrent.Future<*>) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw TimeoutException("Previous game checkpoint IO timed out")
            future.get(remaining, TimeUnit.NANOSECONDS)
        }
        waitFor(synchronized(lock) { writer.submit {} })
        while (true) {
            val outstanding = synchronized(lock) {
                check(pending.values.none { it.capture?.isDone == false }) { "Previous game capture has not finished" }
                if (pending.isEmpty()) {
                    val error = failure
                    failure = null
                    if (error != null) throw IllegalStateException("Previous game checkpoint failed", error)
                    return
                }
                pending.values.map { it.persisted }.toTypedArray()
            }
            // Do not spin or park the writer while the late-completion callback is being queued.
            waitFor(CompletableFuture.allOf(*outstanding))
        }
    }
}
