package com.ambient.tv.moonlight

/** Result of verified native pairing, not a network reachability probe. */
sealed interface MoonlightPairResult {
    data class Paired(val hostId: String) : MoonlightPairResult
    data object AlreadyPaired : MoonlightPairResult
    data object IncorrectPin : MoonlightPairResult
    data object Busy : MoonlightPairResult
    data object Rejected : MoonlightPairResult
    data object Unavailable : MoonlightPairResult
}

/** Why a request to the PC failed, without host text: the PC did not answer, or TLS broke off. */
class MoonlightUnreachableException : java.io.IOException("Moonlight host did not answer")
class MoonlightTlsException : java.io.IOException("Moonlight TLS connection failed")
