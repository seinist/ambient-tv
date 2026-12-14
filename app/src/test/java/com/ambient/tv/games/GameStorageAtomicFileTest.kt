package com.ambient.tv.games

import android.app.Application
import androidx.core.util.AtomicFile
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * An independent legacy AndroidX writer and the current GameStorage reader at deterministic
 * write boundaries. Both paths use the actual app-owned save directory.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE, application = Application::class)
class GameStorageAtomicFileTest {
    @Test fun readerKeepsTheCompletePreviousSaveUntilCommit() {
        val storage = GameStorage(RuntimeEnvironment.getApplication())
        val file = File.createTempFile("atomic-test-", ".state", storage.savesDirectory)
        val previous = ByteArray(513) { (it * 7).toByte() }
        val replacement = ByteArray(1025) { (it * 11 + 9).toByte() }
        storage.write(file, previous)

        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        var committed = false
        try {
            out.write(replacement, 0, 97)
            out.flush()
            assertArrayEquals(previous, storage.read(file))

            out.write(replacement, 97, replacement.size - 97)
            out.flush()
            // Even a complete buffer is private until the transaction publishes it.
            assertArrayEquals(previous, storage.read(file))

            atomic.finishWrite(out)
            committed = true
            assertArrayEquals(replacement, storage.read(file))
        } finally {
            if (!committed) atomic.failWrite(out)
            file.delete()
        }
    }

    @Test fun abortingAPartialWritePreservesTheCompletePreviousSave() {
        val storage = GameStorage(RuntimeEnvironment.getApplication())
        val file = File.createTempFile("atomic-test-", ".state", storage.savesDirectory)
        val previous = ByteArray(513) { (it * 7).toByte() }
        storage.write(file, previous)

        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try {
            out.write(byteArrayOf(9, 8, 7))
            out.flush()
            assertArrayEquals(previous, storage.read(file))
        } finally {
            atomic.failWrite(out)
        }
        try { assertArrayEquals(previous, storage.read(file)) } finally { file.delete() }
    }
}
