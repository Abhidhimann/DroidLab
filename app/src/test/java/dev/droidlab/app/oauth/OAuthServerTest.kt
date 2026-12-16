package dev.droidlab.app.oauth

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class OAuthServerTest {

    private class MemoryStore : OAuthStore {
        var state = OAuthState()
        override fun load() = state
        override fun save(state: OAuthState) { this.state = state }
    }

    private var now = 1_000_000L
    private val store = MemoryStore()
    private val server = OAuthServer(store) { now }

    private val issuer = "https://lab.example.com"
    private val resource = "$issuer/mcp"
    private val redirect = "https://claude.ai/api/mcp/auth_callback"
    private val verifier = "v".repeat(43) + "erifier-with.valid~chars"
    private val challenge = OAuthServer.challengeOf(verifier)

    private fun register(method: String? = "none", uris: List<String> = listOf(redirect)): JsonObject = server.register(
        buildJsonObject {
            putJsonArray("redirect_uris") { uris.forEach { add(JsonPrimitive(it)) } }
            method?.let { put("token_endpoint_auth_method", it) }
            put("client_name", "Claude")
        }
    )

    private fun JsonObject.str(name: String) = this[name]!!.jsonPrimitive.content

    private fun params(clientId: String, vararg extra: Pair<String, String?>) = mapOf(
        "response_type" to "code",
        "client_id" to clientId,
        "redirect_uri" to redirect,
        "code_challenge" to challenge,
        "code_challenge_method" to "S256",
        "state" to "xyz",
        "resource" to resource,
    ) + extra

    private fun query(url: String): Map<String, String> = URI(url).rawQuery.split("&").associate {
        val (k, v) = it.split("=", limit = 2)
        k to URLDecoder.decode(v, "UTF-8")
    }

    /** Registers a public client and signs it in; returns client id and the token response. */
    private fun signIn(): Pair<String, JsonObject> {
        val clientId = register().str("client_id")
        val check = server.checkAuthorize(params(clientId), resource, issuer) as AuthorizeCheck.Ok
        val code = query(server.approve(check.request, issuer))["code"]!!
        val tokens = server.token(
            mapOf("grant_type" to "authorization_code", "client_id" to clientId, "code" to code, "code_verifier" to verifier, "redirect_uri" to redirect),
            null,
            resource,
        )
        return clientId to tokens
    }

    private fun assertOAuthError(code: String, block: () -> Unit) {
        try {
            block()
            fail("expected $code")
        } catch (e: OAuthError) {
            assertEquals(e.description, code, e.code)
        }
    }

    @Test
    fun `redirect URIs must be https or loopback http, without fragments`() {
        listOf(redirect, "https://claude.com/api/mcp/auth_callback", "http://localhost:33418/callback", "http://127.0.0.1:5/cb")
            .forEach { assertTrue(it, OAuthServer.isAllowedRedirect(it)) }
        listOf("http://evil.example.com/cb", "https://a.example.com/cb#frag", "https://user@a.example.com/", "javascript:alert(1)", "myapp://cb", "https:///nohost")
            .forEach { assertFalse(it, OAuthServer.isAllowedRedirect(it)) }
        assertOAuthError("invalid_redirect_uri") { register(uris = listOf("http://evil.example.com/cb")) }
        assertOAuthError("invalid_redirect_uri") { register(uris = emptyList()) }
    }

    @Test
    fun `public clients get no secret, confidential ones do`() {
        assertNull(register("none")["client_secret"])
        assertEquals("client_secret_basic", register(null).str("token_endpoint_auth_method")) // RFC 7591 default
        assertNotNull(register("client_secret_post")["client_secret"])
        assertOAuthError("invalid_client_metadata") { register("private_key_jwt") }
    }

    @Test
    fun `untrusted client or redirect is refused without redirecting`() {
        val clientId = register().str("client_id")
        assertTrue(server.checkAuthorize(params("nope"), resource, issuer) is AuthorizeCheck.Refuse)
        assertTrue(server.checkAuthorize(params(clientId, "redirect_uri" to "https://evil.example.com/cb"), resource, issuer) is AuthorizeCheck.Refuse)
    }

    @Test
    fun `bad requests from a known client are sent back to it`() {
        val clientId = register().str("client_id")
        fun error(vararg extra: Pair<String, String?>) =
            query((server.checkAuthorize(params(clientId, *extra), resource, issuer) as AuthorizeCheck.RedirectError).url)
        assertEquals("invalid_request", error("code_challenge" to null)["error"])
        assertEquals("invalid_request", error("code_challenge_method" to "plain")["error"])
        assertEquals("invalid_target", error("resource" to "https://other.example.com/mcp")["error"])
        assertEquals("unsupported_response_type", error("response_type" to "token")["error"])
        assertEquals("xyz", error("response_type" to "token")["state"])
    }

    @Test
    fun `full sign-in gives an access token for this resource only`() {
        val (_, tokens) = signIn()
        val accessToken = tokens.str("access_token")
        assertEquals("Bearer", tokens.str("token_type"))
        assertTrue(server.checkAccess(accessToken, resource))
        assertFalse(server.checkAccess(accessToken, "https://other.example.com/mcp"))
        assertFalse(server.checkAccess("guess", resource))
        assertEquals(1, server.signedInClients)
    }

    @Test
    fun `approval redirect carries code, state and issuer`() {
        val clientId = register().str("client_id")
        val check = server.checkAuthorize(params(clientId), resource, issuer) as AuthorizeCheck.Ok
        val q = query(server.approve(check.request, issuer))
        assertEquals("xyz", q["state"])
        assertEquals(issuer, q["iss"])
        assertEquals("access_denied", query(server.deny(check.request, issuer))["error"])
    }

    @Test
    fun `codes are single use, PKCE-bound and expire`() {
        val clientId = register().str("client_id")
        fun code(): String {
            val check = server.checkAuthorize(params(clientId), resource, issuer) as AuthorizeCheck.Ok
            return query(server.approve(check.request, issuer))["code"]!!
        }
        fun exchange(code: String, v: String = verifier) = server.token(
            mapOf("grant_type" to "authorization_code", "client_id" to clientId, "code" to code, "code_verifier" to v), null, resource,
        )
        val wrongVerifier = code()
        assertOAuthError("invalid_grant") { exchange(wrongVerifier, "w".repeat(43)) }
        assertOAuthError("invalid_grant") { exchange(wrongVerifier) } // burned by the failed attempt

        val good = code()
        exchange(good)
        assertOAuthError("invalid_grant") { exchange(good) }

        val late = code()
        now += OAuthServer.CODE_TTL_MS + 1
        assertOAuthError("invalid_grant") { exchange(late) }
    }

    @Test
    fun `access tokens expire`() {
        val (_, tokens) = signIn()
        now += OAuthServer.ACCESS_TTL_MS + 1
        assertFalse(server.checkAccess(tokens.str("access_token"), resource))
    }

    @Test
    fun `refresh tokens rotate and stop working after use`() {
        val (clientId, tokens) = signIn()
        val first = tokens.str("refresh_token")
        val refreshed = server.token(mapOf("grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to first), null, resource)
        assertTrue(server.checkAccess(refreshed.str("access_token"), resource))
        assertOAuthError("invalid_grant") {
            server.token(mapOf("grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to first), null, resource)
        }
    }

    @Test
    fun `a new tunnel address means signing in again`() {
        val (clientId, tokens) = signIn()
        assertOAuthError("invalid_grant") {
            server.token(
                mapOf("grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to tokens.str("refresh_token")),
                null,
                "https://new.trycloudflare.com/mcp",
            )
        }
    }

    @Test
    fun `confidential clients must send their secret`() {
        val reg = register("client_secret_basic")
        val clientId = reg.str("client_id")
        val secret = reg.str("client_secret")
        fun code(): String {
            val check = server.checkAuthorize(params(clientId), resource, issuer) as AuthorizeCheck.Ok
            return query(server.approve(check.request, issuer))["code"]!!
        }
        val form = { c: String -> mapOf("grant_type" to "authorization_code", "code" to c, "code_verifier" to verifier) }
        assertOAuthError("invalid_client") { server.token(form(code()) + ("client_id" to clientId), null, resource) }
        assertOAuthError("invalid_client") { server.token(form(code()), clientId to "wrong", resource) }
        server.token(form(code()), clientId to secret, resource)
        server.token(form(code()) + mapOf("client_id" to clientId, "client_secret" to secret), null, resource)
    }

    @Test
    fun `revoking signs everyone out but keeps registrations`() {
        val (clientId, tokens) = signIn()
        server.revokeTokens()
        assertFalse(server.checkAccess(tokens.str("access_token"), resource))
        assertEquals(0, server.signedInClients)
        assertTrue(server.checkAuthorize(params(clientId), resource, issuer) is AuthorizeCheck.Ok)
    }

    @Test
    fun `clients and refresh tokens survive a restart, as hashes`() {
        val (clientId, tokens) = signIn()
        val refreshToken = tokens.str("refresh_token")
        assertFalse(store.state.toString().contains(refreshToken))
        val restarted = OAuthServer(store) { now }
        assertFalse(restarted.checkAccess(tokens.str("access_token"), resource)) // access tokens are memory only
        val refreshed = restarted.token(mapOf("grant_type" to "refresh_token", "client_id" to clientId, "refresh_token" to refreshToken), null, resource)
        assertTrue(restarted.checkAccess(refreshed.str("access_token"), resource))
    }

    @Test
    fun `registration spam can't evict a signed-in client`() {
        val (clientId, tokens) = signIn()
        repeat(OAuthServer.MAX_PENDING_CLIENTS * 3) { register() }
        assertTrue(server.checkAuthorize(params(clientId), resource, issuer) is AuthorizeCheck.Ok)
        assertTrue(server.checkAccess(tokens.str("access_token"), resource))
        assertEquals(OAuthServer.MAX_PENDING_CLIENTS + 1, store.state.clients.size)
    }

    @Test
    fun `registration rejects bad metadata`() {
        assertOAuthError("invalid_client_metadata") {
            server.register(buildJsonObject {
                putJsonArray("redirect_uris") { add(JsonPrimitive(redirect)) }
                putJsonArray("grant_types") { add(JsonPrimitive("client_credentials")) }
            })
        }
        assertOAuthError("invalid_client_metadata") {
            server.register(JsonObject(mapOf("redirect_uris" to JsonArray(listOf(JsonPrimitive(1))))))
        }
    }

    @Test
    fun `login limiter blocks after five failures for the window`() {
        val limiter = LoginLimiter(clock = { now })
        repeat(5) { assertTrue(limiter.allowed()); limiter.failed() }
        assertFalse(limiter.allowed())
        now += 10 * 60 * 1000L + 1
        assertTrue(limiter.allowed())
    }
}
