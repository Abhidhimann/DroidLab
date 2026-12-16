package dev.droidlab.app.oauth

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** An OAuth error, reported as `{"error": code, "error_description": description}`. */
class OAuthError(val code: String, val description: String, val status: Int = 400) : Exception(description)

@Serializable
data class OAuthClient(
    val id: String,
    val name: String? = null,
    val redirectUris: List<String>,
    /** SHA-256 of the client secret; null for a public client (PKCE only). */
    val secretHash: String? = null,
    val authMethod: String,
    val createdAt: Long,
    /** Has completed a sign-in. Unauthorised registrations are cheap to make, so they are evicted first. */
    val authorized: Boolean = false,
    val lastUsed: Long = createdAt,
)

@Serializable
data class RefreshGrant(val hash: String, val clientId: String, val resource: String, val expiresAt: Long)

@Serializable
data class OAuthState(val clients: List<OAuthClient> = emptyList(), val refresh: List<RefreshGrant> = emptyList())

/** Where clients and refresh tokens are kept, so connectors stay signed in across restarts. */
interface OAuthStore {
    fun load(): OAuthState
    fun save(state: OAuthState)
}

/** A checked `/authorize` request, ready to be approved or denied by the owner. */
data class AuthRequest(
    val client: OAuthClient,
    val redirectUri: String,
    val codeChallenge: String,
    val state: String?,
    val resource: String,
)

sealed interface AuthorizeCheck {
    data class Ok(val request: AuthRequest) : AuthorizeCheck
    /** The client or redirect URI can't be trusted: show the error, never redirect. */
    data class Refuse(val message: String) : AuthorizeCheck
    /** The client is known: send the error back to it. */
    data class RedirectError(val url: String) : AuthorizeCheck
}

/**
 * A single-user OAuth 2.1 authorization server and resource-server check for the MCP endpoint, as the MCP
 * authorization spec asks (RFC 9728 metadata, RFC 8414 metadata, RFC 7591 dynamic client registration, PKCE S256,
 * RFC 8707 resource indicators). The owner signs in with the DroidLab token.
 *
 * Access tokens live in memory only (an hour); refresh tokens (30 days, rotated on every use) and clients go to
 * [store]. Every token is stored as a SHA-256 hash, and every token is bound to the MCP resource URL it was issued
 * for, so a new tunnel URL means signing in again.
 */
