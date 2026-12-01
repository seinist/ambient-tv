package com.ambient.tv.util

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Serialized receiver control work without a permanently parked native thread per receiver.
 * No task is dropped or reordered when the worker retires; the executor starts another
 * worker on the next command. Use only for work that does not require thread identity.
 */
internal fun idleSerialExecutor(
    name: String,
    keepAliveMillis: Long = 30_000L,
): ThreadPoolExecutor = ThreadPoolExecutor(
    1, 1, keepAliveMillis, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(),
    { work -> Thread(work, name).apply { isDaemon = true } },
).apply { allowCoreThreadTimeOut(true) }
