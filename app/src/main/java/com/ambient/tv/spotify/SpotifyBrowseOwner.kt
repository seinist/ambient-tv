package com.ambient.tv.spotify

/** A queued read belongs to the account, request session and display cache scope at admission. */
internal data class SpotifyBrowseOwner(
    val accountGeneration: Long,
    val requestGeneration: Long,
    val scope: String,
    val authorized: Boolean,
) {
    fun matches(account: Long, request: Long, identity: String, isAuthorized: Boolean): Boolean =
        authorized && isAuthorized && accountGeneration == account &&
            requestGeneration == request && scope == identity

    /** Profile arrival or refresh-token rotation can change the cache scope of the same account. */
    fun canRetryWith(current: SpotifyBrowseOwner): Boolean = authorized && current.authorized &&
        accountGeneration == current.accountGeneration && requestGeneration == current.requestGeneration &&
        scope != current.scope

    fun flightKey(resource: String): String = "view:$scope:$requestGeneration:$resource"
}
