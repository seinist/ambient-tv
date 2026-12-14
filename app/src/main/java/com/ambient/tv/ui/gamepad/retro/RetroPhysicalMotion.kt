package com.ambient.tv.ui.gamepad.retro

/** Main-thread physical motion state. Compare normalized values before aggregating a port. */
internal class RetroPhysicalMotion {
    var axisButtons = 0
        private set
    var hatButtons = 0
        private set
    var leftX = 0
        private set
    var leftY = 0
        private set
    var rightX = 0
        private set
    var rightY = 0
        private set
    var leftTrigger = 0
        private set
    var rightTrigger = 0
        private set
    var leftAxisSeen = false
        private set
    var rightAxisSeen = false
        private set

    fun update(
        buttons: Int, hat: Int, lx: Int, ly: Int, rx: Int, ry: Int,
        lt: Int, rt: Int, rawLeft: Int, rawRight: Int,
    ): Boolean {
        val seenLeft = leftAxisSeen || rawLeft > 0
        val seenRight = rightAxisSeen || rawRight > 0
        if (axisButtons == buttons && hatButtons == hat &&
            leftX == lx && leftY == ly && rightX == rx && rightY == ry &&
            leftTrigger == lt && rightTrigger == rt &&
            leftAxisSeen == seenLeft && rightAxisSeen == seenRight) return false
        axisButtons = buttons
        hatButtons = hat
        leftX = lx
        leftY = ly
        rightX = rx
        rightY = ry
        leftTrigger = lt
        rightTrigger = rt
        leftAxisSeen = seenLeft
        rightAxisSeen = seenRight
        return true
    }

    /** Mapping changes retire logical actions but preserve independent physical stick travel. */
    fun resetActions() {
        axisButtons = 0
        hatButtons = 0
        leftTrigger = 0
        rightTrigger = 0
    }

    /** Opening the menu releases everything while retaining the device's known trigger axes. */
    fun resetAll() {
        resetActions()
        leftX = 0
        leftY = 0
        rightX = 0
        rightY = 0
    }

    fun hasAnalog(): Boolean =
        leftX != 0 || leftY != 0 || rightX != 0 || rightY != 0 || leftTrigger != 0 || rightTrigger != 0
}
