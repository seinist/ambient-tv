package com.ambient.tv.ui.player.backend

import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia

/** LibVLC 4 uses opaque string track IDs; keep stable session-local IDs for the common UI.
 * The stable Maven VLC 3 fallback is supported by the same adapter. */
internal class VlcTrackAccess(private var player: MediaPlayer) {
    data class Track(val id: Int, val name: String?, val language: String? = null, val codec: String? = null, val channels: Int? = null)
    private var methods = player.javaClass.methods.groupBy { it.name to it.parameterCount }
    val modern get() = ("getSelectedTrack" to 1) in methods
    private val ids = linkedMapOf<String, Int>()
    fun rebind(player: MediaPlayer) {
        if (this.player.javaClass != player.javaClass) methods = player.javaClass.methods.groupBy { it.name to it.parameterCount }
        this.player = player
    }
    // Same-playback controller replacement must preserve opaque VLC 4 IDs rather
    // than reinterpret an integer using the new controller's discovery order.
    fun snapshotIds(): Map<String, Int> = ids.toMap()
    fun restoreIds(snapshot: Map<String, Int>) {
        if (modern && ids.isEmpty()) ids.putAll(snapshot)
    }
    private fun id(raw: Any?): Int = when (raw) {
        is Number -> raw.toInt()
        is String -> ids.getOrPut(raw) { ids.size }
        else -> -1
    }
    private fun field(value: Any, name: String): Any? = ReflectiveMembers.value(value, name)
    private fun call(name: String, vararg args: Any): Any? = runCatching {
        methods[name to args.size]?.firstOrNull()?.invoke(player, *args)
    }.getOrNull()
    private fun legacyName(type: Int) = when (type) { 0 -> "Audio"; 1 -> "Video"; else -> "Spu" }
    fun mediaTracks(type: Int): List<Track> {
        if (modern) return (call("getTracks", type) as? Array<*>)?.filterNotNull()?.map(::track).orEmpty()
        val media = player.media ?: return emptyList()
        return try {
            val count = (ReflectiveMembers.call(media, "getTrackCount") as? Number)?.toInt() ?: 0
            val getTrack = media.javaClass.getMethod("getTrack", Int::class.javaPrimitiveType)
            (0 until count).mapNotNull { getTrack.invoke(media, it) }
                .filter { (field(it, "type") as? Number)?.toInt() == type }.map(::track)
        } catch (_: ReflectiveOperationException) { emptyList() }
        finally { media.release() }
    }
    private fun track(raw: Any): Track {
        val text = vlcTrackCodec(raw)
        return Track(id(field(raw, "id")), field(raw, "name") as? String ?: field(raw, "description") as? String,
            field(raw, "language") as? String, text, (field(raw, "channels") as? Number)?.toInt()?.takeIf { it > 0 })
    }
    private fun tracks(type: Int): Array<Track> = if (modern) mediaTracks(type).toTypedArray() else
        (call("get${legacyName(type)}Tracks") as? Array<*>)?.filterNotNull()?.map(::track)?.toTypedArray() ?: emptyArray()
    private fun selected(type: Int): Int = if (modern) call("getSelectedTrack", type)?.let { id(field(it, "id")) } ?: -1
        else (call("get${legacyName(type)}Track") as? Number)?.toInt() ?: -1
    private fun select(type: Int, selectedId: Int): Boolean {
        if (!modern) return call("set${legacyName(type)}Track", selectedId) as? Boolean ?: false
        if (selectedId < 0) { call("unselectTrackType", type); return true }
        val rawId = ids.entries.firstOrNull { it.value == selectedId }?.key ?: return false
        return call("selectTrack", rawId) as? Boolean ?: false
    }
    val audioTrack get() = selected(0)
    val videoTrack get() = selected(1)
    val spuTrack get() = selected(2)
    val currentVideoTrack get() = (if (modern) call("getSelectedTrack", 1) else call("getCurrentVideoTrack")) as? IMedia.VideoTrack
    val currentAudioTrack get() = (if (modern) call("getSelectedTrack", 0) else mediaAudioTrack()) as? IMedia.AudioTrack
    private fun mediaAudioTrack(): IMedia.AudioTrack? {
        val media = player.media ?: return null
        return try {
            val count = (ReflectiveMembers.call(media, "getTrackCount") as? Number)?.toInt() ?: 0
            val selected = audioTrack
            val getTrack = runCatching { media.javaClass.getMethod("getTrack", Int::class.javaPrimitiveType) }.getOrNull() ?: return null
            (0 until count).asSequence().mapNotNull { index ->
                runCatching { getTrack.invoke(media, index) as? IMedia.AudioTrack }.getOrNull()
            }.firstOrNull { id(field(it, "id")) == selected }
        } finally { media.release() }
    }
    fun getAudioTracks() = tracks(0)
    fun getVideoTracks() = tracks(1)
    fun getSpuTracks() = tracks(2)
    fun setAudioTrack(id: Int) = select(0, id)
    fun setVideoTrack(id: Int) = select(1, id)
    fun setSpuTrack(id: Int) = select(2, id)
}
