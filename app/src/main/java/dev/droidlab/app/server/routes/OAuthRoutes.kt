package dev.droidlab.app.server.routes

import dev.droidlab.app.AppGraph
import dev.droidlab.app.oauth.AuthRequest
import dev.droidlab.app.oauth.AuthorizeCheck
import dev.droidlab.app.oauth.OAuthError
import dev.droidlab.app.oauth.OAuthServer
import dev.droidlab.app.server.LabJson
import dev.droidlab.app.server.receiveTextLimited
import dev.droidlab.app.server.respondJson
import dev.droidlab.app.tunnel.TunnelManager
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.parseQueryString
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URI
import java.util.Base64

private const val PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource"
private const val AUTH_SERVER = "/.well-known/oauth-authorization-server"
private const val MAX_FORM_BYTES = 16L * 1024
private val HOST_HEADER = Regex("[A-Za-z0-9.-]+(:[0-9]{1,5})?|\\[[0-9A-Fa-f:]+](:[0-9]{1,5})?")

/** Routes an OAuth client reaches before it has a token. */
fun isOAuthPublic(method: HttpMethod, path: String): Boolean = when (path) {
    PROTECTED_RESOURCE, "$PROTECTED_RESOURCE/mcp", AUTH_SERVER -> method == HttpMethod.Get || method == HttpMethod.Options
    "/authorize" -> method == HttpMethod.Get || method == HttpMethod.Post
    "/register", "/token" -> method == HttpMethod.Post || method == HttpMethod.Options
    else -> false
}

/** This server's public address: the built-in tunnel's, or (adb forward, Termux tunnel) the one the request used. */
fun publicBase(call: ApplicationCall, graph: AppGraph): String {
    (graph.tunnel.state.value as? TunnelManager.State.Running)?.let { return it.url.trimEnd('/') }
    val host = call.request.headers[HttpHeaders.Host]?.takeIf(HOST_HEADER::matches) ?: "127.0.0.1:${call.request.local.localPort}"
    val scheme = if (call.request.headers["X-Forwarded-Proto"] == "https") "https" else "http"
    return "$scheme://$host"
}

fun mcpResource(call: ApplicationCall, graph: AppGraph) = "${publicBase(call, graph)}/mcp"

/** RFC 9728: where a client that got a 401 from /mcp learns how to sign in. */
fun protectedResourceMetadataUrl(call: ApplicationCall, graph: AppGraph) = "${publicBase(call, graph)}$PROTECTED_RESOURCE/mcp"

/**
 * OAuth 2.1 for the MCP endpoint, so Claude's custom connectors (and any MCP client that signs in with OAuth)
 * can use the phone without a pasted bearer token. The owner approves each sign-in on a page that asks for the
 * DroidLab token. See [OAuthServer] for the rules.
 */
