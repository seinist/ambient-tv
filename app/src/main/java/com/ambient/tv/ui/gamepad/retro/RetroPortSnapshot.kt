package com.ambient.tv.ui.gamepad.retro

import java.util.concurrent.atomic.AtomicReferenceArray

/** All fields of one published port sample belong to the same input event. */
internal data class RetroPortSnapshot(
    val buttons: Int = 0,
    val leftX: Int = 0,
    val leftY: Int = 0,
    val rightX: Int = 0,
    val rightY: Int = 0,
    val leftTrigger: Int = 0,
    val rightTrigger: Int = 0,
) {
    fun analog(index: Int, axis: Int): Int = when (index) {
        0 -> when (axis) { 0 -> leftX; 1 -> leftY; else -> 0 }
        1 -> when (axis) { 0 -> rightX; 1 -> rightY; else -> 0 }
        else -> 0
    }

    fun trigger(index: Int): Int = when (index) {
        0 -> leftTrigger
        1 -> rightTrigger
        else -> 0
    }

    companion object {
        val NEUTRAL = RetroPortSnapshot()
    }
}

/** Main-thread writer, arbitrary-thread readers. No allocation or write for an unchanged sample. */
internal class RetroPortSnapshots(portCount: Int) {
    private val ports = AtomicReferenceArray<RetroPortSnapshot>(portCount).apply {
        for (port in 0 until length()) set(port, RetroPortSnapshot.NEUTRAL)
    }

    fun get(port: Int): RetroPortSnapshot =
        if (port in 0 until ports.length()) ports.get(port) else RetroPortSnapshot.NEUTRAL

    fun publish(
        port: Int, buttons: Int, leftX: Int, leftY: Int, rightX: Int, rightY: Int,
        leftTrigger: Int, rightTrigger: Int,
    ): Boolean {
        val old = ports.get(port)
        if (old.buttons == buttons && old.leftX == leftX && old.leftY == leftY &&
            old.rightX == rightX && old.rightY == rightY &&
            old.leftTrigger == leftTrigger && old.rightTrigger == rightTrigger) return false
        val next = if (buttons == 0 && leftX == 0 && leftY == 0 && rightX == 0 && rightY == 0 &&
            leftTrigger == 0 && rightTrigger == 0) RetroPortSnapshot.NEUTRAL
        else RetroPortSnapshot(buttons, leftX, leftY, rightX, rightY, leftTrigger, rightTrigger)
        ports.set(port, next)
        return true
    }
}
