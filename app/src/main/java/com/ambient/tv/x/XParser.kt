package com.ambient.tv.x

import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Reads x.com's GraphQL timelines. The responses nest posts differently per timeline (home,
 * search, profile grid, bookmarks, conversation modules) and X reshuffles them often, so the
 * parser does not follow fixed paths: it walks the document in order and takes every post
 * result and the bottom cursor it meets. Promoted entries are skipped.
 */
object XParser {
    fun posts(root: JsonElement): XPage<XPost> {
        val posts = LinkedHashMap<String, XPost>()
        var cursor: String? = null
        fun walk(element: JsonElement) {
            when (element) {
                is JsonArray -> element.forEach(::walk)
                is JsonObject -> {
                    val entryId = element.string("entryId")
                    if (entryId != null && (entryId.startsWith("promoted") || entryId.contains("-promoted-"))) return
                    if (element.string("cursorType") == "Bottom") element.string("value")?.let { cursor = it }
                    val post = tweet(element)
                    if (post != null) {
                        posts.putIfAbsent(post.id, post)
                        return // Quoted and reposted originals are read by [tweet], not listed on their own.
                    }
                    if (element.string("__typename") == "TimelineTimelineCursor" && element.string("cursorType") == "Bottom") return
                    element.values.forEach(::walk)
                }
                else -> Unit
            }
        }
        walk(root)
        return XPage(posts.values.toList(), cursor)
    }

    fun users(root: JsonElement): XPage<XUser> {
        val users = LinkedHashMap<String, XUser>()
        var cursor: String? = null
        fun walk(element: JsonElement) {
            when (element) {
                is JsonArray -> element.forEach(::walk)
                is JsonObject -> {
                    if (element.string("cursorType") == "Bottom") element.string("value")?.let { cursor = it }
                    val user = user(element)
                    if (user != null) { users.putIfAbsent(user.id, user); return }
                    element.values.forEach(::walk)
                }
                else -> Unit
            }
        }
        walk(root)
        return XPage(users.values.toList(), cursor)
    }

