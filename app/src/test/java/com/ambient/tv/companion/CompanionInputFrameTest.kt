package com.ambient.tv.companion

import org.junit.Assert.*
import org.junit.Test

class CompanionInputFrameTest {
    private fun mouse(dx: Float = 0f, dy: Float = 0f, buttons: Int = 0) =
        CompanionPointerState(kind = "mouse", dx = dx, dy = dy, buttons = buttons)

    @Test fun immediateButtonAndPeriodicSenderConsumeTheSameDeltaOnlyOnce() {
        val frame = CompanionInputFrame()
        val sent = mutableListOf<CompanionGamepadState>()
        val offer: (CompanionGamepadState) -> Boolean = { sent += it; true }
        frame.pointer(mouse(), offer)
        frame.pointer(mouse(.25f, -.125f), offer)
        frame.value = frame.value.copy(buttons = 1)
        assertTrue(frame.send(offer))
        assertEquals(.25f, sent.last().pointer!!.dx, 0f)
        assertEquals(-.125f, sent.last().pointer!!.dy, 0f)
        assertEquals(mouse(), frame.value.pointer)
        assertTrue(frame.send(offer))
        assertEquals(mouse(), sent.last().pointer)
        assertEquals(1, sent.last().buttons)
    }

    @Test fun equalRelativeSamplesAreNewMotionAndRejectedSamplesAreNotConsumed() {
        val frame = CompanionInputFrame()
        val sent = mutableListOf<CompanionGamepadState>()
        val offer: (CompanionGamepadState) -> Boolean = { sent += it; true }
        frame.pointer(mouse(), offer)
        frame.pointer(mouse(.25f), offer)
        val first = frame.value
        assertFalse(frame.send({ false }))
        assertEquals(first, frame.value)
        assertTrue(frame.send(offer))
        frame.pointer(mouse(.25f), offer)
        assertEquals(first, frame.value)
        assertTrue(companionNeedsInputSample(frame.value, first, false))
        assertTrue(frame.send(offer))
        assertEquals(.5f, sent.sumOf { (it.pointer?.dx ?: 0f).toDouble() }.toFloat(), 0f)
        assertFalse(companionNeedsInputSample(frame.value, frame.value, false))
        assertTrue(companionNeedsInputSample(frame.value, frame.value, true))
    }

    @Test fun overflowAndPointerEdgesKeepAllAcceptedSegmentsInOrder() {
        val frame = CompanionInputFrame()
        val sent = mutableListOf<CompanionGamepadState>()
        val offer: (CompanionGamepadState) -> Boolean = { sent += it; true }
        frame.pointer(mouse(), offer)
        frame.pointer(mouse(.75f, -.75f), offer)
        frame.pointer(mouse(.5f, -.5f), offer)
        frame.pointer(mouse(buttons = 1), offer)
        frame.pointer(mouse(.25f, .5f, buttons = 1), offer)
        frame.pointer(null, offer)
        assertEquals(listOf(mouse(), mouse(.75f, -.75f), mouse(.5f, -.5f),
            mouse(buttons = 1), mouse(.25f, .5f, buttons = 1), null), sent.map { it.pointer })
        assertNull(frame.value.pointer)
    }

    @Test fun mixedMotionAndButtonEdgeNeverRelabelsThePreviousMouseSegment() {
        val frame = CompanionInputFrame()
        val sent = mutableListOf<CompanionGamepadState>()
        val offer: (CompanionGamepadState) -> Boolean = { sent += it; true }
        frame.pointer(mouse(), offer)
        frame.pointer(mouse(.25f), offer)
        frame.pointer(mouse(.5f, buttons = 1), offer)
        assertEquals(listOf(mouse(), mouse(.25f), mouse(.5f, buttons = 1)), sent.map { it.pointer })
        assertEquals(mouse(buttons = 1), frame.value.pointer)
        frame.pointer(mouse(buttons = 1), offer)
        assertEquals(3, sent.size)
    }

    @Test fun rejectedOldTravelDoesNotCrossAnInputModeChange() {
        val frame = CompanionInputFrame()
        frame.pointer(mouse(), { true })
        frame.pointer(mouse(.75f), { true })
        val touch = CompanionPointerState(contacts = listOf(CompanionPointerContact(0, .5f, .5f)))
        frame.pointer(touch, { false })
        assertEquals(touch, frame.value.pointer)
        val sent = mutableListOf<CompanionGamepadState>()
        assertTrue(frame.send({ sent += it; true }))
        assertEquals(touch, sent.single().pointer)
    }

    @Test fun pointerEdgeContractMatchesQueueForAllOrderedContactSubsets() {
        val states = (0 until 16).map { mask ->
            (0 until 4).map { index -> CompanionPointerContact(index, .25f, .5f, mask and (1 shl index) != 0) }
        }.flatMap { listOf(it, it.reversed(), it.filter { contact -> contact.pressed }) }
        for (a in states) for (b in states) {
            val old = CompanionPointerState(contacts = a)
            val next = CompanionPointerState(contacts = b.map { it.copy(x = .75f) })
            val expected = a.filter { it.pressed }.map { it.index } != b.filter { it.pressed }.map { it.index }
            assertEquals(expected, companionPointerEdge(old, next))
            assertEquals(expected, companionGamepadCriticalEdge(
                CompanionGamepadState(pointer = old), CompanionGamepadState(pointer = next)))
        }
        assertFalse(companionPointerEdge(null, null))
        assertTrue(companionPointerEdge(null, mouse()))
        assertTrue(companionPointerEdge(mouse(), mouse(buttons = 1)))
        assertTrue(companionPointerEdge(mouse(), mouse().copy(offscreen = true)))
        assertFalse(companionPointerEdge(mouse(.25f), mouse(-.25f)))
    }

    @Test fun ticketRejectsEveryContextChangeButNotDescriptiveMetadata() {
        val info = CompanionGamepadInfo(sessionId = "game", contextRevision = 7L,
            interaction = "playing", ready = true)
        val ticket = CompanionGamepadTicket(info, 1)
        assertTrue(ticket.matches(info.copy(title = "Updated"), 1))
        assertFalse(ticket.matches(info, 2))
        assertFalse(ticket.matches(info.copy(sessionId = "other"), 1))
        assertFalse(ticket.matches(info.copy(contextRevision = 8L), 1))
        assertFalse(ticket.matches(info.copy(interaction = "menu"), 1))
        assertFalse(ticket.matches(info.copy(ready = false), 1))
        val legacy = info.copy(interaction = null)
        assertTrue(CompanionGamepadTicket(legacy, 0).matches(legacy, 0))
        assertFalse(CompanionGamepadTicket(legacy, 0).matches(info, 0))
    }
}