fun Route.oauthRoutes(graph: AppGraph) {
    val oauth = graph.oauth

    suspend fun ApplicationCall.protectedResource() {
        cors()
        respondJson(buildJsonObject {
            put("resource", mcpResource(this@protectedResource, graph))
            putJsonArray("authorization_servers") { add(JsonPrimitive(publicBase(this@protectedResource, graph))) }
            putJsonArray("bearer_methods_supported") { add(JsonPrimitive("header")) }
            putJsonArray("scopes_supported") { add(JsonPrimitive(OAuthServer.SCOPE)) }
            put("resource_name", "DroidLab")
        })
    }
    get(PROTECTED_RESOURCE) { call.protectedResource() }
    get("$PROTECTED_RESOURCE/mcp") { call.protectedResource() }

    get(AUTH_SERVER) {
        val base = publicBase(call, graph)
        call.cors()
        call.respondJson(buildJsonObject {
            put("issuer", base)
            put("authorization_endpoint", "$base/authorize")
            put("token_endpoint", "$base/token")
            put("registration_endpoint", "$base/register")
            putJsonArray("response_types_supported") { add(JsonPrimitive("code")) }
            putJsonArray("grant_types_supported") { OAuthServer.GRANT_TYPES.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("code_challenge_methods_supported") { add(JsonPrimitive("S256")) }
            putJsonArray("token_endpoint_auth_methods_supported") { OAuthServer.AUTH_METHODS.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("scopes_supported") { add(JsonPrimitive(OAuthServer.SCOPE)) }
            put("authorization_response_iss_parameter_supported", true)
        })
    }

    // CORS preflight, for MCP clients that sign in from a browser page (e.g. MCP Inspector).
    listOf(PROTECTED_RESOURCE, "$PROTECTED_RESOURCE/mcp", AUTH_SERVER, "/register", "/token").forEach { path ->
        options(path) {
            call.cors()
            call.respond(HttpStatusCode.NoContent, "")
        }
    }

    post("/register") {
        call.cors()
        val body = runCatching { LabJson.parseToJsonElement(call.receiveTextLimited(MAX_FORM_BYTES)) as JsonObject }.getOrNull()
            ?: return@post call.respondOAuthError(OAuthError("invalid_client_metadata", "body must be a JSON object"))
        try {
            call.respondJson(oauth.register(body), HttpStatusCode.Created)
        } catch (e: OAuthError) {
            call.respondOAuthError(e)
        }
    }

    get("/authorize") {
        val params = call.request.queryParameters.toMap()
        call.handleAuthorize(graph, params, form = null)
    }

    post("/authorize") {
        val form = parseQueryString(call.receiveTextLimited(MAX_FORM_BYTES)).toMap()
        call.handleAuthorize(graph, form, form)
    }

    post("/token") {
        call.cors()
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.response.header(HttpHeaders.Pragma, "no-cache")
        val form = parseQueryString(call.receiveTextLimited(MAX_FORM_BYTES)).toMap().mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
        val basic = call.request.headers[HttpHeaders.Authorization]?.let(::parseBasic)
        try {
            call.respondJson(oauth.token(form, basic, mcpResource(call, graph)))
        } catch (e: OAuthError) {
            if (e.status == 401 && basic != null) call.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"DroidLab\"")
            call.respondOAuthError(e)
        }
    }
}

private suspend fun ApplicationCall.handleAuthorize(graph: AppGraph, params: Map<String, String?>, form: Map<String, String?>?) {
    val issuer = publicBase(this, graph)
    when (val check = graph.oauth.checkAuthorize(params, mcpResource(this, graph), issuer)) {
        is AuthorizeCheck.Refuse -> respondPage(HttpStatusCode.BadRequest, errorPage(check.message))
        is AuthorizeCheck.RedirectError -> respondRedirect(check.url)
        is AuthorizeCheck.Ok -> when {
            form == null -> respondPage(HttpStatusCode.OK, signInPage(check.request, params, error = null))
            form["action"] == "deny" -> respondRedirect(graph.oauth.deny(check.request, issuer))
            !graph.loginLimiter.allowed() ->
                respondPage(HttpStatusCode.TooManyRequests, signInPage(check.request, params, "Too many wrong tokens. Try again in 10 minutes."))
            graph.tokens.matches(form["token"].orEmpty().trim()) -> respondRedirect(graph.oauth.approve(check.request, issuer))
            else -> {
                graph.loginLimiter.failed()
                respondPage(HttpStatusCode.Unauthorized, signInPage(check.request, params, "Wrong token."))
            }
        }
    }
}

private fun ApplicationCall.cors() {
    response.header(HttpHeaders.AccessControlAllowOrigin, "*")
    response.header(HttpHeaders.AccessControlAllowMethods, "GET, POST, OPTIONS")
    response.header(HttpHeaders.AccessControlAllowHeaders, "Authorization, Content-Type, MCP-Protocol-Version")
}

private suspend fun ApplicationCall.respondOAuthError(e: OAuthError) = respondJson(
    buildJsonObject {
        put("error", e.code)
        put("error_description", e.description)
    },
    HttpStatusCode.fromValue(e.status),
)

/** `Authorization: Basic base64(urlencode(id):urlencode(secret))`, as RFC 6749 §2.3.1 says. */
private fun parseBasic(header: String): Pair<String, String>? {
    if (!header.startsWith("Basic ", ignoreCase = true)) return null
    val decoded = runCatching { String(Base64.getDecoder().decode(header.substring(6).trim())) }.getOrNull() ?: return null
    val (id, secret) = decoded.split(":", limit = 2).takeIf { it.size == 2 } ?: return null
    return runCatching { java.net.URLDecoder.decode(id, "UTF-8") to java.net.URLDecoder.decode(secret, "UTF-8") }.getOrNull()
}

private fun Parameters.toMap(): Map<String, String?> = names().associateWith { this[it] }

private suspend fun ApplicationCall.respondPage(status: HttpStatusCode, html: String) {
    response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'")
    response.header("X-Frame-Options", "DENY")
    response.header("Referrer-Policy", "no-referrer")
    response.header("X-Content-Type-Options", "nosniff")
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(html, ContentType.Text.Html, status)
}

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

private val FORM_FIELDS = listOf("response_type", "client_id", "redirect_uri", "code_challenge", "code_challenge_method", "state", "resource", "scope")

private fun signInPage(request: AuthRequest, params: Map<String, String?>, error: String?): String {
    val client = esc(request.client.name ?: "An MCP client")
    val host = esc(runCatching { URI(request.redirectUri).host }.getOrNull() ?: request.redirectUri)
    val hidden = FORM_FIELDS.mapNotNull { name ->
        val value = if (name == "redirect_uri") request.redirectUri else params[name]
        value?.let { "<input type=\"hidden\" name=\"$name\" value=\"${esc(it)}\">" }
    }.joinToString("\n")
    return page(
        """
        <h1>Sign in to DroidLab</h1>
        <p><b>$client</b> ($host) wants to drive this phone.</p>
        ${error?.let { "<p class=\"err\">${esc(it)}</p>" }.orEmpty()}
        <form method="post" action="/authorize">
        $hidden
        <label for="t">DroidLab token</label>
        <input id="t" name="token" type="password" autocomplete="off" autofocus>
        <div class="row">
        <button name="action" value="allow">Allow</button>
        <button name="action" value="deny" class="secondary">Deny</button>
        </div>
        </form>
        <p class="hint">In the DroidLab app: Copy token.</p>
        """.trimIndent()
    )
}

private fun errorPage(message: String) = page("<h1>Can't sign in</h1><p class=\"err\">${esc(message)}</p>")

private fun page(body: String) = """
<!DOCTYPE html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>DroidLab sign-in</title>
<style>
body{font:16px system-ui,sans-serif;background:#0d1117;color:#e6edf3;display:flex;justify-content:center;padding:40px 16px;margin:0}
main{max-width:380px;width:100%}h1{font-size:22px}label{display:block;margin:16px 0 6px}
input[type=password]{width:100%;box-sizing:border-box;padding:10px;border-radius:8px;border:1px solid #30363d;background:#010409;color:#e6edf3;font:14px monospace}
.row{display:flex;gap:8px;margin-top:16px}button{flex:1;padding:10px;border:0;border-radius:8px;background:#3ddc84;color:#0d1117;font-weight:600;cursor:pointer}
button.secondary{background:#30363d;color:#e6edf3}.err{color:#ff7b72}.hint{color:#8b949e;font-size:14px}
</style></head><body><main>
$body
</main></body></html>
""".trimIndent()
