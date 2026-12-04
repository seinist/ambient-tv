package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.validateNnedi3ShaderSource
import java.io.File

/**
 * File-only shader preparation. The player captures [MpvCasTransferProfile] on its owner
 * thread before dispatching here; [readSource] only reads the bundled resource bytes.
 */
internal class MpvImageShaderCache(
    private val shaderDir: File,
    immutableResources: Boolean,
    private val readSource: (Int?, String?) -> String,
) {
    // Custom/mutable loaders retain the original refresh semantics. Android APK raw resources
    // do not change during a player's lifetime, so production can memoize their prepared bytes.
    constructor(shaderDir: File, readSource: (Int?, String?) -> String) : this(shaderDir, false, readSource)

    private data class PreparedKey(val shader: MpvShaderAsset, val profile: MpvCasTransferProfile?, val gpuNextVulkan: Boolean)
    private val prepared = if (immutableResources) MpvPreparedShaderCache<PreparedKey>() else null

    fun materialize(shader: MpvShaderAsset, casProfile: MpvCasTransferProfile?, gpuNextVulkan: Boolean): File {
        val transferProfile = if (shader.transferAware) {
            requireNotNull(casProfile) { "No captured transfer profile available for ${shader.fileName}" }
        } else null
        val openGlVariant = !gpuNextVulkan && mpvOpenGlShaderAdapter(shader) != null
        // Files with RGB twins (any renderer: Vulkan RGB import, SVP resident, OpenGL zero-copy)
        // keep a name apart from the original bytes.
        val rgbVariant = mpvRgbTwin(shader, transferProfile) != MpvRgbTwin.NONE
        val cacheBaseName = when {
            openGlVariant -> shader.fileName.removeSuffix(".glsl") + (if (rgbVariant) "_opengl_rgb.glsl" else "_opengl.glsl")
            rgbVariant -> (shader.cacheFileName ?: shader.fileName).removeSuffix(".glsl").removeSuffix(".hook") + "_rgb.glsl"
            else -> shader.cacheFileName ?: shader.fileName
        }
        val fileName = transferProfile?.let {
            cacheBaseName.removeSuffix(".glsl") + "_" + it.suffix + ".glsl"
        } ?: cacheBaseName
        val shaderFile = File(shaderDir, fileName)
        fun prepare(): String {
            val resourceId = if (transferProfile?.singlePassHdr == true) MPV_CAS_HDR_RESOURCE else shader.resourceId
            val source = readSource(resourceId, shader.resourceName)
            return mpvShaderSourceFor(shader, source, transferProfile, openGl = !gpuNextVulkan)
        }
        fun valid(content: String): Boolean = shader.nnedi3Preset?.let { preset ->
            runCatching { validateNnedi3ShaderSource(content, preset) }.getOrDefault(false)
        } ?: if (transferProfile != null) {
            runCatching { mpvCasSourceValid(content, transferProfile, shader.casBlend) }.getOrDefault(false)
        } else true

        // APK updates can change shader bytes without changing the asset name. The per-player
        // cache never spans an APK update. Both paths verify disk content before reuse.
        return prepared?.materialize(PreparedKey(shader, transferProfile, gpuNextVulkan), shaderFile, ::prepare, ::valid)
            ?: installMpvShaderSource(shaderFile, prepare(), ::valid)
    }
}
