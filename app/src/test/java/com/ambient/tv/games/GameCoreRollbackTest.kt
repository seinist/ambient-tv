package com.ambient.tv.games

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class GameCoreRollbackTest {
    private fun elf(marker: Int, abi: String? = "arm64-v8a"): ByteArray =
        ByteBuffer.allocate(0x90).order(ByteOrder.LITTLE_ENDIAN).run {
            val is64 = abi in setOf("arm64-v8a", "x86_64")
            val machine = when (abi) {
                "arm64-v8a" -> 183
                "armeabi-v7a" -> 40
                "x86_64" -> 62
                "x86" -> 3
                else -> 183
            }
            put(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(),
                (if (is64) 2 else 1).toByte(), 1, 1))
            putShort(0x10, 3) // ET_DYN
            putShort(0x12, machine.toShort())
            if (is64) {
                putLong(0x20, 0x40)
                putShort(0x36, 0x38)
                putShort(0x38, 1)
                putInt(0x40, 1)
                putLong(0x40 + 0x20, capacity().toLong()) // p_filesz
                putLong(0x40 + 0x28, capacity().toLong()) // p_memsz
                putLong(0x40 + 0x30, 16_384)
            } else {
                putInt(0x1c, 0x34)
                putShort(0x2a, 0x20)
                putShort(0x2c, 1)
                putInt(0x34, 1)
                putInt(0x34 + 0x10, capacity()) // p_filesz
                putInt(0x34 + 0x14, capacity()) // p_memsz
                putInt(0x34 + 0x1c, 16_384)
            }
            put(0x78, marker.toByte())
            array()
        }

    @Test fun aCoreUpgradeKeepsOnePreviousBuildForRollback() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("rollback_test", "Rollback fixture", "MIT")
        manager.remove(core)
        val old = elf(4, manager.abi)
        val replacement = elf(5, manager.abi)
        try {
            manager.install(core, old.inputStream(), zipped = false, origin = "test-one")
            assertFalse(manager.canRollback(core))
            manager.install(core, replacement.inputStream(), zipped = false, origin = "test-two")
            assertTrue(manager.canRollback(core))
            assertArrayEquals(replacement, manager.installed(core)!!.readBytes())
            assertTrue(manager.rollback(core))
            assertArrayEquals(old, manager.installed(core)!!.readBytes())
            assertFalse(manager.canRollback(core))
            assertTrue(manager.info(core)!!.origin == "test-one")
        } finally {
            manager.remove(core)
        }
    }
    @Test fun experimentalCoresKeepSeparateRollbackAndStableFiles() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("profile_fixture", "Profile fixture", "MIT")
        val profile = GameCoreSource.HOTPATHS
        try {
            val stable = elf(1, manager.abi)
            val candidate = elf(2, manager.abi)
            manager.install(core, stable.inputStream(), false, "stable")
            val origin = "${GameCoreManager.SOURCE_EXPERIMENT_PREFIX}core-experiments-core-hotpaths--"
            manager.install(core, candidate.inputStream(), false, "${origin}1", profile)
            manager.install(core, elf(3, manager.abi).inputStream(), false, "${origin}2", profile)
            assertTrue(manager.rollback(core, profile))
            assertArrayEquals(candidate, manager.installed(core, profile)!!.readBytes())
            assertArrayEquals(stable, manager.installed(core)!!.readBytes())
            assertFalse(manager.canRollback(core))
            manager.remove(core, profile)
            assertTrue(manager.installed(core, profile) == null)
            assertArrayEquals(stable, manager.installed(core)!!.readBytes())
        } finally {
            manager.remove(core, profile)
            manager.remove(core)
        }
    }

    @Test fun originalAndSignedSourcesHaveIndependentBinariesAndRollback() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("source_fixture", "Source fixture", "MIT")
        val signed = GameCoreSource.AMBIENT
        val buildbot = GameCoreSource.BUILDBOT
        val original = elf(1, manager.abi)
        val signedBinary = elf(2, manager.abi)
        try {
            manager.install(core, original.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT)
            assertTrue(manager.installed(core, buildbot) != null)
            assertTrue(manager.installed(core, signed) == null)
            manager.install(core, signedBinary.inputStream(), false, "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-2", signed)
            assertArrayEquals(signedBinary, manager.installed(core, signed)!!.readBytes())
            assertArrayEquals(original, manager.installed(core, buildbot)!!.readBytes())
            manager.install(core, elf(3, manager.abi).inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, buildbot)
            assertFalse(manager.canRollback(core, signed))
            assertTrue(manager.rollback(core, buildbot))
            assertArrayEquals(original, manager.installed(core, buildbot)!!.readBytes())
            assertArrayEquals(signedBinary, manager.installed(core, signed)!!.readBytes())
            manager.remove(core, buildbot)
            assertTrue(manager.installed(core, buildbot) == null)
            assertTrue(manager.installed(core, signed) != null)
        } finally {
            manager.remove(core, buildbot)
            manager.remove(core)
        }
    }

    @Test fun existingSharedBuildbotInstallIsMigratedBeforeSignedReplacement() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("legacy_source_fixture", "Legacy source", "MIT")
        val original = elf(1, manager.abi)
        try {
            // Simulate the layout written before original builds had their own directory.
            manager.install(core, original.inputStream(), false, "old-file")
            java.io.File(manager.file(core).parentFile, "${core.id}.json").writeText(
                """{"origin":"buildbot","installedAt":1}""")
            assertArrayEquals(original, manager.installed(core, GameCoreSource.BUILDBOT)!!.readBytes())
            manager.install(core, elf(2, manager.abi).inputStream(), false,
                "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-2", GameCoreSource.AMBIENT)
            assertArrayEquals(original, manager.installed(core, GameCoreSource.BUILDBOT)!!.readBytes())
            assertTrue(manager.installed(core, GameCoreSource.AMBIENT) != null)
        } finally {
            manager.remove(core, GameCoreSource.BUILDBOT)
            manager.remove(core)
        }
    }

    @Test fun legacyBuildbotRollbackCannotReplaceSignedActiveCore() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("legacy_rollback_source", "Legacy rollback", "MIT")
        val original = elf(1, manager.abi)
        val signed = elf(2, manager.abi)
        val buildbot = GameCoreSource.BUILDBOT
        try {
            manager.install(core, original.inputStream(), false, "legacy")
            manager.install(core, signed.inputStream(), false, "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-2", GameCoreSource.AMBIENT)
            java.io.File(manager.file(core).parentFile, "${core.id}.previous.json").writeText(
                """{"origin":"buildbot","installedAt":1}""")
            assertFalse(manager.canRollback(core, GameCoreSource.AUTO))
            assertTrue(manager.canRollback(core, buildbot))
            assertTrue(manager.rollback(core, buildbot))
            assertArrayEquals(original, manager.installed(core, buildbot)!!.readBytes())
            assertArrayEquals(signed, manager.installed(core, GameCoreSource.AMBIENT)!!.readBytes())
        } finally {
            manager.remove(core, buildbot)
            manager.remove(core)
        }
    }

    @Test fun migratedPreviousBuildIsVisibleWhileActiveBuildStillUsesLegacySlot() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("split_buildbot_rollback_fixture", "Split Buildbot rollback", "MIT")
        val source = GameCoreSource.BUILDBOT
        val previous = elf(1, manager.abi)
        val active = elf(2, manager.abi)
        try {
            manager.install(core, previous.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, source)
            manager.install(core, active.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, source)
            val migrated = manager.file(core, source)
            val legacy = manager.file(core)
            java.nio.file.Files.move(migrated.toPath(), legacy.toPath())
            java.nio.file.Files.move(java.io.File(migrated.parentFile, "${core.id}.json").toPath(),
                java.io.File(legacy.parentFile, "${core.id}.json").toPath())
            assertArrayEquals(active, manager.installed(core, source)!!.readBytes())
            assertTrue(manager.file(core, source) == legacy)
            assertTrue(manager.canRollback(core, source))
            assertTrue(manager.rollback(core, source))
            assertArrayEquals(previous, manager.installed(core, source)!!.readBytes())
            assertTrue(manager.file(core, source) == migrated)
            assertFalse(manager.canRollback(core, source))
            assertFalse(legacy.exists())
        } finally {
            manager.remove(core, source)
            manager.remove(core)
        }
    }

    @Test fun autoRollbackRejectsObstructedMetadataButSupportsMissingLegacyMetadata() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("rollback_metadata_slot_fixture", "Rollback metadata slot", "MIT")
        val previous = elf(1, manager.abi)
        val active = elf(2, manager.abi)
        val directory = manager.file(core).parentFile
        val oldInfo = java.io.File(directory, "${core.id}.previous.json")
        val currentInfo = java.io.File(directory, "${core.id}.json")
        val previousFile = java.io.File(directory, "${core.id}_libretro_android.previous.so")
        try {
            manager.install(core, previous.inputStream(), false, "old")
            manager.install(core, active.inputStream(), false, "new")
            assertTrue(oldInfo.delete())
            assertTrue(oldInfo.mkdir())
            java.io.File(oldInfo, "keep").writeText("marker")
            assertFalse(manager.canRollback(core))
            assertFalse(manager.rollback(core))
            assertArrayEquals(active, manager.file(core).readBytes())
            assertArrayEquals(previous, previousFile.readBytes())
            assertTrue(oldInfo.deleteRecursively())
            assertTrue(manager.canRollback(core)) // Metadata-free old AUTO installs still work.
            assertTrue(currentInfo.delete())
            assertTrue(currentInfo.mkdir())
            java.io.File(currentInfo, "keep").writeText("marker")
            assertFalse(manager.rollback(core))
            assertTrue(java.io.File(currentInfo, "keep").isFile)
            assertArrayEquals(active, manager.file(core).readBytes())
            assertArrayEquals(previous, previousFile.readBytes())
            assertTrue(currentInfo.deleteRecursively())
            val unrelated = java.io.File(directory, "unrelated.json").apply { writeText("keep") }
            try {
                java.nio.file.Files.createSymbolicLink(oldInfo.toPath(), unrelated.toPath())
                assertFalse(manager.canRollback(core))
                assertFalse(manager.rollback(core))
                assertEquals("keep", unrelated.readText())
                java.nio.file.Files.delete(oldInfo.toPath())
                assertTrue(manager.rollback(core))
                assertArrayEquals(previous, manager.installed(core)!!.readBytes())
            } finally { unrelated.delete() }
        } finally {
            if (oldInfo.isDirectory) oldInfo.deleteRecursively()
            if (currentInfo.isDirectory) currentInfo.deleteRecursively()
            manager.remove(core)
        }
    }

    @Test fun failedAtomicRollbackPreservesThePreviousCore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("rollback_failure_test", "Rollback error fixture", "MIT")
        manager.remove(core)
        val old = elf(7, manager.abi)
        try {
            manager.install(core, old.inputStream(), zipped = false, origin = "old")
            manager.install(core, elf(8, manager.abi).inputStream(), zipped = false, origin = "new")
            val active = manager.file(core)
            assertTrue(active.delete())
            assertTrue(active.mkdir())
            java.io.File(active, "block-rename").writeText("marker")
            assertFalse(manager.rollback(core))
            assertTrue(java.io.File(active, "block-rename").isFile)
            assertTrue(manager.canRollback(core))
            assertArrayEquals(old,
                java.io.File(active.parentFile, "${core.id}_libretro_android.previous.so").readBytes())
        } finally {
            manager.file(core).deleteRecursively()
            manager.remove(core)
        }
    }

    @Test fun mismatchedAbiOrWrongZipCoreCannotBeInstalled() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("core_import_test", "test", "MIT")
        try {
            val binary = java.io.File.createTempFile("wrong-abi-", ".so")
            try {
                binary.writeBytes(elf(7, "arm64-v8a"))
                assertTrue(runCatching {
                    GameCoreManager.checkElf(binary, 16_384, "x86")
                }.exceptionOrNull() is GameCoreIncompatibleException)
            } finally { binary.delete() }

            val archive = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(archive).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("unrelated_libretro_android.so"))
                zip.write(elf(8, manager.abi))
                zip.closeEntry()
            }
            assertTrue(runCatching {
                manager.install(core, archive.toByteArray().inputStream(), zipped = true, origin = "bad-zip")
            }.exceptionOrNull() is GameCoreIncompatibleException)
            assertFalse(manager.installed(core)?.isFile == true)
        } finally { manager.remove(core) }
    }

