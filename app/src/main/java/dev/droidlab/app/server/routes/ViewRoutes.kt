package dev.droidlab.app.server.routes

import android.content.Context
import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.LabException
import dev.droidlab.app.server.respondJson
import io.ktor.http.ContentType
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The owner's live view: `/view` is a self-contained page (no auth, holds no secret) that polls the two
 * data routes with the read-only view token it finds in the URL fragment. The data routes also accept
 * the bearer token. Nothing here can act on the device, and none of it shows in the call log.
 */
fun Route.viewRoutes(context: Context, graph: AppGraph) {
    val page by lazy { context.assets.open("view.html").use { it.readBytes() } }

    get("/view") {
        // The page talks only to this origin and shows only blob images; no external resources at all.
        call.response.header(
            "Content-Security-Policy",
            "default-src 'none'; img-src blob:; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'",
        )
        call.response.header("Referrer-Policy", "no-referrer")
        call.response.header("X-Content-Type-Options", "nosniff")
        call.respondBytes(page, ContentType.Text.Html.withParameter("charset", "utf-8"))
    }

    get("/view/status") {
        val device = graph.device
        call.respondJson(
            buildJsonObject {
                put("accessibility", device.serviceOrNull() != null)
                put("foreground", JsonPrimitive(foregroundLabel(graph, device.foregroundPackage())))
                put("busy", device.isBusy)
                putJsonObject("screen") {
                    put("on", device.isScreenOn())
                    put("locked", device.isLocked())
                }
                put("rejected", graph.callLog.rejected.value.count)
                putJsonArray("calls") {
                    graph.callLog.entries.value.take(RECENT_CALLS).forEach { e ->
                        addJsonObject {
                            put("time", e.timeMillis)
                            put("method", e.method)
                            put("path", e.path)
                            put("status", e.status)
                            put("ms", e.durationMs)
                        }
                    }
                }
            }
        )
    }

    get("/view/screenshot") {
        val scale = call.request.queryParameters["scale"]?.let {
            it.toFloatOrNull()?.takeIf { s -> s > 0f && s <= 1f } ?: throw LabException.badRequest("scale must be in (0, 1]")
        } ?: DEFAULT_SCALE
        val shot = graph.device.peekScreenshot(scale)
        call.response.header("Cache-Control", "no-store")
        if (shot.redacted > 0) call.response.header("X-DroidLab-Redacted", shot.redacted.toString())
        call.respondBytes(shot.png, ContentType.Image.PNG)
    }
}

private const val RECENT_CALLS = 30
private const val DEFAULT_SCALE = 0.4f