class OAuthServer(
    private val store: OAuthStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()
    private val clients = LinkedHashMap<String, OAuthClient>()
    private val refresh = LinkedHashMap<String, RefreshGrant>()
    private val access = LinkedHashMap<String, AccessGrant>()
    private val codes = LinkedHashMap<String, CodeGrant>()

    private data class AccessGrant(val clientId: String, val resource: String, val expiresAt: Long)
    private data class CodeGrant(
        val clientId: String,
        val redirectUri: String,
        val challenge: String,
        val resource: String,
        val expiresAt: Long,
    )

    init {
        val state = store.load()
        state.clients.forEach { clients[it.id] = it }
        val now = clock()
        state.refresh.filter { it.expiresAt > now && it.clientId in clients }.forEach { refresh[it.hash] = it }
    }

    /** RFC 7591 dynamic client registration. */
    @Synchronized
    fun register(metadata: JsonObject): JsonObject {
        val uris = (metadata["redirect_uris"] as? JsonArray)
            ?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw invalidMetadata("redirect_uris must be strings") }
            ?: throw OAuthError("invalid_redirect_uri", "redirect_uris is required")
        if (uris.isEmpty() || uris.size > MAX_REDIRECT_URIS) throw OAuthError("invalid_redirect_uri", "1 to $MAX_REDIRECT_URIS redirect_uris")
        uris.firstOrNull { !isAllowedRedirect(it) }?.let {
            throw OAuthError("invalid_redirect_uri", "redirect URIs must be https, or http on localhost, without a fragment")
        }
        val method = metadata.string("token_endpoint_auth_method") ?: "client_secret_basic" // RFC 7591's default
        if (method !in AUTH_METHODS) throw invalidMetadata("token_endpoint_auth_method must be one of $AUTH_METHODS")
        metadata.stringList("grant_types")?.let { types ->
            if (!GRANT_TYPES.containsAll(types)) throw invalidMetadata("grant_types must be within $GRANT_TYPES")
        }
        metadata.stringList("response_types")?.let { types ->
            if (types.any { it != "code" }) throw invalidMetadata("response_types must be [\"code\"]")
        }
        val name = metadata.string("client_name")?.filter { it in ' '..'~' }?.take(MAX_NAME)?.trim()?.ifEmpty { null }

        val now = clock()
        val secret = if (method == "none") null else newSecret()
        val client = OAuthClient(
            id = newSecret().take(CLIENT_ID_LENGTH),
            name = name,
            redirectUris = uris,
            secretHash = secret?.let(::hash),
            authMethod = method,
            createdAt = now,
        )
        // Anyone can register, so only clients that never signed in are evicted to make room.
        val pending = clients.values.filter { !it.authorized }.sortedBy { it.createdAt }
        pending.take((pending.size - MAX_PENDING_CLIENTS + 1).coerceAtLeast(0)).forEach { clients.remove(it.id) }
        clients[client.id] = client
        persist()

        return buildJsonObject {
            put("client_id", client.id)
            put("client_id_issued_at", now / 1000)
            secret?.let { put("client_secret", it); put("client_secret_expires_at", 0) }
            name?.let { put("client_name", it) }
            putJsonArray("redirect_uris") { uris.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("grant_types") { GRANT_TYPES.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("response_types") { add(JsonPrimitive("code")) }
            put("token_endpoint_auth_method", method)
        }
    }

    /** Checks a `/authorize` request against the registered client, for [resource] (this server's MCP URL). */
    @Synchronized
    fun checkAuthorize(params: Map<String, String?>, resource: String, issuer: String): AuthorizeCheck {
        val client = params["client_id"]?.let(clients::get) ?: return AuthorizeCheck.Refuse("Unknown client. Add the connector again.")
        val redirectUri = params["redirect_uri"]
            ?: client.redirectUris.singleOrNull()
            ?: return AuthorizeCheck.Refuse("redirect_uri is missing.")
        if (redirectUri !in client.redirectUris) return AuthorizeCheck.Refuse("This redirect URI isn't registered for the client.")
        val state = params["state"]?.take(MAX_STATE)
        fun fail(code: String, description: String) =
            AuthorizeCheck.RedirectError(withQuery(redirectUri, "error" to code, "error_description" to description, "state" to state, "iss" to issuer))

        if (params["response_type"] != "code") return fail("unsupported_response_type", "response_type must be code")
        val challenge = params["code_challenge"]
        if (challenge == null || !CHALLENGE.matches(challenge)) return fail("invalid_request", "a PKCE code_challenge is required")
        if (params["code_challenge_method"] != "S256") return fail("invalid_request", "code_challenge_method must be S256")
        val requested = params["resource"]
        if (requested != null && requested.trimEnd('/') != resource) return fail("invalid_target", "unknown resource")
        return AuthorizeCheck.Ok(AuthRequest(client, redirectUri, challenge, state, resource))
    }

    /** The owner approved: a single-use code, valid for a minute, bound to the client, redirect URI, PKCE and resource. */
    @Synchronized
    fun approve(request: AuthRequest, issuer: String): String {
        prune()
        while (codes.size >= MAX_CODES) codes.remove(codes.keys.first())
        val code = newSecret()
        codes[code] = CodeGrant(request.client.id, request.redirectUri, request.codeChallenge, request.resource, clock() + CODE_TTL_MS)
        return withQuery(request.redirectUri, "code" to code, "state" to request.state, "iss" to issuer)
    }

    fun deny(request: AuthRequest, issuer: String): String =
        withQuery(request.redirectUri, "error" to "access_denied", "state" to request.state, "iss" to issuer)

    /**
     * `POST /token`. [basic] is the client id and secret from an `Authorization: Basic` header, if any.
     * [resource] is this server's current MCP URL: grants for an older tunnel URL no longer count.
     */
    @Synchronized
    fun token(form: Map<String, String>, basic: Pair<String, String>?, resource: String): JsonObject {
        prune()
        val clientId = basic?.first ?: form["client_id"] ?: throw OAuthError("invalid_client", "client_id is missing", 401)
        if (basic != null && form["client_id"] != null && form["client_id"] != basic.first) {
            throw OAuthError("invalid_request", "client_id doesn't match the Authorization header")
        }
        val client = clients[clientId] ?: throw OAuthError("invalid_client", "unknown client", 401)
        client.secretHash?.let { expected ->
            val secret = basic?.second ?: form["client_secret"] ?: throw OAuthError("invalid_client", "client secret is missing", 401)
            if (!MessageDigest.isEqual(hash(secret).toByteArray(), expected.toByteArray())) {
                throw OAuthError("invalid_client", "wrong client secret", 401)
            }
        }
        form["resource"]?.let { if (it.trimEnd('/') != resource) throw OAuthError("invalid_target", "unknown resource") }

        return when (form["grant_type"]) {
            "authorization_code" -> {
                val code = form["code"] ?: throw OAuthError("invalid_request", "code is missing")
                val grant = codes.remove(code) // single use, whatever happens next
                    ?: throw OAuthError("invalid_grant", "unknown, used or expired code")
                if (grant.clientId != client.id) throw OAuthError("invalid_grant", "code was issued to another client")
                form["redirect_uri"]?.let { if (it != grant.redirectUri) throw OAuthError("invalid_grant", "redirect_uri doesn't match") }
                if (grant.resource != resource) throw OAuthError("invalid_grant", "code was issued for another address")
                val verifier = form["code_verifier"] ?: throw OAuthError("invalid_request", "code_verifier is missing")
                if (!VERIFIER.matches(verifier) || !MessageDigest.isEqual(challengeOf(verifier).toByteArray(), grant.challenge.toByteArray())) {
                    throw OAuthError("invalid_grant", "PKCE verification failed")
                }
                markAuthorized(client)
                issue(client.id, resource)
            }
            "refresh_token" -> {
                val token = form["refresh_token"] ?: throw OAuthError("invalid_request", "refresh_token is missing")
                val grant = refresh.remove(hash(token)) ?: throw OAuthError("invalid_grant", "unknown, used or expired refresh token")
                persist()
                if (grant.clientId != client.id) throw OAuthError("invalid_grant", "refresh token was issued to another client")
                if (grant.resource != resource) throw OAuthError("invalid_grant", "refresh token was issued for another address")
                markAuthorized(client)
                issue(client.id, resource)
            }
            null -> throw OAuthError("invalid_request", "grant_type is missing")
            else -> throw OAuthError("unsupported_grant_type", "grant_type must be authorization_code or refresh_token")
        }
    }

    /** True for an unexpired access token issued for [resource]. */
    @Synchronized
    fun checkAccess(token: String, resource: String): Boolean {
        val key = hash(token)
        val grant = access[key] ?: return false
        if (grant.expiresAt <= clock()) {
            access.remove(key)
            return false
        }
        return grant.resource == resource
    }

    /** Signs every connector out (token rotation). Registrations stay, so signing in again just works. */
    @Synchronized
    fun revokeTokens() {
        access.clear()
        refresh.clear()
        codes.clear()
        persist()
    }

    @get:Synchronized
    val signedInClients: Int get() = refresh.values.map { it.clientId }.toSet().size

    private fun issue(clientId: String, resource: String): JsonObject {
        val now = clock()
        while (access.size >= MAX_ACCESS_TOKENS) access.remove(access.keys.first())
        while (refresh.size >= MAX_REFRESH_TOKENS) refresh.remove(refresh.keys.first())
        val accessToken = newSecret()
        val refreshToken = newSecret()
        access[hash(accessToken)] = AccessGrant(clientId, resource, now + ACCESS_TTL_MS)
        refresh[hash(refreshToken)] = RefreshGrant(hash(refreshToken), clientId, resource, now + REFRESH_TTL_MS)
        persist()
        return buildJsonObject {
            put("access_token", accessToken)
            put("token_type", "Bearer")
            put("expires_in", ACCESS_TTL_MS / 1000)
            put("refresh_token", refreshToken)
            put("scope", SCOPE)
        }
    }

    /** Keeps at most [MAX_AUTHORIZED_CLIENTS] signed-in clients: the least recently used one is signed out. */
    private fun markAuthorized(client: OAuthClient) {
        clients[client.id] = client.copy(authorized = true, lastUsed = clock())
        val authorized = clients.values.filter { it.authorized }.sortedBy { it.lastUsed }
        authorized.take((authorized.size - MAX_AUTHORIZED_CLIENTS).coerceAtLeast(0)).forEach { old ->
            clients.remove(old.id)
            refresh.values.removeAll { it.clientId == old.id }
            access.values.removeAll { it.clientId == old.id }
        }
    }

    private fun prune() {
        val now = clock()
        codes.values.removeAll { it.expiresAt <= now }
        access.values.removeAll { it.expiresAt <= now }
        if (refresh.values.removeAll { it.expiresAt <= now }) persist()
    }

    private fun persist() = store.save(OAuthState(clients.values.toList(), refresh.values.toList()))

    private fun newSecret(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    private fun invalidMetadata(description: String) = OAuthError("invalid_client_metadata", description)

    companion object {
        const val SCOPE = "droidlab"
        val AUTH_METHODS = listOf("none", "client_secret_post", "client_secret_basic")
        val GRANT_TYPES = listOf("authorization_code", "refresh_token")
        const val ACCESS_TTL_MS = 60 * 60 * 1000L
        const val REFRESH_TTL_MS = 30 * 24 * 60 * 60 * 1000L
        const val CODE_TTL_MS = 60 * 1000L
        const val MAX_PENDING_CLIENTS = 10
        const val MAX_AUTHORIZED_CLIENTS = 10
        const val MAX_CODES = 16
        const val MAX_ACCESS_TOKENS = 50
        const val MAX_REFRESH_TOKENS = 50
        const val MAX_REDIRECT_URIS = 5
        const val MAX_REDIRECT_LENGTH = 512
        const val MAX_NAME = 100
        const val MAX_STATE = 1024
        const val CLIENT_ID_LENGTH = 22
        private val CHALLENGE = Regex("[A-Za-z0-9_-]{43}")
        private val VERIFIER = Regex("[A-Za-z0-9._~-]{43,128}")
        private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")

        fun hash(secret: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))

        /** PKCE S256: base64url(SHA-256(verifier)), no padding. */
        fun challengeOf(verifier: String): String = hash(verifier)

        /** https anywhere, or http on the loopback address (native apps such as Claude Code). No fragment, no user info. */
        fun isAllowedRedirect(uri: String): Boolean {
            if (uri.length > MAX_REDIRECT_LENGTH) return false
            val parsed = runCatching { URI(uri) }.getOrNull() ?: return false
            if (parsed.rawFragment != null || parsed.rawUserInfo != null || parsed.host.isNullOrEmpty()) return false
            return when (parsed.scheme?.lowercase()) {
                "https" -> true
                "http" -> parsed.host.lowercase() in LOOPBACK
                else -> false
            }
        }

        fun withQuery(base: String, vararg params: Pair<String, String?>): String {
            val query = params.filter { it.second != null }
                .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
            return base + (if ('?' in base) "&" else "?") + query
        }

        private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.stringList(name: String): List<String>? = (this[name] as? JsonArray)
            ?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw OAuthError("invalid_client_metadata", "$name must be strings") }
    }
}

/** At most [maxFailures] wrong tokens on the sign-in page per [windowMs]; then every attempt waits. */
class LoginLimiter(
    private val maxFailures: Int = 5,
    private val windowMs: Long = 10 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val failures = ArrayDeque<Long>()

    @Synchronized
    fun allowed(): Boolean {
        val now = clock()
        while (failures.isNotEmpty() && failures.first() <= now - windowMs) failures.removeFirst()
        return failures.size < maxFailures
    }

    @Synchronized
    fun failed() {
        failures.addLast(clock())
    }
}
