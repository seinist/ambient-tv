package com.ambient.tv.modules

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Local module catalogs (./build.sh modular-local) are trusted only through the APK signing key. */
class SystemModuleLocalTrustTest {
    @get:Rule val folder = TemporaryFolder()
    private val channelKey = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    // APK keys are usually RSA; a 4096-bit key signs 512 bytes (above the channel bound).
    private val apkKey = KeyPairGenerator.getInstance("RSA").apply { initialize(4096) }.generateKeyPair()
    private val module = SystemModule.MONOGRAM
    private val archive = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { output ->
            output.putNextEntry(ZipEntry("lib/libmodule.so"))
            output.write(byteArrayOf(1, 2, 3))
            output.closeEntry()
        }
    }.toByteArray()

    private fun apkVerifier(payload: ByteArray, signature: ByteArray): Boolean =
        Signature.getInstance("SHA256withRSA").run {
            initVerify(apkKey.public)
            update(payload)
            verify(signature)
        }

    private fun trust(local: Boolean = true): SystemModuleTrust {
        val verifier: (ByteArray, ByteArray) -> Boolean = ::apkVerifier
        val localVerifier: (() -> ((ByteArray, ByteArray) -> Boolean)?)? = if (local) { { verifier } } else null
        return SystemModuleTrust(Base64.getEncoder().encodeToString(channelKey.public.encoded), localVerifier)
    }

    private fun store(trust: SystemModuleTrust = trust(), host: String? = null) =
        SystemModuleStore(File(folder.root, "store"), trust, "arm64-v8a", 1, 37, host)

    private class Catalog(val tag: String, val manifest: ByteArray, val signature: ByteArray)

    private fun catalog(tag: String, version: Long, key: KeyPair = if (tag.startsWith("modules-local-")) apkKey else channelKey, minSdk: Int = 29): Catalog {
        val digest = MessageDigest.getInstance("SHA-256").digest(archive).joinToString("") { "%02x".format(it.toInt() and 255) }
        val build = SystemModuleBuild(module.id, "arm64-v8a", "baseline", version, 1, minSdk,
            "${module.id}--arm64-v8a--baseline.zip", archive.size.toLong(), digest)
        val bytes = Json.encodeToString(SystemModuleManifest(1, tag, listOf(build))).encodeToByteArray()
        val algorithm = if (key === apkKey) "SHA256withRSA" else "SHA256withECDSA"
        val signature = Signature.getInstance(algorithm).run {
            initSign(key.private)
            update(bytes)
            sign()
        }
        return Catalog(tag, bytes, signature)
    }

    private fun install(store: SystemModuleStore, catalog: Catalog) =
        store.install(module, catalog.tag, catalog.manifest, catalog.signature) { archive.inputStream() }

    private fun reject(block: () -> Unit) {
        try {
            block()
            fail("Expected rejection")
        } catch (_: IOException) {
            // Expected.
        }
    }

    @Test fun localCatalogNeedsTheApkKey() {
        val local = catalog("modules-local-v5", 5)
        assertEquals(512, local.signature.size)
        assertEquals(5L, install(store(), local)?.build?.version)
        // The channel key cannot vouch for a local tag, nor the APK key for a channel tag.
        reject { install(store(), catalog("modules-local-v6", 6, channelKey)) }
        reject { install(store(), catalog("modules-test", 7, apkKey)) }
        // Without the app's certificate, local catalogs are not trusted at all.
        reject { install(store(trust(local = false)), catalog("modules-local-v8", 8)) }
        reject { SystemModuleChannel.authenticate(local.manifest, local.signature,
            Base64.getEncoder().encodeToString(channelKey.public.encoded), local.tag) }
    }

    @Test fun localInstallNeitherNeedsNorRaisesTheChannelFloor() {
        val store = store()
        assertEquals(100L, install(store, catalog("modules-channel", 100))?.build?.version)
        // A local build (version = build time) installs below the channel floor ...
        assertEquals(50L, install(store, catalog("modules-local-v50", 50))?.build?.version)
        assertEquals("modules-local-v50", store.selectedTag(module))
        // ... is re-authenticated on use with its larger signature ...
        assertNotNull(store.current(module))
        // ... and does not block a later channel update at any version above the old floor.
        assertEquals(101L, install(store, catalog("modules-channel-2", 101))?.build?.version)
        // The channel floor itself still prevents channel downgrades.
        assertNull(install(store, catalog("modules-channel-3", 99)))
        // A local version above the floor (build time) is a valid selection and rollback
        // target, and it does not lift the floor for the next channel release.
        assertEquals(5000L, install(store, catalog("modules-local-v5000", 5000))?.build?.version)
        assertEquals(102L, install(store, catalog("modules-channel-4", 102))?.build?.version)
        assertEquals(5000L, store.rollback(module)?.build?.version)
        assertEquals(5000L, store.current(module)?.build?.version)
        store.remove(module)
        assertNull(store.selectedMetadata(module))
        assertNull(install(store, catalog("modules-channel-5", 101)))
    }

    @Test fun localReinstallReplacesTheSameVersion() {
        val store = store()
        assertEquals(9L, install(store, catalog("modules-local-v9", 9))?.build?.version)
        assertEquals(9L, install(store, catalog("modules-local-v9", 9))?.build?.version)
        assertEquals(9L, store.current(module)?.build?.version)
    }

    @Test fun replacementFullApkLeavesOlderOverrideDormantUntilExplicitSelection() {
        val stamp = 8_001_800_000_000_000L
        val old = store(host = "old")
        val local = catalog("modules-local-v$stamp", stamp)
        assertNotNull(install(old, local))
        assertNotNull(old.currentForSelection(module, stamp + 1))
        val new = store(host = "new")
        assertNull(new.currentForSelection(module, stamp + 1))
        assertNull(new.current(module, stamp + 1))
        assertNull(new.effectiveSelection(module, 0))
        assertNotNull(new.currentForSelection(module)) // still installed and removable
        val (stored, active) = new.storedForSettings(module, stamp + 1)
        assertNotNull(stored)
        org.junit.Assert.assertFalse(active)
        org.junit.Assert.assertTrue(new.storedForSettings(module, stamp - 1).second)
        assertNotNull(new.currentForSelection(module, stamp - 1)) // genuinely newer external
        assertNotNull(install(new, local)) // user explicitly chooses this APK's override
        assertNotNull(new.currentForSelection(module, stamp + 1))
        assertNull(store(host = "third").currentForSelection(module, stamp + 1))
        new.remove(module)
        assertNull(new.currentForSelection(module))
    }

    @Test fun updateCannotReplaceDifferentSelectionOrOlderLocalBuildBeforeDownload() {
        val stamp = 8_001_800_000_000_000L
        val store = store(host = "host")
        val local = catalog("modules-local-v$stamp", stamp)
        assertNotNull(install(store, local))
        val selection = requireNotNull(store.effectiveSelection(module, null))
        val later = catalog("modules-channel-new", stamp + 1, minSdk = 30)
        val candidate = Json.decodeFromString<SystemModuleManifest>(later.manifest.decodeToString()).modules.single()
        val offer = SystemModuleUpdateOffer("host", selection, candidate)
        val earlier = catalog("modules-channel-old", stamp - 1, minSdk = 30)
        fun update(c: Catalog, offer: SystemModuleUpdateOffer, bundled: Long? = null) =
            store.install(module, c.tag, c.manifest, c.signature, update = offer, bundledVersion = bundled) {
                fail("Rejected offer must not open archive")
                archive.inputStream()
            }
        assertNull(update(earlier, offer))
        assertNull(update(later, offer.copy(hostIdentity = "old")))
        assertNull(update(later, offer, stamp + 2))
        store.remove(module)
        assertNull(update(later, offer))
        assertNotNull(install(store, local))
        assertNull(update(later, offer)) // same build, different pointer
        val refreshed = offer.copy(selection = requireNotNull(store.effectiveSelection(module, null)))
        assertNotNull(store.install(module, later.tag, later.manifest, later.signature, update = refreshed) { archive.inputStream() })
        assertEquals(later.tag, store.selectedTag(module))
        assertNull(install(store, earlier)) // channel floor unchanged
    }

    @Test fun sameBuildFromDifferentTrustDomainRecordsActualTag() {
        val version = 8_001_800_000_000_000L
        val store = store(host = "host")
        assertNotNull(install(store, catalog("modules-local-v$version", version)))
        assertNotNull(install(store, catalog("modules-channel", version)))
        assertEquals("modules-channel", store.selectedTag(module))
        assertNull(install(store, catalog("modules-channel-old", version - 1)))
    }

    @Test fun bundleAuthenticatesBeforeExposingPackages() {
        val local = catalog("modules-local-v3", 3)
        val file = File(folder.root, "ambient-tv-modules-arm64-v8a-test.zip")
        fun write(vararg entries: Pair<String, ByteArray>) = ZipOutputStream(file.outputStream()).use { output ->
            for ((name, data) in entries) {
                output.putNextEntry(ZipEntry(name))
                output.write(data)
                output.closeEntry()
            }
        }
        write("manifest.json" to local.manifest, "manifest.json.sig" to local.signature,
            "monogram--arm64-v8a--baseline.zip" to archive)
        SystemModuleLocalBundle.open(file, trust()).use { bundle ->
            assertEquals(listOf(SystemModule.MONOGRAM), bundle.modules(SystemModule.entries))
            assertEquals(emptyList<SystemModule>(), bundle.modules(listOf(SystemModule.MPV)))
            val build = bundle.manifest.modules.single()
            assertEquals(archive.toList(), bundle.open(build).use { it.readBytes() }.toList())
            val installed = store().install(module, bundle.tag, bundle.manifestBytes, bundle.signature) { bundle.open(it) }
            assertEquals(3L, installed?.build?.version)
        }
        // Foreign entries, a channel catalog or a broken signature are refused before any package is read.
        write("manifest.json" to local.manifest, "manifest.json.sig" to local.signature, "../evil.so" to archive)
        reject { SystemModuleLocalBundle.open(file, trust()) }
        val channel = catalog("modules-channel", 4)
        write("manifest.json" to channel.manifest, "manifest.json.sig" to channel.signature)
        reject { SystemModuleLocalBundle.open(file, trust()) }
        write("manifest.json" to local.manifest, "manifest.json.sig" to local.signature.copyOf().also { it[0] = (it[0] + 1).toByte() })
        reject { SystemModuleLocalBundle.open(file, trust()) }
        file.writeBytes(byteArrayOf(1, 2, 3))
        reject { SystemModuleLocalBundle.open(file, trust()) }
    }
}
