package com.ambient.tv.ui.gamepad.retro

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Test

class RetroPortSnapshotTest {
    @Test fun unchangedSamplesReuseIdentityAndNeutralIsShared() {
        val ports = RetroPortSnapshots(4)
        val neutral = RetroPortSnapshot.NEUTRAL
        for (port in -1..4) check(ports.get(port) === neutral)
        for (port in 0..3) {
            check(!ports.publish(port, 0, 0, 0, 0, 0, 0, 0))
            check(ports.publish(port, 1, -32767, 32767, -1, 1, 123, 456))
            val sample = ports.get(port)
            check(sample.buttons == 1)
            check(sample.analog(0, 0) == -32767 && sample.analog(0, 1) == 32767)
            check(sample.analog(1, 0) == -1 && sample.analog(1, 1) == 1)
            check(sample.trigger(0) == 123 && sample.trigger(1) == 456)
            for (index in -2..3) for (axis in -2..3) {
                if (index !in 0..1 || axis !in 0..1) check(sample.analog(index, axis) == 0)
                if (index !in 0..1) check(sample.trigger(index) == 0)
            }
            repeat(1000) {
                check(!ports.publish(port, 1, -32767, 32767, -1, 1, 123, 456))
                check(ports.get(port) === sample)
            }
            check(ports.publish(port, 0, 0, 0, 0, 0, 0, 0))
            check(ports.get(port) === neutral)
            check(sample.buttons == 1 && sample.leftX == -32767)
        }
    }

    @Test fun readersNeverSeeMixedFieldsAcrossConcurrentPublication() {
        val ports = RetroPortSnapshots(4)
        val ready = CountDownLatch(4)
        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>()
        val readers = List(4) {
            thread {
                ready.countDown()
                try {
                    do {
                        for (port in 0..3) {
                            val sample = ports.get(port)
                            val v = sample.buttons
                            if (v == 0) check(sample === RetroPortSnapshot.NEUTRAL)
                            else {
                                check(sample.leftX == v && sample.leftY == -v)
                                check(sample.rightX == -v && sample.rightY == v)
                                check(sample.leftTrigger == v && sample.rightTrigger == v)
                            }
                        }
                    } while (!done.get())
                } catch (error: Throwable) { failure.compareAndSet(null, error) }
            }
        }
        try {
            ready.await()
            repeat(100_000) { n ->
                val v = n % 32767 + 1
                val port = n % 4
                check(ports.publish(port, v, v, -v, -v, v, v, v))
                check(!ports.publish(port, v, v, -v, -v, v, v, v))
                if (n % 11 == 0) check(ports.publish(port, 0, 0, 0, 0, 0, 0, 0))
            }
        } finally {
            done.set(true)
            readers.forEach { it.join() }
        }
        failure.get()?.let { throw it }
    }

    @Test fun everyComponentChangePublishesExactlyOnceAndOtherPortsRemainUnchanged() {
        val ports = RetroPortSnapshots(4)
        val values = IntArray(7)
        val initial = List(4) { ports.get(it) }
        fun publish() = ports.publish(2, values[0], values[1], values[2], values[3], values[4], values[5], values[6])
        for (field in values.indices) {
            val old = ports.get(2)
            values[field] = field + 1
            check(publish())
            val next = ports.get(2)
            check(next !== old)
            check(!publish() && ports.get(2) === next)
            check(listOf(next.buttons, next.leftX, next.leftY, next.rightX, next.rightY,
                next.leftTrigger, next.rightTrigger) == values.toList())
            for (port in listOf(0, 1, 3)) check(ports.get(port) === initial[port])
        }
    }
}
