package com.ambient.tv.ui.gamepad.retro

import org.junit.Test
import kotlin.random.Random

class RetroPhysicalMotionTest {
    @Test fun normalizedDuplicatesAndStickyTriggerDiscovery() {
        val state = RetroPhysicalMotion()
        check(!state.update(0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        // An unmapped physical trigger can still supersede its duplicate digital key.
        check(state.update(0, 0, 0, 0, 0, 0, 0, 0, 1, 0))
        check(state.leftAxisSeen && !state.rightAxisSeen && !state.hasAnalog())
        check(!state.update(0, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        check(state.update(0, 0, 0, 0, 0, 0, 0, 0, 0, 1))
        check(state.leftAxisSeen && state.rightAxisSeen)
        check(!state.update(0, 0, 0, 0, 0, 0, 0, 0, 100, 200))
        check(state.update(4, 4, 1, -2, 3, -4, 5, 6, 100, 200))
        state.resetActions()
        check(state.axisButtons == 0 && state.hatButtons == 0)
        check(state.leftTrigger == 0 && state.rightTrigger == 0)
        check(state.hasAnalog() && state.leftX == 1 && state.rightY == -4)
        check(state.update(4, 4, 1, -2, 3, -4, 5, 6, 100, 200))
        state.resetAll()
        check(!state.hasAnalog() && state.axisButtons == 0 && state.hatButtons == 0)
        check(state.leftAxisSeen && state.rightAxisSeen)
        check(state.update(4, 4, 1, -2, 3, -4, 5, 6, 100, 200))
    }

    @Test fun matchesPreviousUnconditionalStateUpdatesOverRandomizedLifecycle() {
        val random = Random(594)
        repeat(64) {
            val state = RetroPhysicalMotion()
            val old = IntArray(8)
            val seen = BooleanArray(2)
            repeat(4000) {
                when (random.nextInt(10)) {
                    0 -> { state.resetActions(); old[0] = 0; old[1] = 0; old[6] = 0; old[7] = 0 }
                    1 -> { state.resetAll(); old.fill(0) }
                    else -> {
                        val values = if (random.nextBoolean()) old.copyOf()
                            else IntArray(8) { i -> if (i < 2) random.nextInt(65536)
                                else if (i < 6) random.nextInt(-32767, 32768) else random.nextInt(32768) }
                        val left = if (random.nextInt(5) == 0) random.nextInt(1, 32768) else 0
                        val right = if (random.nextInt(5) == 0) random.nextInt(1, 32768) else 0
                        val expected = !old.contentEquals(values) || (!seen[0] && left > 0) || (!seen[1] && right > 0)
                        check(state.update(values[0], values[1], values[2], values[3], values[4], values[5],
                            values[6], values[7], left, right) == expected)
                        values.copyInto(old)
                        seen[0] = seen[0] || left > 0
                        seen[1] = seen[1] || right > 0
                    }
                }
                check(state.axisButtons == old[0] && state.hatButtons == old[1])
                check(state.leftX == old[2] && state.leftY == old[3] && state.rightX == old[4] && state.rightY == old[5])
                check(state.leftTrigger == old[6] && state.rightTrigger == old[7])
                check(state.leftAxisSeen == seen[0] && state.rightAxisSeen == seen[1])
                check(state.hasAnalog() == (2..7).any { old[it] != 0 })
            }
        }
    }
}
