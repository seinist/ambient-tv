package com.ambient.tv.games.metadata

import java.io.IOException

/**
 * Keyset paging remains the guaranteed-progress lane. Visible cards can jump ahead through an
 * indexed lookup, with a focused card first in [prioritizedFileIds]. Only the next request is
 * reordered; an in-flight request is never cancelled/restarted by a focus change.
 *
 * The pending page, demand snapshot and ahead-attempt ledger are all bounded independently of
 * catalog size. After three promoted games, one ordinary game runs. When the 128-entry ahead
 * ledger fills, ordinary paging drains it before accepting more promotions. Attempts (including
 * invalid responses) are returned exactly once, so progress and partial failures cannot double.
 */
internal class GameMetadataBatchQueue<T>(
    private val fileId: (T) -> String,
    private val prioritizedFileIds: () -> List<String>,
    private val page: (afterFileId: String?, limit: Int) -> List<T>,
    private val find: (fileId: String, afterFileId: String?) -> T?,
    private val pageSize: Int = 64,
    private val maxAhead: Int = 128,
    private val priorityBurst: Int = 3,
) {
    private val pending = ArrayDeque<T>()
    private val attemptedAhead = java.util.TreeSet<String>()
    private var after: String? = null
    private var promotedInRow = 0
    private var lastPriorities = emptyList<String>()
    private val unavailable = hashSetOf<String>()

    init { require(pageSize > 0 && maxAhead > 0 && priorityBurst > 0) }

    fun next(checkActive: () -> Unit = {}): T? {
        checkActive()
        val requested = prioritizedFileIds()
        checkActive()
        // lastPriorities owns a bounded snapshot; never retain the caller's mutable list.
        val priorities = if (requested == lastPriorities) lastPriorities else
            requested.asSequence().filter(String::isNotBlank).distinct().take(maxAhead).toList()
        checkActive()
        if (priorities != lastPriorities) {
            lastPriorities = priorities
            unavailable.clear()
        }
        if (promotedInRow < priorityBurst && attemptedAhead.size < maxAhead) {
            for (id in priorities) {
                checkActive()
                // Catalog file IDs use the same stable ASCII order as the keyset query.
                if (after?.let { id <= it } == true || id in attemptedAhead || id in unavailable) continue
                val game = find(id, after)
                checkActive()
                if (game == null) {
                    // A Home/RomM card or another folder is not retried on every batch item.
                    unavailable += id
                    continue
                }
                val returnedId = fileId(game)
                checkActive()
                if (returnedId != id) throw IOException("Metadata priority lookup returned a different file ID")
                attemptedAhead += id
                promotedInRow++
                return game
            }
        }
        checkActive()
        promotedInRow = 0
        while (true) {
            checkActive()
            if (pending.isEmpty()) {
                val rows = page(after, pageSize)
                checkActive()
                if (rows.size > pageSize) throw IOException("Metadata page exceeds requested size")
                // Validate the entire page before advancing the cursor or consuming any row.
                var previous = after
                for (row in rows) {
                    checkActive()
                    val id = fileId(row)
                    checkActive()
                    if (id.isBlank() || previous?.let { id <= it } == true)
                        throw IOException("Metadata page does not advance in file ID order")
                    previous = id
                }
                checkActive()
                pending.addAll(rows)
                if (pending.isEmpty()) return null
            }
            val game = pending.first()
            val id = fileId(game)
            checkActive()
            pending.removeFirst()
            after = id
            val alreadyAttempted = attemptedAhead.remove(id)
            // A promoted ROM may have been removed since it was processed. It must not occupy
            // the bounded ledger forever merely because no sequential row now exists for it.
            while (attemptedAhead.isNotEmpty() && attemptedAhead.first() < id)
                attemptedAhead.pollFirst()
            if (!alreadyAttempted) return game
        }
    }
}
