package dev.droidlab.app.server.routes

import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.LabException
import dev.droidlab.app.device.Selector
import dev.droidlab.app.server.receiveJson
import dev.droidlab.app.server.requiredQuery
import dev.droidlab.app.server.respondOk
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

@Serializable
data class TapRequest(val x: Float? = null, val y: Float? = null, val text: String? = null, val id: String? = null, val index: Int = 0, val timeout: Long = 5000)

@Serializable
data class TypeRequest(val text: String, val erase: Boolean = false)

@Serializable
data class SwipeRequest(val from: List<Float>, val to: List<Float>, val ms: Long = 300)

@Serializable
data class KeyRequest(val key: String)

@Serializable
data class WaitRequest(val text: String? = null, val id: String? = null, val index: Int = 0, val timeout: Long = 8000, val visible: Boolean = true)

internal const val MAX_WAIT_MS = 60_000L

fun Route.inputRoutes(graph: AppGraph) {
    val device = graph.device

    post("/tap") {
        val bounds = graph.tap(call.receiveJson<TapRequest>())
        call.respondOk(mapOf("bounds" to bounds))
    }

    post("/type") {
        val body = call.receiveJson<TypeRequest>()
        device.exclusive { device.type(body.text, body.erase) }
        call.respondOk()
    }

    post("/swipe") {
        val body = call.receiveJson<SwipeRequest>()
        if (body.from.size != 2 || body.to.size != 2) throw LabException.badRequest("from and to must be [x, y]")
        device.exclusive { device.swipe(body.from[0], body.from[1], body.to[0], body.to[1], body.ms) }
        call.respondOk()
    }

    post("/key") {
        val body = call.receiveJson<KeyRequest>()
        device.exclusive { device.key(body.key) }
        call.respondOk()
    }

    post("/wait") {
        graph.waitFor(call.receiveJson<WaitRequest>())
        call.respondOk()
    }

    post("/launch") {
        val pkg = call.requiredQuery("package")
        val timeout = call.request.queryParameters["timeout"]?.let {
            it.toLongOrNull()?.takeIf { t -> t in 0..30_000 } ?: throw LabException.badRequest("timeout must be 0..30000 ms")
        } ?: 10_000L
        val (ms, screen) = device.exclusive { device.launchAndWait(pkg, timeout) }
        call.respondOk(mapOf("ms" to ms, "screen" to screen))
    }

    post("/stop") {
        val pkg = call.requiredQuery("package")
        val stopped = device.exclusive { graph.settingsAutomation.forceStop(pkg) }
        call.respondOk(mapOf("wasRunning" to stopped))
    }

    post("/clear") {
        val pkg = call.requiredQuery("package")
        val cleared = device.exclusive { graph.settingsAutomation.clearData(pkg) }
        call.respondOk(mapOf("cleared" to cleared))
    }
}

/** Taps a point or an element; the element's bounds, or null for a point. Shared by REST and MCP. */
internal suspend fun AppGraph.tap(body: TapRequest): String? = device.exclusive {
    if (body.x != null && body.y != null) {
        device.tap(body.x, body.y)
        null
    } else {
        device.tap(selector(body.text, body.id, body.index), body.timeout.coerceIn(0, MAX_WAIT_MS))
    }
}

/** Waits for an element to appear (or go); 408 with the reason when it doesn't. Shared by REST and MCP. */
internal suspend fun AppGraph.waitFor(body: WaitRequest) {
    val selector = selector(body.text, body.id, body.index)
    val timeout = body.timeout.coerceIn(0, MAX_WAIT_MS)
    val ok = device.exclusive { device.waitFor(selector, body.visible, timeout) }
    if (!ok) {
        val why = when {
            body.visible -> "not visible"
            !allowlist.contains(device.foregroundPackage()) -> "can't be confirmed gone: the foreground app is not allowlisted"
            else -> "still visible"
        }
        throw LabException.timeout("$selector $why after $timeout ms")
    }
}

private fun selector(text: String?, id: String?, index: Int): Selector {
    if (text == null && id == null) throw LabException.badRequest("give x and y, text, or id")
    if (index < 0) throw LabException.badRequest("index must be >= 0")
    return Selector(text, id, index)
}
