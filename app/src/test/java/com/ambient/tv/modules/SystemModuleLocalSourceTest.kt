package com.ambient.tv.modules

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemModuleLocalSourceTest {
    @get:Rule val temp = TemporaryFolder()

    private fun build(asset: String, size: Long) = SystemModuleBuild(
        module = "spotify", abi = "arm64-v8a", profile = "baseline", version = 1, hostApi = 1, minSdk = 29,
        asset = asset, size = size, sha256 = "0".repeat(64),
    )

    @Test fun emptyFolderHasNoCatalog() {
        assertNull(SystemModuleLocalSource(temp.root).catalog())
        File(temp.root, "manifest.json").writeText("{\"tag\":\"modules-spotify-local-1\"}")
        // A catalog without its signature is no catalog.
        assertNull(SystemModuleLocalSource(temp.root).catalog())
    }

    @Test fun catalogCarriesTheBytesUnchangedAndTheTagToConfirm() {
        val manifest = "{\"modules\":[],\"schema\":1,\"tag\":\"modules-spotify-local-7\"}\n"
        File(temp.root, "manifest.json").writeText(manifest)
        File(temp.root, "manifest.json.sig").writeBytes(byteArrayOf(1, 2, 3))
        val catalog = SystemModuleLocalSource(temp.root).catalog()!!
        assertEquals("modules-spotify-local-7", catalog.tag)
        assertArrayEquals(manifest.toByteArray(), catalog.manifest)
        assertArrayEquals(byteArrayOf(1, 2, 3), catalog.signature)
    }

    @Test fun brokenOrOversizedMetadataIsRejected() {
        File(temp.root, "manifest.json.sig").writeBytes(byteArrayOf(1))
        for (text in listOf("not json", "[]", "{\"tag\":5}", "{}")) {
            File(temp.root, "manifest.json").writeText(text)
            assertThrows(text, IOException::class.java) { SystemModuleLocalSource(temp.root).catalog() }
        }
        File(temp.root, "manifest.json").writeText("{\"tag\":\"modules-spotify-local-1\"}")
        File(temp.root, "manifest.json.sig").writeBytes(ByteArray(257))
        assertThrows(IOException::class.java) { SystemModuleLocalSource(temp.root).catalog() }
    }

    @Test fun packageMustBeARegularFileOfTheSignedSizeInsideTheFolder() {
        val source = SystemModuleLocalSource(temp.root)
        val name = "spotify--arm64-v8a--baseline.zip"
        assertThrows(IOException::class.java) { source.open(build(name, 4)) }
        File(temp.root, name).writeBytes(byteArrayOf(1, 2, 3, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), source.open(build(name, 4)).use { it.readBytes() })
        assertThrows(IOException::class.java) { source.open(build(name, 5)) }
        assertThrows(IOException::class.java) { source.open(build("../$name", 4)) }
        assertThrows(IOException::class.java) { source.open(build("sub/$name", 4)) }
        // A link out of the folder is not followed.
        val outside = temp.newFile("outside.zip").apply { writeBytes(byteArrayOf(9, 9, 9, 9)) }
        val link = File(temp.root, "spotify--x86--baseline.zip")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertThrows(IOException::class.java) { source.open(build(link.name, 4)) }
    }
}
