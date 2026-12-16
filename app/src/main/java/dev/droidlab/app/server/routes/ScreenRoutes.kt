package dev.droidlab.app.server.routes

import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.LabException
import dev.droidlab.app.server.respondJson
import io.ktor.http.ContentType
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

fun Route.screenRoutes(graph: AppGraph) {
    val device = graph.device

    get("/hierarchy") {
        if (call.request.queryParameters["summary"] == "true") call.respondText(device.exclusive { device.summary() })
        else call.respondJson(device.exclusive { device.hierarchy() })
    }

    get("/screenshot") {
        val scale = call.request.queryParameters["scale"]?.let {
            it.toFloatOrNull()?.takeIf { s -> s > 0f && s <= 1f } ?: throw LabException.badRequest("scale must be in (0, 1]")
        } ?: 1f
        val shot = device.exclusive { device.screenshot(scale) }
        call.response.header("X-DroidLab-Size", "${shot.width}x${shot.height}")
        if (shot.blank) call.response.header("X-DroidLab-Blank", "true")
        if (shot.redacted > 0) call.response.header("X-DroidLab-Redacted", shot.redacted.toString())
        call.respondBytes(shot.png, ContentType.Image.PNG)
    }
}
