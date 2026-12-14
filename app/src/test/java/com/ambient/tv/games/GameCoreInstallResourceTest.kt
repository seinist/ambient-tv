package com.ambient.tv.games

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GameCoreInstallResourceTest {
    private class TrackingInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        val closes = AtomicInteger()
        override fun close() { closes.incrementAndGet() }
    }

    private val core = GameCore("resource_fixture", "Resource fixture", "MIT")

    @Test fun earlySetupFailureClosesSourceExactlyOnce() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val blocked = File.createTempFile("blocked-core-root-", ".tmp")
        try {
            val context = object : ContextWrapper(base) {
                override fun getNoBackupFilesDir(): File = blocked
            }
            val manager = GameCoreManager(context, GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
            val source = TrackingInput(byteArrayOf(1, 2, 3))
            assertTrue(runCatching { manager.install(core, source, false, "local") }.exceptionOrNull() is IOException)
            assertEquals(1, source.closes.get())
        } finally { blocked.delete() }
    }

    @Test fun invalidRawAndZipInputsAreClosedExactlyOnce() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val zip = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { archive ->
                archive.putNextEntry(ZipEntry("resource_fixture_libretro.so"))
                archive.write(byteArrayOf(1, 2, 3))
                archive.closeEntry()
            }
        }.toByteArray()
        for ((bytes, zipped) in listOf(byteArrayOf(1, 2, 3) to false, zip to true)) {
            val source = TrackingInput(bytes)
            assertTrue(runCatching { manager.install(core, source, zipped, "local") }.isFailure)
            assertEquals(1, source.closes.get())
        }
    }

    @Test fun cancellationBeforeIoDispatchClosesSource() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val source = TrackingInput(byteArrayOf(1, 2, 3))
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            manager.install(core, source, false, "local")
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, source.closes.get())
    }
}
