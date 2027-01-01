package com.ambient.tv.tvheadend.data

/** Only passive serverinfo checks are throttled. Foreground login, wake and Retry remain direct.
 * The first denial is confirmed after 30 seconds; repeated denials back off for ten minutes.
 * Credential/endpoint changes and a successful serverinfo response invalidate the cooldown.
 */
internal class TvheadendBackgroundProbeGate(private val nowMs: () -> Long) {
    private var scope: String? = null
    private var denied = 0
    private var nextAt = 0L
    private var accessVerified = false

    private fun select(account: String) {
        if (scope != account) {
            scope = account
            denied = 0
            nextAt = 0L
            accessVerified = false
        }
    }

    @Synchronized fun allows(account: String): Boolean {
        select(account)
        return accessVerified || nowMs() >= nextAt
    }

    @Synchronized fun preferAccess(account: String): Boolean {
        select(account)
        return accessVerified && nowMs() < nextAt
    }

    @Synchronized fun recordAccess(account: String, verified: Boolean) {
        select(account)
        // A successful channel probe proves that serverinfo is optional/denied for
        // this account. Keep using channel access for a full cooldown, rather than
        // pinging the privileged endpoint again at the next 2-minute health check.
        if (verified && !accessVerified && denied > 0) nextAt = maxOf(nextAt, nowMs() + 600_000L)
        accessVerified = verified && denied > 0
    }

    @Synchronized fun record(account: String, httpCode: Int?) {
        select(account)
        if (httpCode == 401 || httpCode == 403) {
            val now = nowMs()
            // Parallel callers and immediate wake retries are one denial observation.
            if (denied > 0 && now < nextAt) return
            denied = (denied + 1).coerceAtMost(2)
            nextAt = now + if (denied == 1) 30_000L else 600_000L
        } else if (httpCode == null) {
            denied = 0
            nextAt = 0L
            accessVerified = false
        }
    }
}
