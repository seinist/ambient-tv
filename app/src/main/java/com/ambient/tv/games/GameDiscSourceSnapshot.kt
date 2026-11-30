package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import java.io.IOException

/** Check an observed source snapshot before publishing a freshly staged disc graph.
 * A nonpositive listing size may mean unknown on SAF; it never permits an empty copy.
 * This is not an atomic remote snapshot and cannot detect same-size, same-mtime edits.
 */
internal fun requireDiscSourceSnapshot(expected: FileEntry, actual: FileEntry, copiedBytes: Long) {
    if (expected.directory || actual.directory || expected.sourceId != actual.sourceId ||
        expected.path != actual.path || expected.name != actual.name ||
        expected.size != actual.size || expected.modified != actual.modified ||
        copiedBytes <= 0L || (expected.size > 0L && copiedBytes != expected.size))
        throw IOException("Disc content changed while copying; rescan the source")
}
