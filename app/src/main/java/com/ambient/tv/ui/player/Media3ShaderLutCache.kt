package com.ambient.tv.ui.player

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import com.ambient.tv.ui.performance.MemoryReclaimRegistry
import com.ambient.tv.ui.performance.ProcessMemoryReclaim
import com.ambient.tv.ui.performance.ReclaimPressure

/** Cache successful CPU-side resource loads only; never retain GL context-owned handles. */
internal class Media3ShaderResourceCache<K : Any, V : Any>(
    memory: MemoryReclaimRegistry = ProcessMemoryReclaim.registry,
) {
    private val generation = AtomicReference(ConcurrentHashMap<K, V>())
    private val loadLock = Any()

    init {
        memory.register(this) { owner, pressure ->
            if (pressure == ReclaimPressure.CRITICAL) owner.generation.set(ConcurrentHashMap())
        }
    }

    fun getOrLoad(key: K, load: () -> V?): V? {
        // Current upload callers hold their immutable CPU data. A pressure callback
        // detaches the cache generation without waiting for parsing or GPU upload.
        // An in-flight load can only fill its own retired map.
        return generation.get()[key] ?: synchronized(loadLock) {
            // Preserve the original single parser/upload-data producer even across
            // pressure generations. Trim itself never waits for this monitor.
            val values = generation.get()
            values[key] ?: load()?.also { values[key] = it }
        }
    }
}

/** The LUT as two RGBA8 planes (high and low byte of a 16-bit value) plus its range. */
internal class Media3RavuLutPlanes(val high: ByteArray, val low: ByteArray, val min: Float, val range: Float)

internal fun media3RavuLutPlanes(lut: FloatArray): Media3RavuLutPlanes {
    val min = lut.min()
    val range = (lut.max() - min).takeIf { it > 0f } ?: 1f
    val high = ByteArray(lut.size)
    val low = ByteArray(lut.size)
    lut.forEachIndexed { i, v ->
        val q = (((v - min) / range) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
        high[i] = (q ushr 8).toByte()
        low[i] = (q and 0xff).toByte()
    }
    return Media3RavuLutPlanes(high, low, min, range)
}

/** Decodes what the shader's `lut()` returns for one packed value (tests mirror the GLSL). */
internal fun media3RavuLutDecode(planes: Media3RavuLutPlanes, index: Int): Float {
    val q = (planes.high[index].toInt() and 0xff) * 256 + (planes.low[index].toInt() and 0xff)
    return q / 65535f * planes.range + planes.min
}

/** CPU-only packed RGBA planes. Arrays are read-only after construction; uploads copy their bytes. */
internal class Media3PackedLut(val width: Int, val height: Int, val planes: Media3RavuLutPlanes)

/** Kernel LUT stores the high/low bytes in R/G of one RGBA8 texel. */
internal class Media3PackedRgLut(val rgba: ByteArray, val min: Float, val range: Float)

internal fun media3PackRgLut(values: FloatArray): Media3PackedRgLut {
    if (values.isEmpty()) throw NoSuchElementException()
    var min = values[0]
    var max = min
    for (i in 1 until values.size) {
        val v = values[i]
        min = minOf(min, v)
        max = maxOf(max, v)
    }
    val range = (max - min).takeIf { it > 0f } ?: 1f
    val rgba = ByteArray(values.size * 4)
    for (i in values.indices) {
        val q = (((values[i] - min) / range) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
        rgba[i * 4] = (q ushr 8).toByte()
        rgba[i * 4 + 1] = (q and 0xff).toByte()
    }
    return Media3PackedRgLut(rgba, min, range)
}
