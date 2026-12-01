package com.ambient.tv.ui.player

/** CPU-only MPV hook block fields; no shader source or GL objects retained globally. */
internal class Media3HookBlock(
    val firstLine: String,
    val description: String?,
    val bindings: List<String>,
    val saves: List<String>,
    val body: String,
    val hasCompute: Boolean,
    val computeMetadata: Media3HookComputeMetadata? = null,
)

/** Optional fields consumed only by compute-model parsers. */
internal class Media3HookComputeMetadata(
    val compute: String?,
    val width: String?,
    val height: String?,
    val hasLumaHook: Boolean,
)

/** Scan each line once, copying only directive values and the final GLSL body. */
internal fun media3HookBlock(
    source: String, start: Int, end: Int, rawSaves: Boolean = false, readComputeMetadata: Boolean = false,
): Media3HookBlock {
    var firstLine = ""
    var description: String? = null
    val bindings = ArrayList<String>()
    val saves = ArrayList<String>()
    val body = StringBuilder()
    var hasCompute = false
    var compute: String? = null
    var width: String? = null
    var height: String? = null
    var hasLumaHook = false
    var pos = start
    while (pos < end) {
        var lineEnd = pos
        while (lineEnd < end && source[lineEnd] != '\n' && source[lineEnd] != '\r') lineEnd++
        val length = lineEnd - pos
        if (pos == start) firstLine = source.substring(pos, lineEnd)
        if (length >= 3 && source.startsWith("//!", pos)) {
            when {
                length >= 8 && source.startsWith("//!DESC ", pos) -> {
                    if (description == null) description = source.substring(pos + 8, lineEnd).trim()
                }
                length >= 8 && source.startsWith("//!BIND ", pos) ->
                    bindings.add(source.substring(pos + 8, lineEnd).trim())
                length >= 8 && source.startsWith("//!SAVE ", pos) ->
                    saves.add(if (rawSaves) source.substring(pos, lineEnd) else source.substring(pos + 8, lineEnd).trim())
                length == 10 && source.startsWith("//!COMPUTE", pos) -> hasCompute = true
                readComputeMetadata -> when {
                    compute == null && length >= 11 && source.startsWith("//!COMPUTE ", pos) ->
                        compute = source.substring(pos + 11, lineEnd)
                    width == null && length >= 9 && source.startsWith("//!WIDTH ", pos) ->
                        width = source.substring(pos + 9, lineEnd)
                    height == null && length >= 10 && source.startsWith("//!HEIGHT ", pos) ->
                        height = source.substring(pos + 10, lineEnd)
                    length == 12 && source.startsWith("//!HOOK LUMA", pos) -> hasLumaHook = true
                }
            }
        } else {
            body.append(source, pos, lineEnd).append('\n')
        }
        pos = lineEnd + 1
        if (lineEnd < end && source[lineEnd] == '\r' && pos < end && source[pos] == '\n') pos++
    }
    return Media3HookBlock(firstLine, description, bindings, saves, body.toString().trim(), hasCompute,
        if (readComputeMetadata) Media3HookComputeMetadata(compute, width, height, hasLumaHook) else null)
}
