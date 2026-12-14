package com.ambient.tv.games.metadata

/**
 * Bound conversion work and retained results independently. In particular an artwork search
 * must not convert every game after the global artwork limit is already satisfied.
 * The scan limit counts candidate records, including rejected records; a rejected record
 * does not consume the result budget. Preserve input and per-record result order.
 */
internal fun <T, R> boundedGameMetadataResults(
    records: Sequence<T>,
    scanLimit: Int,
    resultLimit: Int,
    convert: (T) -> Iterable<R>,
): List<R> {
    require(scanLimit >= 0 && resultLimit >= 0)
    if (scanLimit == 0 || resultLimit == 0) return emptyList()
    return buildList {
        for (record in records.take(scanLimit)) {
            for (result in convert(record)) {
                add(result)
                if (size == resultLimit) return@buildList
            }
        }
    }
}