@Test fun allCatalogCoresHaveIndependentInstallSlotsAndPublicProfiles() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val initialIds = setOf("prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv", "virtualjaguar", "opera",
            "vecx", "o2em", "gearcoleco")
        val registered = GameSystems.cores
        assertTrue(registered.map { it.id }.toSet().containsAll(initialIds))
        for (core in registered) {
            fun expectedSources(targetAbi: String, a57: Boolean): List<GameCoreSource> {
                if (core.supportedAbis.isNotEmpty() && targetAbi !in core.supportedAbis) return emptyList()
                return buildList {
                    if (targetAbi == "arm64-v8a") {
                        if (a57) add(GameCoreSource.OPTIMIZED_A57)
                    }
                    add(GameCoreSource.OPTIMIZED)
                    add(GameCoreSource.AMBIENT)
                    add(GameCoreSource.BUILDBOT)
                }
            }
            for (targetAbi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                for (a57 in listOf(false, true)) {
                    assertTrue(core.id + " " + targetAbi,
                        GameCoreResolver.builds(core, targetAbi, GameCoreStrategy.PERFORMANCE, a57) ==
                            expectedSources(targetAbi, a57))
                }
            }
            // On a JVM with no reported Android ABI, exercise the generic install slots.
            val sources = manager.abi?.let { expectedSources(it, true) }
                ?: listOf(GameCoreSource.AMBIENT, GameCoreSource.OPTIMIZED, GameCoreSource.BUILDBOT)
            try {
                for ((index, source) in sources.withIndex()) {
                    val origin = when (source) {
                        GameCoreSource.AMBIENT -> GameCoreManager.SOURCE_AMBIENT_PREFIX + "cores-test"
                        GameCoreSource.BUILDBOT -> GameCoreManager.SOURCE_BUILDBOT
                        else -> GameCoreManager.SOURCE_EXPERIMENT_PREFIX + "core-experiments-" + source.experimentalProfile + "--test"
                    }
                    val binary = elf(index + 1, manager.abi)
                    manager.install(core, binary.inputStream(), false, origin, source)
                    assertArrayEquals(binary, manager.installed(core, source)!!.readBytes())
                }
                assertTrue(sources.map { manager.file(core, it).absolutePath }.distinct().size == sources.size)
                for ((index, source) in sources.withIndex()) {
                    assertArrayEquals(elf(index + 1, manager.abi), manager.installed(core, source)!!.readBytes())
                }
            } finally {
                for (source in sources) manager.remove(core, source)
            }
        }
    }


    @Test fun damagedInstalledCoreIsNotReusableButCanBeRemoved() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("invalid_installed_fixture", "Invalid fixture", "MIT")
        val source = GameCoreSource.OPTIMIZED
        val origin = GameCoreManager.SOURCE_EXPERIMENT_PREFIX + "core-experiments-optimized--test"
        try {
            manager.install(core, elf(1, manager.abi).inputStream(), false, origin, source)
            val active = manager.file(core, source)
            assertTrue(manager.installed(core, source) != null)
            assertTrue(active.setWritable(true))
            active.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(manager.installed(core, source) == null)
            manager.remove(core, source)
            assertFalse(active.exists())
        } finally {
            manager.remove(core, source)
        }
    }

    @Test fun incompatibleLegacyBuildbotSlotDoesNotBlockNewSignedInstall() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("invalid_legacy_fixture", "Invalid legacy fixture", "MIT")
        try {
            manager.install(core, elf(1, manager.abi).inputStream(), false, "local")
            val legacy = manager.file(core)
            java.io.File(legacy.parentFile, "${core.id}.json").writeText(
                """{"origin":"buildbot","installedAt":1}""")
            assertTrue(legacy.setWritable(true))
            legacy.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(manager.installed(core, GameCoreSource.BUILDBOT) == null)
            val replacement = elf(2, manager.abi)
            manager.install(core, replacement.inputStream(), false,
                GameCoreManager.SOURCE_AMBIENT_PREFIX + "cores-test", GameCoreSource.AMBIENT)
            assertArrayEquals(replacement, manager.installed(core, GameCoreSource.AMBIENT)!!.readBytes())
            assertTrue(manager.installed(core, GameCoreSource.BUILDBOT) == null)
            manager.remove(core, GameCoreSource.BUILDBOT)
            assertFalse(manager.file(core, GameCoreSource.BUILDBOT).exists())
        } finally {
            manager.remove(core, GameCoreSource.BUILDBOT)
            manager.remove(core)
        }
    }

    @Test fun corruptedRollbackIsNotOffered() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("invalid_previous_fixture", "Invalid previous fixture", "MIT")
        try {
            manager.install(core, elf(1, manager.abi).inputStream(), false, "old")
            val replacement = elf(2, manager.abi)
            manager.install(core, replacement.inputStream(), false, "new")
            val previous = java.io.File(manager.file(core).parentFile, "${core.id}_libretro_android.previous.so")
            assertTrue(manager.canRollback(core))
            assertTrue(previous.setWritable(true))
            previous.writeBytes(byteArrayOf(1, 2, 3))
            assertFalse(manager.canRollback(core))
            assertFalse(manager.rollback(core))
            assertArrayEquals(replacement, manager.installed(core)!!.readBytes())
        } finally {
            manager.remove(core)
        }
    }

    @Test fun usableLegacyCoreWinsOverDamagedMigratedSlot() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("recover_legacy_fixture", "Recover legacy fixture", "MIT")
        val source = GameCoreSource.BUILDBOT
        val good = elf(7, manager.abi)
        try {
            manager.install(core, elf(1, manager.abi).inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, source)
            val bad = manager.file(core, source)
            assertTrue(bad.setWritable(true))
            bad.writeBytes(byteArrayOf(1, 2, 3))
            val shared = manager.file(core)
            shared.writeBytes(good)
            java.io.File(shared.parentFile, "${core.id}.json").writeText(
                """{"origin":"buildbot","installedAt":1}""")
            assertArrayEquals(good, manager.installed(core, source)!!.readBytes())
            assertEquals(shared, manager.file(core, source))
            assertEquals(1L, manager.info(core, source)!!.installedAt)
            manager.install(core, elf(8, manager.abi).inputStream(), false,
                GameCoreManager.SOURCE_AMBIENT_PREFIX + "cores-test", GameCoreSource.AMBIENT)
            assertArrayEquals(good, manager.installed(core, source)!!.readBytes())
            assertTrue(manager.file(core, source).absolutePath == bad.absolutePath)
            assertEquals(1L, manager.info(core, source)!!.installedAt)
            assertEquals(GameCoreManager.SOURCE_BUILDBOT, manager.info(core, source)!!.origin)
            assertTrue(manager.installed(core, GameCoreSource.AMBIENT) != null)
        } finally {
            manager.remove(core, source)
            manager.remove(core)
        }
    }

    @Test fun replacingCorruptActiveCorePreservesLastCompatibleRollback() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("recover_previous_fixture", "Recover previous fixture", "MIT")
        val source = GameCoreSource.OPTIMIZED
        val origin = GameCoreManager.SOURCE_EXPERIMENT_PREFIX + "core-experiments-optimized--"
        val good = elf(7, manager.abi)
        val new = elf(9, manager.abi)
        try {
            manager.install(core, good.inputStream(), false, origin + "1", source)
            manager.install(core, elf(8, manager.abi).inputStream(), false, origin + "2", source)
            val active = manager.file(core, source)
            assertTrue(active.setWritable(true))
            active.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(manager.installed(core, source) == null)
            assertTrue(manager.canRollback(core, source))

            manager.install(core, new.inputStream(), false, origin + "3", source)
            assertArrayEquals(new, manager.installed(core, source)!!.readBytes())
            assertTrue(manager.rollback(core, source))
            assertArrayEquals(good, manager.installed(core, source)!!.readBytes())
            assertTrue(manager.info(core, source)!!.origin == origin + "1")
        } finally {
            manager.remove(core, source)
        }
    }

    @Test fun invalidReplacementLeavesCompatibleRollbackIntact() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("invalid_replacement_fixture", "Invalid replacement fixture", "MIT")
        val good = elf(4, manager.abi)
        try {
            manager.install(core, good.inputStream(), false, "good")
            manager.install(core, elf(5, manager.abi).inputStream(), false, "active")
            assertTrue(manager.file(core).setWritable(true))
            manager.file(core).writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(runCatching {
                manager.install(core, byteArrayOf(1, 2, 3).inputStream(), false, "bad")
            }.isFailure)
            assertTrue(manager.rollback(core))
            assertArrayEquals(good, manager.installed(core)!!.readBytes())
        } finally {
            manager.remove(core)
        }
    }

    @Test fun obstructedPreviousMetadataDoesNotConsumeActiveOrRollbackBinary() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        val core = GameCore("metadata_obstruction_fixture", "Metadata obstruction", "MIT")
        val old = elf(1, manager.abi)
        val current = elf(2, manager.abi)
        val active = manager.file(core)
        val previous = java.io.File(active.parentFile, "${core.id}_libretro_android.previous.so")
        val oldInfo = java.io.File(active.parentFile, "${core.id}.previous.json")
        try {
            manager.install(core, old.inputStream(), false, "old")
            manager.install(core, current.inputStream(), false, "current")
            val metadata = oldInfo.readText()
            assertTrue(oldInfo.delete())
            assertTrue(oldInfo.mkdir())
            java.io.File(oldInfo, "obstruction").writeText("keep")
            assertTrue(runCatching {
                manager.install(core, elf(3, manager.abi).inputStream(), false, "replacement")
            }.isFailure)
            assertArrayEquals(current, manager.installed(core)!!.readBytes())
            assertArrayEquals(old, previous.readBytes())
            assertTrue(java.io.File(oldInfo, "obstruction").isFile)
            oldInfo.deleteRecursively()
            oldInfo.writeText(metadata)
            assertTrue(manager.rollback(core))
            assertArrayEquals(old, manager.installed(core)!!.readBytes())
        } finally {
            if (oldInfo.isDirectory) oldInfo.deleteRecursively()
            manager.remove(core)
        }
    }

    @Test fun localReleaseZipImportNeverClaimsSignedOriginAndRejectsAmbiguousUpdate() = runBlocking {
        val manager = GameCoreManager(ApplicationProvider.getApplicationContext<Context>(), GameCoreChannel(ApplicationProvider.getApplicationContext<Context>()))
        fun archive(vararg entries: Pair<String, ByteArray>): ByteArray =
            java.io.ByteArrayOutputStream().apply {
                java.util.zip.ZipOutputStream(this).use { zip ->
                    for ((name, data) in entries) {
                        zip.putNextEntry(java.util.zip.ZipEntry(name))
                        zip.write(data)
                        zip.closeEntry()
                    }
                }
            }.toByteArray()

        for (id in listOf("prboom", "tyrquake", "vitaquake2", "pokemini", "freeintv",
            "virtualjaguar", "opera", "vecx", "o2em", "gearcoleco")) {
            val name = (manager.abi ?: "arm64-v8a") + "--" + id + "_libretro_android.so.zip"
            val core = checkNotNull(GameSystems.coreForFile(name))
            assertTrue(core.id == id)
            val library = id + "_libretro_android.so"
            val old = elf(1, manager.abi)
            val current = elf(2, manager.abi)
            try {
                manager.install(core, archive(library to old).inputStream(), true, name)
                manager.install(core, archive(library to current).inputStream(), true, name)
                assertArrayEquals(current, manager.installed(core)!!.readBytes())
                assertTrue(manager.info(core)!!.origin == name)
                // A release-shaped filename is not a signature verification.
                assertTrue(manager.installed(core, GameCoreSource.AMBIENT) == null)
                assertTrue(manager.canRollback(core))
                val ambiguous = archive(library to elf(3, manager.abi),
                    "alternate/" + id + "_libretro.so" to elf(4, manager.abi))
                assertTrue(runCatching {
                    manager.install(core, ambiguous.inputStream(), true, name)
                }.exceptionOrNull() is GameCoreIncompatibleException)
                assertArrayEquals(current, manager.installed(core)!!.readBytes())
                assertTrue(manager.info(core)!!.origin == name)
                assertTrue(manager.rollback(core))
                assertArrayEquals(old, manager.installed(core)!!.readBytes())
            } finally {
                manager.remove(core)
            }
        }
    }


    @Test fun interruptedCoreUpdateRecoversBeforeTrustedReadsAcrossPublicSources() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(context))
        val core = GameCore("journal_recovery_fixture", "Journal recovery", "MIT")
        val sources = GameCoreSource.regular.filter { source ->
            manager.abi?.let { source.supportsCore(core, it) } ?: (source != GameCoreSource.OPTIMIZED_A57)
        }
        fun origin(source: GameCoreSource, revision: Int): String = when (source) {
            GameCoreSource.AUTO -> "manual-$revision"
            GameCoreSource.AMBIENT -> "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-$revision"
            GameCoreSource.BUILDBOT -> GameCoreManager.SOURCE_BUILDBOT
            else -> "${GameCoreManager.SOURCE_EXPERIMENT_PREFIX}core-experiments-${source.experimentalProfile}--$revision"
        }
        for ((index, source) in sources.withIndex()) {
            manager.remove(core, source)
            val old = elf(41, manager.abi)
            val current = elf(42, manager.abi)
            val third = elf(43, manager.abi)
            try {
                manager.install(core, old.inputStream(), false, origin(source, 1), source)
                manager.install(core, current.inputStream(), false, origin(source, 2), source)
                val root = manager.file(core, source).parentFile!!
                val binary = java.io.File.createTempFile("interrupted-", ".so", root)
                val metadata = java.io.File.createTempFile("interrupted-", ".json", root)
                try {
                    binary.writeBytes(third)
                    check(binary.setReadOnly())
                    metadata.writeText("""{"origin":"${origin(source, 3)}","installedAt":3}""")
                    var checks = 0
                    val abrupt = object : Error("simulated process termination") {}
                    check(runCatching {
                        GameCoreSlotTransaction(root, core.id) {
                            if (++checks == 11) throw abrupt
                        }.install(binary, metadata, backupActive = true)
                    }.exceptionOrNull() === abrupt)
                    val reopened = GameCoreManager(context, GameCoreChannel(context))
                    // Each of the trusted read entrypoints must perform recovery, not just installed().
                    when (index % 3) {
                        0 -> assertArrayEquals(current, reopened.installed(core, source)!!.readBytes())
                        1 -> assertEquals(origin(source, 2), reopened.info(core, source)!!.origin)
                        else -> assertTrue(reopened.canRollback(core, source))
                    }
                    assertArrayEquals(current, reopened.installed(core, source)!!.readBytes())
                    assertEquals(origin(source, 2), reopened.info(core, source)!!.origin)
                    assertTrue(reopened.canRollback(core, source))
                    assertTrue(reopened.rollback(core, source))
                    assertArrayEquals(old, reopened.installed(core, source)!!.readBytes())
                    assertEquals(origin(source, 1), reopened.info(core, source)!!.origin)
                    assertFalse(reopened.canRollback(core, source))
                    check(root.listFiles()!!.none { it.name.startsWith(".core-${core.id}.") })
                } finally {
                    binary.delete()
                    metadata.delete()
                }
            } finally {
                manager.remove(core, source)
            }
        }
    }


    @Test fun removingActiveCoreCanPreserveRollbackWithoutTouchingOtherOrigin() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(context))
        val core = GameCore("remove_keep_previous", "Removal fixture", "MIT")
        val signed = GameCoreSource.AMBIENT
        val buildbot = GameCoreSource.BUILDBOT
        val old = elf(11, manager.abi)
        val current = elf(12, manager.abi)
        val other = elf(13, manager.abi)
        try {
            manager.install(core, old.inputStream(), false, "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-1", signed)
            manager.install(core, current.inputStream(), false, "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-2", signed)
            manager.install(core, other.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, buildbot)
            manager.remove(core, signed, keepPrevious = true)
            assertTrue(manager.installed(core, signed) == null)
            assertTrue(manager.info(core, signed) == null)
            assertTrue(manager.canRollback(core, signed))
            assertArrayEquals(other, manager.installed(core, buildbot)!!.readBytes())
            assertTrue(manager.rollback(core, signed))
            assertArrayEquals(old, manager.installed(core, signed)!!.readBytes())
            manager.remove(core, signed)
            assertFalse(manager.canRollback(core, signed))
            assertTrue(manager.installed(core, signed) == null)
            assertArrayEquals(other, manager.installed(core, buildbot)!!.readBytes())
        } finally {
            manager.remove(core, signed)
            manager.remove(core, buildbot)
        }
    }

    @Test fun removingSplitLegacyBuildbotKeepsDedicatedPreviousWhenRequested() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(context))
        val core = GameCore("remove_split_buildbot", "Split removal fixture", "MIT")
        val buildbot = GameCoreSource.BUILDBOT
        val old = elf(21, manager.abi)
        val current = elf(22, manager.abi)
        try {
            manager.install(core, old.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, buildbot)
            manager.install(core, current.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, buildbot)
            val dedicated = manager.file(core, buildbot)
            val legacy = manager.file(core)
            java.nio.file.Files.move(dedicated.toPath(), legacy.toPath())
            val dedicatedInfo = java.io.File(dedicated.parentFile, "${core.id}.json")
            val legacyInfo = java.io.File(legacy.parentFile, "${core.id}.json")
            java.nio.file.Files.move(dedicatedInfo.toPath(), legacyInfo.toPath())
            assertArrayEquals(current, manager.installed(core, buildbot)!!.readBytes())
            manager.remove(core, buildbot, keepPrevious = true)
            assertFalse(legacy.exists())
            assertFalse(legacyInfo.exists())
            assertFalse(dedicated.exists())
            assertFalse(dedicatedInfo.exists())
            assertTrue(manager.canRollback(core, buildbot))
            assertTrue(manager.rollback(core, buildbot))
            assertArrayEquals(old, manager.installed(core, buildbot)!!.readBytes())
        } finally {
            manager.remove(core, buildbot)
            manager.remove(core)
        }
    }

    @Test fun nonregularMigrationTargetCannotCauseLegacyPairToBeRetired() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(context))
        val core = GameCore("remove_legacy_obstruction", "Legacy obstruction", "MIT")
        val buildbot = GameCoreSource.BUILDBOT
        val valid = elf(31, manager.abi)
        manager.install(core, valid.inputStream(), false, GameCoreManager.SOURCE_BUILDBOT, buildbot)
        val dedicated = manager.file(core, buildbot)
        val legacy = manager.file(core)
        val dedicatedInfo = java.io.File(dedicated.parentFile, "${core.id}.json")
        val legacyInfo = java.io.File(legacy.parentFile, "${core.id}.json")
        val external = java.io.File(dedicated.parentFile, "obstruction-fixture").apply { writeBytes(valid) }
        try {
            java.nio.file.Files.move(dedicated.toPath(), legacy.toPath())
            java.nio.file.Files.copy(dedicatedInfo.toPath(), legacyInfo.toPath())
            // Even a legacy binary incompatible with this device must not be discarded
            // merely because an unrelated symlink appears to be a migrated file.
            check(legacy.delete())
            legacy.writeText("legacy bytes")
            java.nio.file.Files.createSymbolicLink(dedicated.toPath(), external.toPath())
            manager.remove(core, GameCoreSource.AMBIENT)
            assertEquals("legacy bytes", legacy.readText())
            assertTrue(legacyInfo.isFile)
            assertTrue(java.nio.file.Files.isSymbolicLink(dedicated.toPath()))
            assertArrayEquals(valid, external.readBytes())
        } finally {
            java.nio.file.Files.deleteIfExists(dedicated.toPath())
            external.delete()
            manager.remove(core, buildbot)
            manager.remove(core)
        }
    }

    @Test fun signedArchiveMismatchCannotRotateInstalledCoreOrRollback() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = GameCoreManager(context, GameCoreChannel(context))
        val core = GameCore("signed_archive_slot_fixture", "Signed archive fixture", "MIT")
        val source = GameCoreSource.AMBIENT
        fun origin(n: Int) = "${GameCoreManager.SOURCE_AMBIENT_PREFIX}cores-$n"
        fun archive(binary: ByteArray) = java.io.ByteArrayOutputStream().apply {
            java.util.zip.ZipOutputStream(this).use { zip ->
                zip.setComment("signed release archive")
                zip.putNextEntry(java.util.zip.ZipEntry("${core.id}_libretro_android.so"))
                zip.write(binary)
                zip.closeEntry()
            }
        }.toByteArray()
        fun integrity(bytes: ByteArray) = CoreArchiveIntegrity(
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 255) }, bytes.size.toLong(),
        )
        val old = elf(41, manager.abi)
        val current = elf(42, manager.abi)
        val candidate = elf(43, manager.abi)
        try {
            for ((revision, bytes) in listOf(old, current).withIndex()) {
                val zip = archive(bytes)
                manager.installVerifiedArchive(core, zip.inputStream(), origin(revision + 1), source, integrity(zip))
            }
            val valid = archive(candidate)
            val proof = integrity(valid)
            val root = manager.file(core, source).parentFile!!
            val names = root.list()!!.toSet()
            for ((bytes, expected) in listOf(
                valid.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() } to proof,
                (valid + byteArrayOf(1)) to proof,
                valid.copyOf(valid.size - 1) to proof,
                valid to proof.copy(sha256 = "0".repeat(64)),
            )) {
                var closed = 0
                val stream = object : java.io.ByteArrayInputStream(bytes) {
                    override fun close() { closed++; super.close() }
                }
                check(runCatching {
                    manager.installVerifiedArchive(core, stream, origin(3), source, expected)
                }.exceptionOrNull() is GameCoreSignatureException)
                assertEquals(1, closed)
                assertArrayEquals(current, manager.installed(core, source)!!.readBytes())
                assertEquals(origin(2), manager.info(core, source)!!.origin)
                assertTrue(manager.canRollback(core, source))
                assertEquals(names, root.list()!!.toSet())
            }
            assertTrue(manager.rollback(core, source))
            assertArrayEquals(old, manager.installed(core, source)!!.readBytes())
            assertEquals(origin(1), manager.info(core, source)!!.origin)
            manager.installVerifiedArchive(core, valid.inputStream(), origin(3), source, proof)
            assertArrayEquals(candidate, manager.installed(core, source)!!.readBytes())
            assertEquals(origin(3), manager.info(core, source)!!.origin)
            assertTrue(manager.rollback(core, source))
            assertArrayEquals(old, manager.installed(core, source)!!.readBytes())
        } finally {
            manager.remove(core, source)
        }
    }
}
