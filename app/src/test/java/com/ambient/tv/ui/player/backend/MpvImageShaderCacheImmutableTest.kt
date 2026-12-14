package com.ambient.tv.ui.player.backend

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MpvImageShaderCacheImmutableTest {
    @Test fun onlyExplicitImmutableLoaderMemoizesAndKeysAssetAndGpuVariants() {
        val dir = java.nio.file.Files.createTempDirectory("mpv-immutable-test").toFile()
        try {
            val shader = MpvShaderAsset(null, "sample.glsl", false, resourceName = "sample")
            var reads = 0
            var source = "initial source"
            val mutable = MpvImageShaderCache(File(dir, "mutable")) { _, _ -> reads++; source }
            val file = mutable.materialize(shader, null, false)
            source = "updated source"
            mutable.materialize(shader, null, false)
            assertEquals(source, file.readText())
            assertEquals(2, reads)

            reads = 0
            val cache = MpvImageShaderCache(File(dir, "immutable"), immutableResources = true) { _, _ -> reads++; source }
            val first = cache.materialize(shader, null, false)
            val other = cache.materialize(shader, null, true)
            repeat(3) { cache.materialize(shader, null, false); cache.materialize(shader, null, true) }
            assertEquals(2, reads)
            assertEquals(source, first.readText())
            assertEquals(source, other.readText())
            val adapted = shader.copy(denoiseStrength = "0.25")
            cache.materialize(adapted, null, false)
            assertEquals(3, reads)
        } finally { dir.deleteRecursively() }
    }
}
