package com.ambient.tv.moonlight

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.InputDevice
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay

internal fun moonlightAccelerationFromG(value: Float): Float = value * 9.80665f
internal fun moonlightGyroDegrees(value: Float): Float = Math.toDegrees(value.toDouble()).toFloat()

/**
 * Run once per ownership/device/request event. Retry only when an explicitly
 * requested physical sensor could not be registered (vendor availability can lag
 * hotplug); otherwise suspend at the caller's event collector with no timer.
 */
internal suspend fun reconcileMoonlightMotion(
    allowed: () -> Boolean,
    refresh: () -> Boolean,
    stop: () -> Unit,
) {
    while (allowed()) {
        if (!refresh()) return
        delay(250)
    }
    stop()
}

/** Main-thread, host-requested sensor subscriptions; never use the phone sensor in place of
 * a physical gamepad. Android 12's input-device sensor implementation is excluded conservatively. */
internal class MoonlightPhysicalMotion(
    private val deviceForPort: (Int) -> Int?,
    private val assignmentForPort: (Int) -> Long,
    private val generation: () -> Long?,
    private val requestedRate: (Int, Byte, Long, Long) -> Int,
    private val send: (Int, Byte, Float, Float, Float, Long, Long) -> Unit,
) {
    private data class Key(val port: Int, val device: Int, val assignment: Long,
                           val generation: Long, val type: Byte, val rate: Int)
    private data class Subscription(val manager: SensorManager, val listener: SensorEventListener)
    private val subscriptions = mutableMapOf<Key, Subscription>()

    /** True only when a positive host demand remains unfulfilled. */
    fun refresh(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val sessionGeneration = generation() ?: run { stop(); return false }
        val desired = buildSet {
            for (port in 0..3) {
                val device = deviceForPort(port) ?: continue
                val assignment = assignmentForPort(port)
                if (assignment == 0L) continue
                for (type in listOf(1.toByte(), 2.toByte())) {
                    val rate = requestedRate(port, type, assignment, sessionGeneration).coerceIn(0, 120)
                    if (rate > 0) add(Key(port, device, assignment, sessionGeneration, type, rate))
                }
            }
        }
        for (key in subscriptions.keys.toList()) {
            if (key !in desired) remove(key)
        }
        for (key in desired) {
            if (key in subscriptions) continue
            val manager = runCatching { InputDevice.getDevice(key.device)?.sensorManager }.getOrNull() ?: continue
            val sensorType = if (key.type == 1.toByte()) Sensor.TYPE_ACCELEROMETER else Sensor.TYPE_GYROSCOPE
            val sensor = runCatching { manager.getDefaultSensor(sensorType) }.getOrNull() ?: continue
            val listener = object : SensorEventListener {
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                override fun onSensorChanged(event: SensorEvent) {
                    if (subscriptions[key]?.listener !== this || deviceForPort(key.port) != key.device ||
                        assignmentForPort(key.port) != key.assignment ||
                        requestedRate(key.port, key.type, key.assignment, key.generation) != key.rate ||
                        event.values.size < 3) return
                    val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
                    if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
                    if (key.type == 2.toByte())
                        send(key.port, key.type, moonlightGyroDegrees(x), moonlightGyroDegrees(y), moonlightGyroDegrees(z), key.assignment, key.generation)
                    else send(key.port, key.type, x, y, z, key.assignment, key.generation)
                }
            }
            if (runCatching { manager.registerListener(listener, sensor, 1_000_000 / key.rate) }.getOrDefault(false))
                subscriptions[key] = Subscription(manager, listener)
        }
        return desired.any { it !in subscriptions }
    }

    private fun remove(key: Key) {
        val subscription = subscriptions.remove(key) ?: return
        runBestEffort { subscription.manager.unregisterListener(subscription.listener) }
    }

    fun stop() { subscriptions.keys.toList().forEach(::remove) }

    companion object {
        fun availableMask(device: InputDevice?): Int {
            if (Build.VERSION.SDK_INT < 33 || device == null) return 0
            return runCatching {
                val manager = device.sensorManager
                (if (manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null) 1 else 0) or
                    (if (manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null) 2 else 0)
            }.getOrDefault(0)
        }
    }
}
