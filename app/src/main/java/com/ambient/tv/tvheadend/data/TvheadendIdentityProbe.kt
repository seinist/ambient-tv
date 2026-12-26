package com.ambient.tv.tvheadend.data

private fun TvheadendHttpException.authDenied() = code == 401 || code == 403

/**
 * serverinfo is optional metadata: a restricted TVHeadend account can still have
 * authenticated channel access. Confirm the login against an actual playback API
 * before classifying a metadata 401/403 as an invalid account.
 */
internal suspend fun <T> tvheadendIdentityProbe(
    preferAccess: Boolean,
    primary: suspend () -> T,
    access: suspend () -> T,
    accessConfirmed: () -> Unit,
    accessDenied: () -> Unit,
    bothDenied: suspend () -> Unit,
): T {
    var deniedAccess = false
    if (preferAccess) {
        try {
            return access().also { accessConfirmed() }
        } catch (error: TvheadendHttpException) {
            if (!error.authDenied()) throw error
            accessDenied()
            deniedAccess = true
        }
    }
    try {
        return primary()
    } catch (primaryError: TvheadendHttpException) {
        if (!primaryError.authDenied()) throw primaryError
        if (!deniedAccess) {
            try {
                return access().also { accessConfirmed() }
            } catch (accessError: TvheadendHttpException) {
                if (!accessError.authDenied()) throw accessError
                accessDenied()
            }
        }
        bothDenied()
        throw primaryError
    }
}
