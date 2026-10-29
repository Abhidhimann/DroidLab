package dev.droidlab.app.tunnel

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.userAgent
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.HttpURLConnection
import java.net.URI

/**
 * cloudflared's `--quick-service` target: forwards its one `POST /tunnel` to
 * api.trycloudflare.com using Android's networking (and so Android's DNS). Listens on a random
 * localhost port for the few seconds cloudflared needs it.
 */
class QuickTunnelRelay : Closeable {

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    /** Starts listening and returns the port. */
    suspend fun start(): Int {
        val engine = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                post("/tunnel") {
                    // Any local app can reach this port while it's open: never buffer an unbounded body.
                    val out = ByteArrayOutputStream()
                    if (call.receiveChannel().copyTo(out, limit = MAX_BODY + 1) > MAX_BODY) {
                        call.respondText("body too large", status = HttpStatusCode.PayloadTooLarge)
                        return@post
                    }
                    val (status, body) = forward(out.toByteArray(), call.request.userAgent())
                    call.respondBytes(body, ContentType.Application.Json, HttpStatusCode.fromValue(status))
                }
            }
        }
        engine.startSuspend(wait = false)
        server = engine
        return engine.engine.resolvedConnectors().first().port
    }

    private suspend fun forward(body: ByteArray, userAgent: String?): Pair<Int, ByteArray> = withContext(Dispatchers.IO) {
        val connection = URI(QUICK_TUNNEL_API).toURL().openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("User-Agent", userAgent ?: "cloudflared")
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            status to (stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            connection.disconnect()
        }
    }

    /** Idempotent; called from the output-reader thread and from the tunnel's cleanup. */
    @Synchronized
    override fun close() {
        val running = server ?: return
        server = null
        runBlocking { running.stopSuspend(gracePeriodMillis = 0, timeoutMillis = 500) }
    }

    private companion object {
        const val QUICK_TUNNEL_API = "https://api.trycloudflare.com/tunnel"
        const val TIMEOUT_MS = 20_000
        const val MAX_BODY = 64L * 1024
    }
}
