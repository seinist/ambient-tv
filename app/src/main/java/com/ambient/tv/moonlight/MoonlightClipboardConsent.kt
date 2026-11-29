package com.ambient.tv.moonlight

/** Session/panel-local monotonic permission; a stale native acknowledgement cannot restore access. */
internal class MoonlightClipboardConsent {
    internal data class Request(val revision: Long, val enabled: Boolean)
    private var current = Request(0, false)
    private var accepted: Request? = null

    @Synchronized fun request(enabled: Boolean): Request {
        current = Request(current.revision + 1, enabled)
        accepted = null
        return current
    }

    @Synchronized fun isCurrent(request: Request): Boolean = request === current

    @Synchronized fun acknowledge(request: Request, success: Boolean): Boolean {
        if (request !== current) return false
        accepted = request.takeIf { it.enabled && success }
        return true
    }

    @Synchronized fun receivePermit(): Request? = accepted
    @Synchronized fun canReceive(): Boolean = accepted != null
}
