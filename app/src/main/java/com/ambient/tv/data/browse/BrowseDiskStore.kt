package com.ambient.tv.data.browse

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Process
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow

/** Bounded, disposable display data. Neither credentials nor playback sources belong here. */
@Singleton
class BrowseDiskStore @Inject constructor(@ApplicationContext context: Context) {
    private val dispatcher = Executors.newSingleThreadExecutor { work ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); work.run() }, "browse-disk")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val database = object : SQLiteOpenHelper(context, com.ambient.tv.data.local.AppStorage.database(context, "browse-display-v1.db"), null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE entries (scope TEXT NOT NULL, key TEXT NOT NULL, part INTEGER NOT NULL, payload TEXT NOT NULL, bytes INTEGER NOT NULL, stamp INTEGER NOT NULL, PRIMARY KEY(scope,key,part))")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }.apply { if (!com.ambient.tv.data.local.AppStorage.writeAheadLogging(context, "browse-display-v1.db")) setWriteAheadLoggingEnabled(false) }
    private data class Pending(val scope: String, val key: String, val valid: () -> Boolean, val encode: () -> String)
    private val pending = linkedMapOf<Pair<String, String>, Pending>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val maintenance = BrowseDiskMaintenance()
    /** Set by [flush]: write queued snapshots now instead of waiting for an idle foreground. */
    private val flushing = MutableStateFlow(false)
    /** Snapshots above this are neither written nor read back (see [browsePayloadCharLimit]). */
    private val payloadCharLimit = browsePayloadCharLimit()

    init {
        scope.launch {
            for (ignored in signal) {
                // Debounce foreground writes so UI/rendering stay responsive. If the app
                // backgrounds during the debounce, flush queued Home snapshots promptly
                // before Android has a chance to reclaim this process.
                if (synchronized(pending) { pending.isEmpty() && !maintenance.pending }) continue
                BrowseWorkBudget.awaitForegroundWriteDebounce(flushing)
                BrowseWorkBudget.awaitIdleOr(flushing, allowWhenBackground = true)
                while (true) {
                    // A committed snapshot is already durable. If pruning is revoked,
                    // retry maintenance alone, never re-encode or re-stamp that snapshot.
                    try {
                        maintenance.runIfPending(::prune)
                    } catch (_: BrowseWritePaused) {
                        synchronized(pending) {
                            if (BrowseWorkBudget.foreground) flushing.value = false
                        }
                        signal.trySend(Unit)
                        break
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A persistent cache failure must not spin. A later write
                        // schedules another attempt, as with the previous policy.
                        maintenance.discardFailedAttempt()
                    }
                    val next = synchronized(pending) {
                        pending.entries.firstOrNull()?.let { pending.remove(it.key) }
                            ?: run { flushing.value = false; null }
                    }
                    if (next == null) break
                    if (!next.valid()) continue
                    try {
                        checkBrowseWriteBudget()
                        val payload = next.encode()
                        if (payload.length > payloadCharLimit || !next.valid()) continue
                        checkBrowseWriteBudget()
                        val db = database.writableDatabase
                        db.beginTransaction()
                        try {
                            db.delete("entries", "scope=? AND key=?", arrayOf(next.scope, next.key))
                            val stamp = System.currentTimeMillis()
                            var offset = 0
                            var part = 0
                            while (offset < payload.length) {
                                checkBrowseWriteBudget()
                                var end = minOf(offset + 32 * 1024, payload.length)
                                if (end < payload.length && payload[end - 1].isHighSurrogate() && payload[end].isLowSurrogate()) end--
                                val chunk = payload.substring(offset, end)
                                db.insertOrThrow("entries", null, ContentValues().apply {
                                    put("scope", next.scope); put("key", next.key); put("part", part); put("payload", chunk)
                                    put("bytes", chunk.toByteArray(Charsets.UTF_8).size); put("stamp", stamp)
                                })
                                offset = end
                                part++
                            }
                            checkBrowseWriteBudget()
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        maintenance.onCommit()
                    } catch (_: BrowseWritePaused) {
                        // Back in the foreground: the normal idle wait applies again.
                        // Rollback has already restored the old entry. Never overwrite a newer queued snapshot.
                        synchronized(pending) {
                            if (BrowseWorkBudget.foreground) flushing.value = false
                            if (pending.size < 256) pending.putIfAbsent(next.scope to next.key, next)
                        }
                        signal.trySend(Unit)
                        break
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A disposable cache failure must not break foreground loading.
                    } catch (_: OutOfMemoryError) {
                        // Encoding a huge snapshot on a small heap: skip it, it is only a cache.
                    }
                    // Yield between entries; encoding and SQLite never execute on the main thread.
                    delay(25)
                    if (!flushing.value && BrowseWorkBudget.foreground && !BrowseWorkBudget.idle()) {
                        signal.trySend(Unit)
                        break
                    }
                }
            }
        }
    }

    fun put(scope: String, key: String, valid: () -> Boolean, encode: () -> String) {
        synchronized(pending) {
            pending[scope to key] = Pending(scope, key, valid, encode)
            while (pending.size > 256) pending.remove(pending.keys.first())
        }
        signal.trySend(Unit)
    }

    /**
     * The Activity stopped: write every queued snapshot right away. Playback or input otherwise
     * defers writes, and a process killed in the background would lose the newest display state.
     */
    fun flush() {
        synchronized(pending) {
            if (pending.isEmpty() && !maintenance.pending) return
            flushing.value = true
        }
        signal.trySend(Unit)
    }

    suspend fun read(scope: String, key: String? = null): Map<String, String> =
        readMatching(scope, key?.let(::setOf))

    suspend fun readKeys(scope: String, keys: Set<String>): Map<String, String> =
        readMatching(scope, keys)

    /**
     * Every live key of [scope] with its stored size and age, newest first, without reading a
     * payload: lets a restore choose what fits on the heap before it reads anything.
     */
    suspend fun keyIndex(scope: String): List<BrowseKeyInfo> = withContext(dispatcher) {
        try {
            database.readableDatabase.rawQuery(
                "SELECT key,MAX(stamp),SUM(bytes) FROM entries WHERE scope=? AND stamp>? GROUP BY key ORDER BY MAX(stamp) DESC, key",
                arrayOf(scope, (System.currentTimeMillis() - RETENTION_MS).toString()),
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(BrowseKeyInfo(cursor.getString(0), cursor.getLong(1), cursor.getLong(2)))
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Prefixes use an indexed range. Exact keys are bound parameters, including arbitrary ids. */
    internal suspend fun readMatching(
        scope: String,
        keys: Set<String>?,
        prefixes: List<String> = emptyList(),
    ): Map<String, String> {
        val queued = android.os.SystemClock.elapsedRealtime()
        return withContext(dispatcher) {
            // Someone waits for this read (Home's saved shelves on a cold start): run it at
            // normal priority, not the background priority meant for deferred writes.
            val started = android.os.SystemClock.elapsedRealtime()
            Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            try {
                readOnDisk(scope, keys, prefixes)
            } finally {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                val done = android.os.SystemClock.elapsedRealtime()
                if (done - queued >= SLOW_READ_MS) timber.log.Timber.w(
                    "Browse disk read slow: scope=%s keys=%s prefixes=%d waited=%d ms read=%d ms",
                    scope, keys?.size ?: "all", prefixes.size, started - queued, done - started,
                )
            }
        }
    }

    private suspend fun readOnDisk(
        scope: String,
        keys: Set<String>?,
        prefixes: List<String>,
    ): Map<String, String> {
        return try {
            val parts = BrowsePayloadParts(payloadCharLimit)
            require(prefixes.all { it.endsWith(':') })
            // Bound *aggregate* restores before touching payload blobs. Scanning many individually
            // small snapshots used to monopolize the serial disk worker and exhaust the heap.
            // Single exact-key requests retain the full per-key limit (including UTF-8 data).
            val selected = if (keys?.size == 1 && prefixes.isEmpty()) keys else {
                val candidates = keyIndex(scope).filter { info ->
                    keys == null || info.key in keys || prefixes.any { info.key.startsWith(it) }
                }
                var room = payloadCharLimit.toLong() * 2
                candidates.filter { info ->
                    if (info.bytes < 0 || info.bytes > room) false
                    else { room -= info.bytes; true }
                }.mapTo(linkedSetOf()) { it.key }
            }
            val batches = selected.chunked(128)
            batches.forEach { batch ->
                currentCoroutineContext().ensureActive()
                val arguments = mutableListOf(scope, (System.currentTimeMillis() - RETENTION_MS).toString())
                arguments += batch
                val where = "scope=? AND stamp>? AND key IN (${batch.joinToString { "?" }})"
                database.readableDatabase.query(
                    "entries", arrayOf("key", "payload"), where, arguments.toTypedArray(),
                    null, null, "stamp DESC, key, part ASC",
                ).use { cursor ->
                    // Every part of a key comes from one query, and selected keys are unique
                    // even when an exact key also matched a prefix.
                    while (cursor.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val key = cursor.getString(0)
                        parts.add(key, cursor.getString(1))
                    }
                }
            }
            parts.assemble().also {
                // A previous process may have died after committing but before pruning.
                // Repair on idle after the first actual read, never open the DB eagerly
                // or hold up a successful cached response with maintenance.
                if (maintenance.onFirstRead()) signal.trySend(Unit)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyMap()
        } catch (_: OutOfMemoryError) {
            // Disposable display data: a snapshot too large for the heap right now is a cache
            // miss. The failed allocation never happened and the collected parts become garbage.
            emptyMap()
        }
    }

    fun remove(scope: String) {
        synchronized(pending) { pending.keys.removeAll { it.first == scope } }
        this.scope.launch { runBestEffort { database.writableDatabase.delete("entries", "scope=?", arrayOf(scope)) } }
    }

    @androidx.annotation.VisibleForTesting
    internal suspend fun closeForTest() {
        scope.coroutineContext[Job]?.cancelAndJoin()
        try {
            withContext(dispatcher) { database.close() }
        } finally {
            dispatcher.close()
        }
    }

    private fun prune() {
        checkBrowseWriteBudget()
        val db = database.writableDatabase
        db.delete("entries", "stamp<?", arrayOf((System.currentTimeMillis() - RETENTION_MS).toString()))
        // Single-item records (one per title ever opened or registered) are only an offline
        // fallback. Keep the most recent ones so they cannot crowd out list snapshots.
        checkBrowseWriteBudget()
        db.execSQL(
            "DELETE FROM entries WHERE key LIKE 'item:%' AND (scope,key) NOT IN " +
                "(SELECT scope,key FROM entries WHERE key LIKE 'item:%' GROUP BY scope,key ORDER BY MAX(stamp) DESC LIMIT $MAX_ITEM_RECORDS)",
        )
        pruneBrowseDiskByteBudget(db, 64L * 1024 * 1024, ::checkBrowseWriteBudget)
    }
    private companion object {
        const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        const val MAX_ITEM_RECORDS = 2_000
        /** A read this slow (queue wait included) is logged: Home's cold start waits for it. */
        const val SLOW_READ_MS = 2_000L
    }
}


/** One stored snapshot: its key, when it was written and its size in UTF-8 bytes. */
data class BrowseKeyInfo(val key: String, val stamp: Long, val bytes: Long)

/** Evict complete oldest snapshots, not individual chunks. The disk owner is serialized;
 * recheck the total inside each bounded transaction in case another connection wrote to it.
 * A revoked write budget rolls back only the current batch, not earlier complete batches.
 */
internal fun pruneBrowseDiskByteBudget(db: SQLiteDatabase, maxBytes: Long, checkBudget: () -> Unit) {
    require(maxBytes >= 0)
    fun totalBytes(): Long = db.rawQuery("SELECT COALESCE(SUM(bytes),0) FROM entries", null).use {
        it.moveToFirst()
        it.getLong(0)
    }

    checkBudget()
    // Common case: no extra write transaction for a cache already within its budget.
    var remaining = totalBytes() - maxBytes
    while (remaining > 0) {
        checkBudget()
        db.beginTransaction()
        try {
            checkBudget()
            remaining = totalBytes() - maxBytes
            if (remaining > 0) {
                val keys = ArrayList<Pair<String, String>>(64)
                db.rawQuery(
                    "SELECT scope,key,SUM(bytes) FROM entries GROUP BY scope,key " +
                        "ORDER BY MIN(stamp) ASC,scope,key LIMIT 64", null,
                ).use { cursor ->
                    while (remaining > 0 && cursor.moveToNext()) {
                        checkBudget()
                        keys += cursor.getString(0) to cursor.getString(1)
                        remaining -= cursor.getLong(2)
                    }
                }
                check(keys.isNotEmpty()) { "Browse cache byte budget has no eviction candidates" }
                // Close the grouping cursor before deleting rows from its source table.
                for ((scope, key) in keys) {
                    checkBudget()
                    check(db.delete("entries", "scope=? AND key=?", arrayOf(scope, key)) > 0)
                }
            }
            checkBudget()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
