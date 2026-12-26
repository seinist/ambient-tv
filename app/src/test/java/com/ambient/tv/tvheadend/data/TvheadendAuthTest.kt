package com.ambient.tv.tvheadend.data

import okhttp3.Credentials
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.*
import org.junit.Test

class TvheadendAuthTest {
    private fun challenge(value: String): Response = Response.Builder()
        .request(Request.Builder().url("http://192.168.1.2:9981/api/serverinfo").build())
        .protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized")
        .header("WWW-Authenticate", value).build()

    @Test fun usernameWithEmptyPasswordCanAnswerBasicChallenge() {
        val result = TvheadendAuthenticator { "tv-user" to null }
            .authenticate(null, challenge("Basic realm=\"TVHeadend\""))
        assertEquals(Credentials.basic("tv-user", ""), result?.header("Authorization"))
    }

    @Test fun unsupportedDigestAlgorithmDoesNotPretendToBeMd5() {
        val result = TvheadendAuthenticator { "user" to "password" }
            .authenticate(null, challenge("Digest realm=\"tv\", nonce=\"123\", algorithm=UNKNOWN, qop=\"auth\""))
        assertNull(result)
    }

    @Test fun authIntOnlyChallengeIsRejectedInsteadOfSendingAnInvalidHash() {
        val result = TvheadendAuthenticator { "user" to "password" }
            .authenticate(null, challenge("Digest realm=\"tv\", nonce=\"123\", qop=\"auth-int\""))
        assertNull(result)
    }

    @Test fun basicIsOnlyRememberedAfterABasicChallenge() {
        val auth = TvheadendAuthenticator { "user" to "password" }
        assertFalse(auth.basicAccepted)
        auth.authenticate(null, challenge("Digest realm=\"tv\", nonce=\"123\", qop=\"auth\""))
        assertFalse(auth.basicAccepted)
        auth.authenticate(null, challenge("Basic realm=\"tv\""))
        assertTrue(auth.basicAccepted)
        auth.authenticate(null, challenge("Digest realm=\"tv\", nonce=\"456\", qop=\"auth\""))
        assertFalse(auth.basicAccepted)
    }

    @Test fun delayedChallengesUseOriginalCredentialsAndBasicIsAccountScoped() {
        val auth = TvheadendAuthenticator { "live-user" to "live-secret" }
        val original = challenge("Basic realm=\"tv\"")
        val prepared = auth.prepare(original.request, "account-a", "old-user", "old-secret")
        val response = original.newBuilder().request(prepared).build()
        assertEquals(Credentials.basic("old-user", "old-secret"),
            auth.authenticate(null, response)?.header("Authorization"))
        assertNull(auth.prepare(original.request, "account-b", "new-user", "new-secret").header("Authorization"))
        assertEquals(Credentials.basic("old-user", "old-secret"),
            auth.prepare(original.request, "account-a", "old-user", "old-secret").header("Authorization"))
        val redirected = prepared.newBuilder().url("http://192.168.1.3:9981/api/serverinfo").build()
        assertNull(auth.authenticate(null, response.newBuilder().request(redirected).build()))
    }

    @Test fun unchallenged401ReusesTheAccountsLastDigestChallengeOnce() {
        val auth = TvheadendAuthenticator { "user" to "password" }
        val bare = Response.Builder()
            .request(Request.Builder().url("http://192.168.1.2:9981/api/serverinfo").build())
            .protocol(Protocol.HTTP_1_1).code(401).message("Unauthorized").build()
        // Nothing known yet: give up as before.
        assertNull(auth.authenticate(null, bare))
        auth.authenticate(null, challenge("Digest realm=\"tv\", nonce=\"123\", qop=\"auth\""))
        val retry = auth.authenticate(null, bare)
        assertTrue(retry?.header("Authorization")?.startsWith("Digest username=\"user\"") == true)
        assertTrue(retry!!.header("Authorization")!!.contains("uri=\"/api/serverinfo\""))
        // A request that already carried credentials is not retried in a loop.
        assertNull(auth.authenticate(null, bare.newBuilder().request(retry).build()))
    }

    @Test fun basicRejectionDoesNotResendIdenticalCredentials() {
        val auth = TvheadendAuthenticator { "user" to "password" }
        val original = challenge("Basic realm=\"tv\"")
        val retry = auth.authenticate(null, original)!!
        assertTrue(auth.basicAccepted)
        assertNull(auth.authenticate(null, original.newBuilder().request(retry).build()))
        assertFalse(auth.basicAccepted)
    }

    @Test fun digestChallengeSchemeIsCaseInsensitive() {
        val auth = TvheadendAuthenticator { "user" to "password" }
        val retry = auth.authenticate(null, challenge("digest realm=\"tv\", nonce=\"123\", qop=\"auth\""))
        assertTrue(retry?.header("Authorization")?.startsWith("Digest username=") == true)
    }
}
