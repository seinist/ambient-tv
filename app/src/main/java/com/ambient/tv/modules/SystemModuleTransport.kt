package com.ambient.tv.modules

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Fixed-origin GitHub release transport. No URLs or trust keys from unsigned metadata. */
internal class SystemModuleTransport(private val transfer: SystemModuleDownload = SystemModuleDownload()) {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .build()

    /** Blocking I/O; invoke from a background worker, not the main thread. */
    fun install(
        store: SystemModuleStore,
        module: SystemModule,
        tag: String,
        profile: String = "baseline",
        validateCandidate: (SystemModuleStore.Package) -> Unit = {},
        compatible: (SystemModuleBuild) -> Boolean = { true },
    ): SystemModuleStore.Package? {
        return installCatalog(store, module, readCatalog(tag), profile, validateCandidate, compatible)
    }

    fun installLatest(
        store: SystemModuleStore,
        module: SystemModule,
        profile: String = "baseline",
        validateCandidate: (SystemModuleStore.Package) -> Unit = {},
        compatible: (SystemModuleBuild) -> Boolean = { true },
        update: SystemModuleUpdateOffer? = null,
        bundledVersion: Long? = null,
    ): SystemModuleStore.Package? {
        val catalog = store.latestCatalog(module, releaseTags(module).map(::readCatalog), profile, compatible)
        transfer.check()
        return catalog?.let { installCatalog(store, module, it, profile, validateCandidate, compatible, update, bundledVersion) }
    }

    /** Newest compatible signed build of [module] among [tags], without downloading a payload. */
    fun latestBuild(
        store: SystemModuleStore,
        module: SystemModule,
        tags: List<String>,
        profile: String = "baseline",
        compatible: (SystemModuleBuild) -> Boolean = { true },
    ): SystemModuleBuild? = store.latestBuild(module,
        tags.asSequence().filter { holds(it, module) }.map(::readCatalog), profile, compatible)?.second

    /** Every module release tag, from one bounded listing shared by all modules of an update check. */
    fun allReleaseTags(): List<String> = releaseTagsMatching { true }

    // One engine release holds several engines: an update check over all of them reads its catalog once.
    private val catalogs = HashMap<String, SystemModuleStore.SignedCatalog>()

    private fun readCatalog(tag: String): SystemModuleStore.SignedCatalog {
        require(Regex("modules-[A-Za-z0-9][A-Za-z0-9._-]{0,100}").matches(tag))
        synchronized(catalogs) { catalogs[tag] }?.let { return it }
        transfer.check()
        val manifest = readMetadata(releaseUrl(tag, "manifest.json"), SystemModuleChannel.MAX_MANIFEST_BYTES)
        val signature = readMetadata(releaseUrl(tag, "manifest.json.sig"), 256)
        return SystemModuleStore.SignedCatalog(tag, manifest, signature).also { catalog ->
            synchronized(catalogs) { if (catalogs.size < MAX_CACHED_CATALOGS) catalogs[tag] = catalog }
        }
    }

    private fun installCatalog(
        store: SystemModuleStore,
        module: SystemModule,
        catalog: SystemModuleStore.SignedCatalog,
        profile: String,
        validateCandidate: (SystemModuleStore.Package) -> Unit,
        compatible: (SystemModuleBuild) -> Boolean,
        update: SystemModuleUpdateOffer? = null,
        bundledVersion: Long? = null,
    ): SystemModuleStore.Package? {
        transfer.check()
        return store.install(module, catalog.tag, catalog.manifest, catalog.signature, profile, validateCandidate = { pkg ->
            transfer.update(SystemModuleDownload.VERIFYING)
            validateCandidate(pkg)
            transfer.check()
        }, compatible = { build ->
            transfer.check()
            compatible(build)
        }, beforePublish = transfer::beginPublication, update = update, bundledVersion = bundledVersion) { build ->
            transfer.update(0)
            open(releaseUrl(catalog.tag, build.asset), build.size, exactSize = true)
        }.also { transfer.check() }
    }

    /** Lazy, bounded discovery. Every candidate must still be authenticated by install(). */
    fun releaseTags(module: SystemModule): Sequence<String> = releaseTagSequence { holds(it, module) }

    private fun releaseTagsMatching(accept: (String) -> Boolean): List<String> = releaseTagSequence(accept).toList()

