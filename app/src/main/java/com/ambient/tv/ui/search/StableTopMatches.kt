package com.ambient.tv.ui.search

import java.util.PriorityQueue

/** Equivalent to a stable sortedWith(comparator).take(limit), with bounded match storage. */
internal fun <T> Sequence<T>.stableTopMatches(limit: Int, comparator: Comparator<in T>): List<T> {
    require(limit >= 0)
    if (limit == 0) return emptyList()
    // Small catalogs benefit from the ordinary stable sort instead of heap maintenance.
    val bufferLimit = maxOf(limit, 256)
    val initial = ArrayList<T>(minOf(bufferLimit, 64))
    val iterator = iterator()
    while (initial.size < bufferLimit && iterator.hasNext()) initial.add(iterator.next())
    if (!iterator.hasNext()) return initial.sortedWith(comparator).take(limit)

    // Earlier encounters win equal-key ties, exactly as with Kotlin's stable sort.
    val order = Comparator<IndexedValue<T>> { left, right ->
        val primary = comparator.compare(left.value, right.value)
        if (primary != 0) primary else left.index.compareTo(right.index)
    }
    val heap = PriorityQueue<IndexedValue<T>>(limit, order.reversed())
    fun admit(index: Int, value: T) {
        if (heap.size < limit) {
            heap.add(IndexedValue(index, value))
        } else if (comparator.compare(value, heap.peek()!!.value) < 0) {
            // A later equal-key item cannot displace an earlier one.
            heap.remove()
            heap.add(IndexedValue(index, value))
        }
    }
    initial.forEachIndexed(::admit)
    initial.clear()
    var index = bufferLimit
    while (iterator.hasNext()) admit(index++, iterator.next())
    return heap.sortedWith(order).map { it.value }
}