    /** The `user.result` of a user lookup, or null. */
    fun singleUser(root: JsonElement): XUser? {
        var found: XUser? = null
        fun walk(element: JsonElement) {
            if (found != null) return
            when (element) {
                is JsonArray -> element.forEach(::walk)
                is JsonObject -> user(element)?.let { found = it } ?: element.values.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return found
    }

    /** First GraphQL error message, for logs and the error panel. */
    fun error(root: JsonElement): String? =
        ((root as? JsonObject)?.get("errors") as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.string("message") }

    /** Numeric codes of the answer's errors (REST and GraphQL use the same list). */
    fun errorCodes(root: JsonElement): List<Int> =
        ((root as? JsonObject)?.get("errors") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.int("code") }

    /** Feature flags a GraphQL call reported as missing ("The following features cannot be null: a, b"). */
    fun missingFeatures(message: String?): List<String> {
        val list = message?.substringAfter("cannot be null:", "")?.trim().orEmpty()
        return list.split(',').map { it.trim() }.filter { it.matches(Regex("""[a-z0-9_]+""")) }
    }

    internal fun tweet(node: JsonObject): XPost? {
        val result = when (node.string("__typename")) {
            "TweetWithVisibilityResults" -> node.obj("tweet") ?: return null
            "Tweet" -> node
            null -> node.takeIf { it.string("rest_id") != null && it.obj("legacy")?.string("created_at") != null } ?: return null
            else -> return null
        }
        val legacy = result.obj("legacy") ?: return null
        val id = result.string("rest_id") ?: legacy.string("id_str") ?: return null
        val author = result.obj("core")?.obj("user_results")?.obj("result")?.let(::user) ?: return null
        // A repost lists the original post, credited to the account that reposted it.
        legacy.obj("retweeted_status_result")?.obj("result")?.let(::unwrap)?.let { original ->
            tweet(original)?.let {
                return it.copy(repostedBy = author, repostedAtMs = legacy.string("created_at")?.let(::parseDate))
            }
        }
        var media = media(legacy)
        var sensitive = legacy.boolean("possibly_sensitive") == true
        val quotedPost = result.obj("quoted_status_result")?.obj("result")?.let(::unwrap)?.let(::tweet)
        // A quote without a video of its own plays the quoted post's video; one without any media
        // shows the quoted post's photos (and takes the quoted post's sensitivity either way).
        if (media.none { it.playable }) {
            quotedPost?.takeIf { quoted -> quoted.media.any { it.playable } || (media.none { it.shown } && quoted.media.any { it.shown }) }
                ?.let { quoted -> media = quoted.media; sensitive = sensitive || quoted.sensitive }
        }
        return XPost(
            id = id,
            author = author,
            text = postText(result, legacy),
            createdAtMs = legacy.string("created_at")?.let(::parseDate) ?: 0L,
            media = media,
            sensitive = sensitive,
            // One level: a quote inside the quote is not shown.
            quoted = quotedPost?.copy(quoted = null),
        )
    }

    /**
     * The post's text as x.com shows it: the long form of a long post, short links (t.co) replaced
     * by their targets, without the links to its own media and to the quoted post (both shown as
     * such), without the leading @names of a reply (x.com shows them as "Replying to"), and with
     * HTML entities (&amp; …) decoded.
     */
    private fun postText(result: JsonObject, legacy: JsonObject): String {
        val note = result.obj("note_tweet")?.obj("note_tweet_results")?.obj("result")
        val raw = note?.string("text") ?: legacy.string("full_text") ?: ""
        val hidden = buildSet {
            (legacy.obj("extended_entities")?.array("media") ?: legacy.obj("entities")?.array("media")).orEmpty()
                .mapNotNullTo(this) { (it as? JsonObject)?.string("url") }
            legacy.obj("quoted_status_permalink")?.string("url")?.let(::add)
        }
        val links = (note?.obj("entity_set")?.array("urls").orEmpty() + legacy.obj("entities")?.array("urls").orEmpty())
            .mapNotNull { it as? JsonObject }
            .mapNotNull { link -> link.string("url")?.let { it to (link.string("expanded_url") ?: it) } }
            .toMap()
        var text = hidden.fold(raw) { acc, link -> acc.replace(link, "") }
        text = T_CO.replace(text) { match -> links[match.value] ?: match.value }
        if (legacy.string("in_reply_to_status_id_str") != null) text = text.replaceFirst(REPLY_MENTIONS, "")
        return decodeEntities(text).lines().joinToString("\n") { it.trimEnd() }.trim()
    }

    private val T_CO = Regex("""https://t\.co/[A-Za-z0-9]+""")
    private val REPLY_MENTIONS = Regex("""^(?:@\w{1,15}\s+)+""")

    /** x.com escapes &, < and > in post text (and quotes in some answers). */
    internal fun decodeEntities(text: String): String =
        text.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    private fun unwrap(node: JsonObject): JsonObject =
        if (node.string("__typename") == "TweetWithVisibilityResults") node.obj("tweet") ?: node else node

    private fun media(legacy: JsonObject): List<XMedia> =
        (legacy.obj("extended_entities")?.array("media") ?: legacy.obj("entities")?.array("media") ?: JsonArray(emptyList()))
            .mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val kind = when (item.string("type")) {
                    "video" -> XMediaKind.VIDEO
                    "animated_gif" -> XMediaKind.GIF
                    "photo" -> XMediaKind.PHOTO
                    else -> return@mapNotNull null
                }
                val info = item.obj("video_info")
                val size = item.obj("original_info")
                XMedia(
                    kind = kind,
                    thumbnailUrl = item.string("media_url_https"),
                    width = size?.int("width") ?: 0,
                    height = size?.int("height") ?: 0,
                    durationMs = info?.long("duration_millis") ?: 0L,
                    variants = info?.array("variants").orEmpty().mapNotNull { variant ->
                        val v = variant as? JsonObject ?: return@mapNotNull null
                        val url = v.string("url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                        XVariant(url, v.string("content_type").orEmpty(), v.int("bitrate") ?: 0)
                    },
                )
            }

    internal fun user(node: JsonObject): XUser? {
        if (node.string("__typename") != "User") return null
        val id = node.string("rest_id") ?: return null
        val core = node.obj("core")
        val legacy = node.obj("legacy")
        val screenName = core?.string("screen_name") ?: legacy?.string("screen_name") ?: return null
        val name = core?.string("name") ?: legacy?.string("name") ?: screenName
        val avatar = node.obj("avatar")?.string("image_url") ?: legacy?.string("profile_image_url_https")
        // "_normal" is a 48 px thumbnail; "_400x400" is the sharp version of the same image.
        return XUser(id, screenName, name, avatar?.replace("_normal.", "_400x400."))
    }

    private fun parseDate(value: String): Long? = runCatching {
        SimpleDateFormat("EEE MMM dd HH:mm:ss Z yyyy", Locale.US).parse(value)?.time
    }.getOrNull()

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.array(key: String) = this[key] as? JsonArray
    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.contentOrNull
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.boolean(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull
}
