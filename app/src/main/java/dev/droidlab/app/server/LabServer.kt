package dev.droidlab.app.server

import android.content.Context
import android.util.Log
import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.CallLog
import dev.droidlab.app.core.LabException
import dev.droidlab.app.server.routes.flowRoutes
import dev.droidlab.app.server.routes.infoRoutes
import dev.droidlab.app.server.routes.inputRoutes
import dev.droidlab.app.server.routes.MCP_LOG_LABEL
import dev.droidlab.app.server.routes.installRoutes
import dev.droidlab.app.server.routes.isOAuthPublic
import dev.droidlab.app.server.routes.mcpResource
import dev.droidlab.app.server.routes.mcpRoutes
import dev.droidlab.app.server.routes.oauthRoutes
import dev.droidlab.app.server.routes.protectedResourceMetadataUrl
import dev.droidlab.app.server.routes.screenRoutes
import dev.droidlab.app.server.routes.viewRoutes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException

/**
 * The HTTP API, bound to 127.0.0.1 only: the tunnel connects locally, so nothing on the Wi-Fi
 * network can reach it. Every route except `GET /`, the live view page and the OAuth sign-in routes needs
 * `Authorization: Bearer <token>`. `/mcp` also takes an OAuth access token (Claude's custom connectors).
 */
class LabServer(private val context: Context, private val graph: AppGraph) {

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    suspend fun start(port: Int) {
        val engine = embeddedServer(
            CIO,
            configure = {
                connector {
                    host = HOST
                    this.port = port
                }
                // Long flows and big uploads keep connections busy for minutes.
                connectionIdleTimeoutSeconds = 600
            },
        ) { module() }
        engine.startSuspend(wait = false)
        server = engine
    }

    suspend fun stop() {
        server?.stopSuspend(gracePeriodMillis = 500, timeoutMillis = 2_000)
        server = null
    }

    private fun Application.module() {
        intercept(ApplicationCallPipeline.Monitoring) {
            val started = System.currentTimeMillis()
            try {
                proceed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: LabException) {
                call.respondError(e.status, e.code, e.message)
            } catch (e: Exception) {
                Log.e(TAG, "unhandled error on ${call.request.path()}", e)
                // Details stay in logcat: exception text can carry file paths.
                call.respondError(500, "internal", "internal error (${e.javaClass.simpleName})")
            } finally {
                val status = call.response.status()?.value ?: 0
                if (status == 401) {
                    graph.callLog.addRejected(started)
                } else if (!call.request.path().startsWith("/view/")) { // the owner watching isn't agent activity
                    graph.callLog.add(
                        CallLog.Entry(
                            timeMillis = started,
                            method = call.request.httpMethod.value,
                            path = (call.attributes.getOrNull(MCP_LOG_LABEL)?.let { "/mcp $it" } ?: logPath(call.request.path(), call.request.uri))
                                .take(200).replace(NON_PRINTABLE, "?"),
                            status = status,
                            durationMs = System.currentTimeMillis() - started,
                        )
                    )
                }
            }
        }

        intercept(ApplicationCallPipeline.Plugins) {
            val path = call.request.path()
            val open = (call.request.httpMethod == HttpMethod.Get && (path == "/" || path == "/view")) ||
                // The one-time upload ticket in the path is the credential; the route redeems it before reading the body.
                (call.request.httpMethod == HttpMethod.Post && UPLOAD_PATH.matches(path)) ||
                isOAuthPublic(call.request.httpMethod, path)
            if (!open) {
                val header = call.request.headers[HttpHeaders.Authorization].orEmpty()
                val token = header.removePrefix("Bearer ").takeIf { header.startsWith("Bearer ") }
                // The read-only view token is good for the live view's data routes only.
                val ok = token != null &&
                    (graph.tokens.matches(token) || (path.startsWith("/view/") && graph.tokens.matchesView(token)) ||
                        // An OAuth access token is good for the MCP endpoint only, and only at the address it was issued for.
                        (path == "/mcp" && graph.oauth.checkAccess(token, mcpResource(call, graph))))
                if (!ok) {
                    // MCP authorization: the 401 tells an OAuth client where to start signing in.
                    if (path == "/mcp") {
                        call.response.header(HttpHeaders.WWWAuthenticate, "Bearer resource_metadata=\"${protectedResourceMetadataUrl(call, graph)}\"")
                    }
                    call.respondError(401, "unauthorized", "missing or wrong bearer token")
                    finish()
                }
            }
        }

        routing {
            infoRoutes(context, graph)
            screenRoutes(graph)
            inputRoutes(graph)
            installRoutes(context, graph)
            flowRoutes(graph)
            viewRoutes(context, graph)
            mcpRoutes(context, graph)
            oauthRoutes(graph)
        }
    }

    /** The call log is shown on screen and in the live view: one-time upload tickets and OAuth parameters don't belong there. */
    private fun logPath(path: String, uri: String) =
        if (path == "/authorize") path else uri.replace(Regex("^/install/upload/[^?]*"), "/install/upload/***")

    private companion object {
        const val TAG = "LabServer"
        const val HOST = "127.0.0.1"
        val NON_PRINTABLE = Regex("[^\\x20-\\x7E]")
        val UPLOAD_PATH = Regex("/install/upload/[A-Za-z0-9_-]{43}")
    }
}
