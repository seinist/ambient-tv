package com.ambient.tv.games.library

import java.util.concurrent.locks.ReentrantLock

/**
 * Only standalone reads are interruptible while waiting. Calls made by an existing
 * mutation owner keep the original reentrant behavior. No writer transaction is
 * abandoned solely because a waiting reader was cancelled.
 */
internal inline fun <T> ReentrantLock.withCatalogReadLock(block: () -> T): T {
    if (isHeldByCurrentThread) return block()
    lockInterruptibly()
    try {
        return block()
    } finally {
        unlock()
    }
}
