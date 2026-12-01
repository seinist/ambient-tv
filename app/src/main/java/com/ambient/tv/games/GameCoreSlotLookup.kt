package com.ambient.tv.games

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** One operation's local observations, never a cache across installs, rollbacks or queries. */
internal class CoreSlotLookup<T>(
    directory: File,
    coreId: String,
    readInfo: (File) -> T?,
    validate: (File) -> Boolean,
) {
    val binary = File(directory, "${coreId}_libretro_android.so")
    val regular by lazy(LazyThreadSafetyMode.NONE) { Files.isRegularFile(binary.toPath(), NOFOLLOW_LINKS) }
    val info by lazy(LazyThreadSafetyMode.NONE) { readInfo(File(directory, "$coreId.json")) }
    val compatible by lazy(LazyThreadSafetyMode.NONE) { regular && validate(binary) }
}

/** Prefer a usable dedicated Buildbot slot, then a usable legacy slot, then owned damaged slots. */
internal fun <T> selectBuildbotCoreSlot(
    current: CoreSlotLookup<T>,
    legacy: () -> CoreSlotLookup<T>,
    owned: (CoreSlotLookup<T>) -> Boolean,
): CoreSlotLookup<T> {
    val currentOwned = current.regular && owned(current)
    if (currentOwned && current.compatible) return current
    val old = legacy()
    val oldOwned = old.regular && owned(old)
    if (oldOwned && old.compatible) return old
    return when {
        currentOwned -> current
        oldOwned -> old
        else -> current
    }
}