    private fun releaseTagSequence(accept: (String) -> Boolean): Sequence<String> = sequence {
        val seen = mutableSetOf<String>()
        for (page in 1..10) {
            val url = HttpUrl.Builder().scheme("https").host("api.github.com")
                .addPathSegments("repos/seinist/ambient-tv/releases")
                .addQueryParameter("per_page", "100").addQueryParameter("page", page.toString()).build()
            val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
                .header("Accept-Encoding", "identity").build()
            val raw = transfer.attach(client.newCall(request)).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Module catalog HTTP ${response.code}")
                val body = response.body
                if (body.contentLength() > 8 * 1024 * 1024) throw IOException("Release catalog too large")
                val out = java.io.ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        transfer.check()
                        val n = input.read(buffer)
                        if (n == -1) break
                        if (n == 0 || n > 8 * 1024 * 1024 - out.size()) throw IOException("Release catalog exceeds bounds")
                        out.write(buffer, 0, n)
                    }
                }
                out.toString("UTF-8")
            }
            val releases = org.json.JSONArray(raw)
            if (releases.length() > 100) throw IOException("Release page exceeds bounds")
            for (i in 0 until releases.length()) {
                val item = releases.getJSONObject(i)
                val tag = item.optString("tag_name")
                if (!item.optBoolean("draft") && !item.optBoolean("prerelease") &&
                    tag.startsWith("modules-") && !SystemModuleChannel.isLocalTag(tag) && accept(tag) &&
                    Regex("modules-[A-Za-z0-9][A-Za-z0-9._-]{0,100}").matches(tag) && seen.add(tag)) yield(tag)
            }
            if (releases.length() < 100) return@sequence
        }
        throw IOException("Module release history exceeds search limit")
    }

    private fun releaseUrl(tag: String, asset: String): HttpUrl = HttpUrl.Builder()
        .scheme("https").host("github.com")
        .addPathSegments("seinist/ambient-tv/releases/download")
        .addPathSegment(tag).addPathSegment(asset).build()

    private fun readMetadata(url: HttpUrl, limit: Int): ByteArray =
        open(url, limit.toLong()).use { input ->
            val bytes = ByteArray(limit + 1)
            var count = 0
            while (count < bytes.size) {
                val n = input.read(bytes, count, bytes.size - count)
                if (n == -1) break
                if (n == 0) throw IOException("Module response made no progress")
                count += n
            }
            if (count !in 1..limit) throw SystemModuleTrustException("Module metadata exceeds bounds")
            bytes.copyOf(count)
        }

    private fun open(initial: HttpUrl, limit: Long, exactSize: Boolean = false): InputStream {
        var url = initial
        repeat(6) {
            if (!allowed(url) || (url.host == "github.com" && url.encodedPath != initial.encodedPath))
                throw SystemModuleTrustException("Untrusted module download origin or repository path")
            val response = transfer.attach(client.newCall(Request.Builder().url(url)
                .header("Accept-Encoding", "identity").get().build())).execute()
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                response.use {
                    url = response.header("Location")?.let(url::resolve)
                        ?: throw IOException("Invalid module redirect")
                }
                return@repeat
            }
            try {
                if (response.code != 200) throw IOException("Module download HTTP ${response.code}")
                val body = response.body
                if (response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false)
                    throw SystemModuleTrustException("Unexpected module transfer encoding")
                val length = body.contentLength()
                if (length == 0L || length > limit || (exactSize && length >= 0L && length != limit))
                    throw SystemModuleTrustException("Module response exceeds bounds")
                return object : FilterInputStream(body.byteStream()) {
                    private var count = 0L
                    private fun account(n: Int): Int {
                        transfer.check()
                        if (n > 0) {
                            count += n
                            if (count > limit) throw SystemModuleTrustException("Module response exceeds bounds")
                            if (exactSize) transfer.update((count * 100 / limit).toInt())
                        } else if (n == -1 && exactSize) {
                            if (count != limit) throw SystemModuleTrustException("Module response is truncated")
                            transfer.update(SystemModuleDownload.VERIFYING)
                        }
                        return n
                    }
                    override fun read(): Int {
                        val byte = super.read()
                        account(if (byte == -1) -1 else 1)
                        return byte
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int =
                        account(super.read(b, off, len))
                    override fun skip(n: Long): Long = 0L
                    override fun markSupported(): Boolean = false
                    override fun close() {
                        response.close()
                    }
                }
            } catch (e: Exception) {
                response.close()
                throw e
            }
        }
        throw IOException("Too many module download redirects")
    }

    companion object {
        internal fun allowed(url: HttpUrl): Boolean =
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
                url.host in setOf("github.com", "release-assets.githubusercontent.com",
                    "objects.githubusercontent.com", "github-releases.githubusercontent.com")

        private const val MAX_CACHED_CATALOGS = 64
        /** "Ambient TV Engines – <date>": modules-<YYYYMMDD>-<run ID>, one signed catalog for several engines. */
        private val ENGINE_RELEASE = Regex("modules-[0-9]{8}-[1-9][0-9]{0,17}")

        /** Releases that may carry [module]: its own (modules-<id>-v<run>) and every engine release. */
        internal fun holds(tag: String, module: SystemModule): Boolean =
            tag.startsWith("modules-${module.id}-") || ENGINE_RELEASE.matches(tag)
    }
}
