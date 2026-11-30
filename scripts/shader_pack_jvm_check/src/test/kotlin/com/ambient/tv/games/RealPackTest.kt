package com.ambient.tv.games

import android.content.Context
import com.ambient.tv.BuildConfig
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class RealPackTest {
    @Test fun graphSymbolsCannotOverrideNativePassDirectives() {
        val hash = "0".repeat(64)
        val pass = GameShaderGraphPass(hash, "viewport", "viewport", 1.0, 1.0)
        val graph = GameShaderNativeGraph(listOf(pass))
        for (prefix in listOf("scale", "scale_type", "mipmap", "mipmap_input", "repeat_mode", "texture_wrap_mode")) {
            for (index in listOf("0", "00", "1", "15", "999999999999999999999")) {
                for (symbol in listOf(prefix + index, prefix.uppercase() + index)) {
                    assertFalse(symbol, GameShaderGraphPolicy.valid(graph.copy(parameters = mapOf(symbol to 1.0))))
                    assertFalse(symbol, GameShaderGraphPolicy.valid(graph.copy(passes = listOf(pass.copy(alias = symbol)))))
                    assertFalse(symbol, GameShaderGraphPolicy.valid(graph.copy(textures = listOf(GameShaderGraphTexture(symbol, hash)))))
                }
            }
        }
        val safe = graph.copy(parameters = mapOf("scale" to 0.5, "Strength" to -1.2e-4),
            textures = listOf(GameShaderGraphTexture("LUT", hash)))
        assertTrue(GameShaderGraphPolicy.valid(safe))
        val descriptor = GameShaderGraphPolicy.descriptor(safe)
        assertTrue(descriptor.contains("scale = 0.5\n"))
        assertTrue(descriptor.contains("LUT_mipmap = false\n"))
        assertTrue(descriptor.contains("scale_x0 = 1.0\n"))
    }

    @Test fun offlineImportRequiresCompleteSignedPackageAndKeepsExistingContent() {
        val fixtures = File(checkNotNull(System.getenv("SHADER_PACK_FIXTURES")))
        BuildConfig.CORES_PUBLIC_KEY = File(fixtures, "public.pem").readLines()
            .filterNot { it.startsWith("-----") }.joinToString("")
        val root = Files.createTempDirectory("shader-local-import").toFile()
        try {
            val store = GameShaderPackStore(Context(root))
            val renamed = File(root, "arbitrary-name.zip")
            File(fixtures, "v4.zip").copyTo(renamed)
            renamed.inputStream().use(store::installLocal)
            val installed = checkNotNull(store.installation("ambient-extras"))
            val revision = store.revision.value
            renamed.inputStream().use(store::installLocal)
            assertEquals(revision, store.revision.value)
            for (version in 1..3) {
                assertThrows(IOException::class.java) {
                    File(fixtures, "v$version.zip").inputStream().use(store::installLocal)
                }
                assertEquals(installed, store.installation("ambient-extras"))
            }
            assertThrows(IOException::class.java) {
                byteArrayOf(1, 2, 3).inputStream().use(store::installLocal)
            }
            assertEquals(installed, store.installation("ambient-extras"))
        } finally { root.deleteRecursively() }
    }

    @Test fun signedRevisionChecksAndCheckedInstallPreserveExistingContent() {
        val fixtures = File(checkNotNull(System.getenv("SHADER_PACK_FIXTURES")))
        BuildConfig.CORES_PUBLIC_KEY = File(fixtures, "public.pem").readLines()
            .filterNot { it.startsWith("-----") }.joinToString("")
        val root = Files.createTempDirectory("shader-update").toFile()
        try {
            val store = GameShaderPackStore(Context(root))
            fun verified(version: Int) = File(fixtures, "v$version.zip").inputStream().use {
                GameShaderPackArchive.verify(it, BuildConfig.CORES_PUBLIC_KEY)
            }
            val old = verified(1)
            val fresh = verified(4)
            val oldRevision = store.remoteRevision(old.manifestBytes, old.signature)
            val freshRevision = store.remoteRevision(fresh.manifestBytes, fresh.signature)
            assertNotEquals(oldRevision.digest, freshRevision.digest)
            assertThrows(IOException::class.java) {
                store.remoteRevision(fresh.manifestBytes, old.signature)
            }
            File(fixtures, "v1.zip").inputStream().use { store.installChecked(it, oldRevision) }
            val installed = checkNotNull(store.installation("ambient-extras"))
            assertEquals(oldRevision, installed.content)
            assertTrue(installed.bytes > 0 && installed.installedAt > 0)
            assertThrows(IOException::class.java) {
                File(fixtures, "v1.zip").inputStream().use { store.installChecked(it, freshRevision) }
            }
            assertEquals(installed, store.installation("ambient-extras"))
            File(fixtures, "v4.zip").inputStream().use { store.installChecked(it, freshRevision) }
            assertEquals(freshRevision, store.installation("ambient-extras")!!.content)
            val revision = store.revision.value
            File(fixtures, "v4.zip").inputStream().use { store.installChecked(it, freshRevision) }
            assertEquals(revision, store.revision.value)
        } finally { root.deleteRecursively() }
    }

    @Test fun productionVerifierAcceptsEveryGeneratedArchiveAndResolvesRealNativeAndGlesChains() {
        val fixtures = File(checkNotNull(System.getenv("SHADER_PACK_FIXTURES")))
        val key = File(fixtures, "public.pem").readLines().filterNot { it.startsWith("-----") }.joinToString("")
        BuildConfig.CORES_PUBLIC_KEY = key
        val root = Files.createTempDirectory("shader-pack-store").toFile()
        try {
            val store = GameShaderPackStore(Context(root))
            for (version in 1..4) {
                val file = File(fixtures, "v$version.zip")
                val verified = file.inputStream().use { GameShaderPackArchive.verify(it, key) }
                assertEquals(version, verified.manifest.version)
                val installed = file.inputStream().use(store::install)
                assertEquals(version, installed.version)
                assertEquals(version.toLong(), store.revision.value)
                assertEquals(installed.presets.size, store.installed().size)
            }
            val groups = store.installed().associate { it.selection.substringAfter('/') to GameShaderPackFamily.of(it) }
            assertEquals(GameShaderPackFamily.NEURAL, groups["artcnn-c4f16"])
            assertEquals(GameShaderPackFamily.PIXEL_ART, groups["vectorscale"])
            assertEquals(GameShaderPackFamily.GENERAL, groups["fsr1"])
            assertEquals(GameShaderPackFamily.CLASSIC, groups["native-xsal-2x"])
            assertEquals(GameShaderPackFamily.INTERPOLATION, groups["jinc2"])
            assertEquals(GameShaderPackFamily.PIXEL_ACCURATE, groups["sharp-shimmerless"])
            assertEquals(GameShaderPackFamily.CRT, groups["crt-soft-bloom"])
            val scale = GameShaderPackMigration.selection("scalefx")!!
            val pair = store.resolve(scale)!!
            val passes = pair.first.passes
            assertEquals(7, passes.size)
            assertEquals(listOf(1f,1f,1f,1f,1f,3f,1f), passes.map { it.scale })
            assertEquals(listOf(false,true,true,false,false,false,false), passes.map { it.floatFramebuffer })
            assertTrue(passes[3].fragment.contains("PassPrev2Texture"))
            assertTrue(passes[5].fragment.contains("PassPrev5Texture"))
            assertTrue(passes.all { it.vertex.startsWith("#version 100\n#define VERTEX\n") })
            for (id in listOf("native-scalefx","artcnn-c4f16","fsr1","nis","nnedi3-nns16-luma","cunny-nvl-veryfast","vectorscale","vectorscale-single-aa")) {
                val selection = "ambient-extras/$id"
                val resolved = store.resolve(selection)!!
                for (transfer in listOf("sdr","pq","hlg","scrgb")) {
                    val path = store.prepareNative(selection, resolved.second, transfer)
                    assertNotNull("$id/$transfer failed native preparation", path)
                    val descriptor = File(path!!)
                    assertTrue(descriptor.isFile)
                    assertTrue(descriptor.readText().contains("shader0 = pass0.slang"))
                    assertTrue(File(descriptor.parentFile, "pass0.slang").isFile)

                }
                assertNull(store.prepareNative(selection, "0".repeat(64), "pq"))
            }
            // More than the old 32-snapshot limit: the entire current pack
            // remains selectable without restarting or deleting live files.
            val extra = "ambient-extras/mmpx"
            val extraRevision = store.resolve(extra)!!.second
            for (transfer in listOf("sdr","pq","hlg","scrgb")) {
                assertNotNull(store.prepareNative(extra, extraRevision, transfer))
            }
            assertEquals(36, File(root,"games/shader-pack-native-snapshots").listFiles()!!.count { it.isDirectory })

            // Export every verified native closure, including all transfer variants,
            // through the production materializer for the independent Vulkan job.
            System.getenv("SHADER_PACK_GPU_FIXTURES")?.let { output ->
                val native = store.installed().filter { it.nativeTransfers.isNotEmpty() }
                assertEquals(28, native.size)
                var exported = 0
                for (preset in native) {
                    val revision = store.resolve(preset.selection)!!.second
                    for (transfer in preset.nativeTransfers.sorted()) {
                        val descriptor = File(checkNotNull(store.prepareNative(preset.selection, revision, transfer)))
                        val destination = File(File(output, preset.selection.substringAfter('/')), transfer)
                        check(!destination.exists())
                        assertTrue(descriptor.parentFile.copyRecursively(destination))
                        exported++
                    }
                }
                assertEquals(112, exported)
                assertEquals(exported, File(root,"games/shader-pack-native-snapshots").listFiles()!!.count { it.isDirectory })
            }

            // Unselected transfer corruption must not stall unrelated playback.
            // Every selected closure must still be rehashed, even if a snapshot exists.
            val folder = File(root,"games/shader-packs/ambient-extras")
            val corrupt = File(folder,"mmpx-pq-0.slang")
            val original = corrupt.readBytes()
            corrupt.writeText("corrupted")
            assertNotNull(store.resolve(scale))
            assertNotNull(store.prepareNative(extra, extraRevision, "sdr"))
            assertNull(store.prepareNative(extra, extraRevision, "pq"))
            assertTrue(store.installed().isEmpty())
            corrupt.writeBytes(original)
            assertNotNull(store.prepareNative(extra, extraRevision, "pq"))

            val gles = File(folder,"native-scalefx-0.glsl")
            val glesBytes = gles.readBytes()
            gles.writeText("corrupted")
            assertNull(store.resolve(scale))
            assertNotNull(store.resolve(extra))
            gles.writeBytes(glesBytes)
            assertNotNull(store.resolve(scale))
            assertTrue(store.remove("ambient-extras"))
            assertEquals(5L,store.revision.value)
            assertNull(store.resolve(scale))
            assertEquals(scale,GameShaderPackMigration.selection("scalefx"))
            // Existing native snapshots survive uninstall while a renderer may still hold them.
            assertTrue(File(root,"games/shader-pack-native-snapshots").listFiles()!!.isNotEmpty())
            assertThrows(IOException::class.java) {
                File(fixtures,"v4.zip").inputStream().use { GameShaderPackArchive.verify(it, "not-a-key") }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun interruptedPublicationRecoversOnlyAuthenticatedCommittedVersions() {
        val fixtures = File(checkNotNull(System.getenv("SHADER_PACK_FIXTURES")))
        BuildConfig.CORES_PUBLIC_KEY = File(fixtures, "public.pem").readLines()
            .filterNot { it.startsWith("-----") }.joinToString("")
        val root = Files.createTempDirectory("shader-pack-recovery").toFile()
        try {
            val context = Context(root)
            val dir = File(root, "games/shader-packs")
            val target = File(dir, "ambient-extras")
            val previous = File(dir, ".previous-pack-ambient-extras")
            val incoming = File(dir, ".incoming-interrupted")
            File(fixtures, "v4.zip").inputStream().use(GameShaderPackStore(context)::install)
            val selection = GameShaderPackMigration.selection("scalefx")!!
            val original = GameShaderPackStore(context).resolve(selection)!!.second

            // Death between rename(old, backup) and rename(staging, target).
            assertTrue(target.copyRecursively(incoming))
            assertTrue(target.renameTo(previous))
            val savedKey = BuildConfig.CORES_PUBLIC_KEY
            BuildConfig.CORES_PUBLIC_KEY = ""
            try {
                assertTrue(GameShaderPackStore(context).installed().isEmpty())
                assertTrue(previous.exists())
                assertTrue(incoming.exists())
            } finally { BuildConfig.CORES_PUBLIC_KEY = savedKey }
            var recovered = GameShaderPackStore(context)
            assertEquals(original, recovered.resolve(selection)!!.second)
            assertFalse(previous.exists())
            assertFalse(incoming.exists())

            // Death after successful publish, before removing the retired version.
            assertTrue(target.copyRecursively(previous))
            File(fixtures, "v3.zip").inputStream().use { input ->
                // Simulate the published new directory using a separate store.
                val other = File(root, "other")
                GameShaderPackStore(Context(other)).install(input)
                assertTrue(target.deleteRecursively())
                assertTrue(File(other, "games/shader-packs/ambient-extras").renameTo(target))
            }
            recovered = GameShaderPackStore(context)
            assertTrue(recovered.installed().isNotEmpty())
            assertNull(recovered.resolve(selection)) // V3 lacks the migrated filter.
            assertFalse(previous.exists())

            // Corrupt new target, valid retired version: roll back.
            File(fixtures, "v4.zip").inputStream().use(recovered::install)
            assertTrue(target.copyRecursively(previous))
            File(target, "manifest.sig").writeText("invalid")
            recovered = GameShaderPackStore(context)
            assertEquals(original, recovered.resolve(selection)!!.second)
            assertFalse(previous.exists())

            // Explicit removal cannot resurrect a retired version.
            assertTrue(target.copyRecursively(previous))
            assertTrue(recovered.remove("ambient-extras"))
            assertTrue(GameShaderPackStore(context).installed().isEmpty())
            assertFalse(previous.exists())

            // Death immediately after the atomic removal, before cleanup:
            // a still signed retired directory must never become active again.
            File(fixtures, "v4.zip").inputStream().use(recovered::install)
            val removed = File(dir, ".removed-pack-ambient-extras")
            assertTrue(target.renameTo(removed))
            val afterRemoval = GameShaderPackStore(context)
            assertNull(afterRemoval.resolve(selection))
            assertTrue(afterRemoval.installed().isEmpty())
            assertFalse(removed.exists())
            assertFalse(afterRemoval.remove("ambient-extras"))
            assertEquals(0L, afterRemoval.revision.value)
            File(fixtures, "v4.zip").inputStream().use(afterRemoval::install)
            assertNotNull(afterRemoval.resolve(selection))
            assertTrue(afterRemoval.remove("ambient-extras"))
            assertEquals(2L, afterRemoval.revision.value)
        } finally { root.deleteRecursively() }
    }

    @Test fun graphPolicyRejectsUnbudgetedOrAmbiguousMetadata() {
        val pass = GameShaderGraphPass("0".repeat(64),"viewport","viewport",1.0,1.0)
        val valid = GameShaderNativeGraph(listOf(pass))
        assertTrue(GameShaderGraphPolicy.valid(valid))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(passes = List(17){pass})))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(passes = listOf(pass.copy(scaleX = Double.NaN)))))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(passes = listOf(pass.copy(typeX = "source")))))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(parameters = mapOf("shader0" to 1.0))))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(textures = listOf(GameShaderGraphTexture("shader0","0".repeat(64))))))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(method="unrecognized")))
        val lut = GameShaderGraphTexture("Coeff","0".repeat(64))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(textures = listOf(lut, lut.copy(alias="Coeff_linear")))))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(passes = listOf(pass.copy(alias="CoeffSize")), textures=listOf(lut))))
        assertFalse(GameShaderGraphPolicy.valid(valid.copy(parameters = mapOf("CoeffSize" to 1.0), textures=listOf(lut))))
        val source = "#version 450\n#pragma stage vertex\nvoid main() {}\n#pragma stage fragment\nvoid main() {}\n"
        assertTrue(GameShaderGraphPolicy.validSource(source.toByteArray()))
        for (name in listOf("OriginalHistory0", "OriginalHistory1", "OriginalHistory2",
            "OriginalHistorySize1", "OriginalHistorySize2",
            "PassFeedback0", "PassFeedbackSize0", "PassFeedback14", "PassFeedbackSize14", "PassFeedback15", "PassFeedbackSize15")) {
            val temporal = (source + "uniform sampler2D $name;").toByteArray()
            assertTrue(name, GameShaderGraphPolicy.validSource(temporal))
            assertFalse(name, GameShaderPackArchive.validNativeSource(temporal))
        }
        for (name in listOf("PassFeedback16","PassFeedbackSize16","PassFeedback999","OriginalHistory3","OriginalHistorySize3","OriginalHistory9999","OriginalHistory2x","FilterFeedback","FilterFeedbackSize")) {
            assertFalse(name, GameShaderGraphPolicy.validSource((source + "uniform sampler2D $name;").toByteArray()))
            assertFalse(name, GameShaderPackArchive.validNativeSource((source + "uniform sampler2D $name;").toByteArray()))
        }
        assertNull(GameShaderPackMigration.selection("pixel"))
        GameShader.entries.filter(GameShaderPackMigration::isExternal).forEach {
            assertEquals(it.key,GameShaderPackMigration.legacyKey(GameShaderPackMigration.selection(it.key)))
        }
    }
}
