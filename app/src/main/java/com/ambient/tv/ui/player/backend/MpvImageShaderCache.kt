package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.validateNnedi3ShaderSource
import java.io.File

/**
 * File-only shader preparation. The player captures [MpvCasTransferProfile] on its owner
 * thread before dispatching here; [readSource] only reads the bundled resource bytes.
 */
internal class MpvImageShaderCache(
    private val shaderDir: File,
    private val readSource: (Int?, String?) -> String,
) {
    fun materialize(shader: MpvShaderAsset, casProfile: MpvCasTransferProfile?, gpuNextVulkan: Boolean): File {
        val transferProfile = if (shader.transferAware) {
            requireNotNull(casProfile) { "No captured transfer profile available for ${shader.fileName}" }
        } else null
        val openGlVariant = !gpuNextVulkan && mpvOpenGlShaderAdapter(shader) != null
        val cacheBaseName = if (openGlVariant) shader.fileName.removeSuffix(".glsl") + "_opengl.glsl"
            else shader.cacheFileName ?: shader.fileName
        val fileName = transferProfile?.let {
            cacheBaseName.removeSuffix(".glsl") + "_" + it.suffix + ".glsl"
        } ?: cacheBaseName
        val shaderFile = File(shaderDir, fileName)
        val resourceId = if (transferProfile?.singlePassHdr == true) MPV_CAS_HDR_RESOURCE else shader.resourceId
        val source = readSource(resourceId, shader.resourceName)
        val transformed = mpvShaderSourceFor(shader, source, transferProfile, openGl = !gpuNextVulkan)
        fun valid(content: String): Boolean = shader.nnedi3Preset?.let { preset ->
            runCatching { validateNnedi3ShaderSource(content, preset) }.getOrDefault(false)
        } ?: if (transferProfile != null) {
            runCatching { mpvCasSourceValid(content, transferProfile, shader.casBlend) }.getOrDefault(false)
        } else true

        // APK updates can change shader bytes without changing the asset name. Validate the
        // new source once, compare cached bytes once, and publish without removing a live file.
        return installMpvShaderSource(shaderFile, transformed, ::valid)
    }
}
