package com.ambient.tv.ui.player

/** Values are immutable after configuration and compared exactly, not by tolerance. */
internal class Media3KernelPassUniforms(
    val inputSize: FloatArray,
    val direction: FloatArray,
    val sigmoid: FloatArray,
    val filterScale: FloatArray,
    val antiRing: FloatArray,
)

/** A linked program keeps its uniforms between draws, even when other programs are used. */
internal class Media3KernelUniformState {
    private var applied: Media3KernelPassUniforms? = null

    fun invalidate() { applied = null }

    fun apply(next: Media3KernelPassUniforms, upload: (String, FloatArray) -> Unit, verify: () -> Unit) {
        val previous = applied
        // A failed GL upload may already have changed some values. Retry all on the next pass.
        applied = null
        if (previous == null || !previous.inputSize.contentEquals(next.inputSize)) upload("uInputSize", next.inputSize)
        if (previous == null || !previous.direction.contentEquals(next.direction)) upload("uDir", next.direction)
        if (previous == null || !previous.sigmoid.contentEquals(next.sigmoid)) upload("uSigmoid", next.sigmoid)
        if (previous == null || !previous.filterScale.contentEquals(next.filterScale)) upload("uFilterScale", next.filterScale)
        if (previous == null || !previous.antiRing.contentEquals(next.antiRing)) upload("uAntiRing", next.antiRing)
        verify()
        applied = next
    }
}
