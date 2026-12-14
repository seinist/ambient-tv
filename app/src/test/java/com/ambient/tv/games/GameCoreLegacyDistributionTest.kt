package com.ambient.tv.games

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GameCoreLegacyDistributionTest {
    private fun elf(marker: Int, abi: String?): ByteArray =
        ByteBuffer.allocate(160).order(ByteOrder.LITTLE_ENDIAN).run {
            val is64 = abi == null || abi in setOf("arm64-v8a", "x86_64")
            val machine = when (abi) {
                "armeabi-v7a" -> 40
                "x86" -> 3
                "x86_64" -> 62
                else -> 183
            }
            put(byteArrayOf(127, 69, 76, 70, if (is64) 2 else 1, 1, 1))
            putShort(16, 3); putShort(18, machine.toShort())
            if (is64) {
                putLong(32, 64); putShort(54, 56); putShort(56, 1)
                // Nonempty PT_LOAD covering the file (p_filesz/p_memsz), 16 KiB aligned.
                putInt(64, 1); putLong(96, 160); putLong(104, 160); putLong(112, 16384)
            } else {
                putInt(28, 52); putShort(42, 32); putShort(44, 1)
                putInt(52, 1); putInt(68, 160); putInt(72, 160); putInt(80, 16384)
            }
            put(150, marker.toByte())
            array()
        }

    @Test fun historicalSlotIsPreservedButNeverDownloadedOrRelabeled() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("legacy_profile_fixture", "Legacy profile fixture", "MIT")
        val legacy = GameCoreSource.HOTPATHS
        val current = GameCoreSource.OPTIMIZED
        val oldOrigin = GameCoreManager.SOURCE_EXPERIMENT_PREFIX + "core-experiments-core-hotpaths--test"
        val newOrigin = GameCoreManager.SOURCE_EXPERIMENT_PREFIX + "core-experiments-optimized--test"
        try {
            val old = elf(1, manager.abi)
            manager.install(core, old.inputStream(), false, oldOrigin, legacy)
            assertArrayEquals(old, manager.installed(core, legacy)!!.readBytes())
            assertEquals(oldOrigin, manager.info(core, legacy)!!.origin)
            assertNull(manager.installed(core, current))
            assertEquals(current, legacy.publicReplacement())
            for (source in GameCoreSource.entries.filter { it !in GameCoreSource.regular }) {
                val error = runCatching { manager.download(core, source) {} }.exceptionOrNull()
                assertTrue(error is GameCoreIncompatibleException)
                assertEquals("Legacy core profile is not downloadable", error?.message)
            }

            val replacement = elf(2, manager.abi)
            manager.install(core, replacement.inputStream(), false, newOrigin, current)
            assertArrayEquals(old, manager.installed(core, legacy)!!.readBytes())
            assertArrayEquals(replacement, manager.installed(core, current)!!.readBytes())
            assertEquals(oldOrigin, manager.info(core, legacy)!!.origin)
            assertEquals(newOrigin, manager.info(core, current)!!.origin)
            assertNotEquals(manager.file(core, legacy), manager.file(core, current))
            if (manager.abi != null) {
                assertEquals(current, manager.installedPreferredSource(core, legacy))
                assertEquals(current, manager.resolvePreferredSource(core, legacy))
            }
        } finally {
            manager.remove(core, legacy)
            manager.remove(core, current)
        }
    }
}
