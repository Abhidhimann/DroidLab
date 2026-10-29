package dev.droidlab.app.server.routes

import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.LabException
import dev.droidlab.app.flow.FlowRunner
import dev.droidlab.app.server.LabJson
import dev.droidlab.app.server.readTextLimited
import dev.droidlab.app.server.receiveTextLimited
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

private const val MAX_FLOW_BYTES = 1024L * 1024

fun Route.flowRoutes(graph: AppGraph) {
    /** Body is the flow file itself (`--data-binary @flow.yaml`) or a multipart upload (`-F flow=@flow.yaml`). `?device=` is ignored. */
    post("/flow") {
        val source = if (call.request.contentType().match(ContentType.MultiPart.FormData)) {
            var text: String? = null
            call.receiveMultipart(formFieldLimit = MAX_FLOW_BYTES).forEachPart { part ->
                if (text == null) {
                    text = when (part) {
                        is PartData.FileItem -> part.provider().readTextLimited(MAX_FLOW_BYTES)
                        is PartData.FormItem -> part.value
                        else -> null
                    }
                }
                part.dispose()
            }
            text
        } else {
            call.receiveTextLimited(MAX_FLOW_BYTES)
        }
        if (source.isNullOrBlank()) throw LabException.badRequest("empty flow")
        val report = graph.device.exclusive { graph.flows.run(source) }
        call.respondText(LabJson.encodeToString(FlowRunner.Report.serializer(), report), ContentType.Application.Json, HttpStatusCode.OK)
    }

    get("/runs/{id}/{file}") {
        val file = graph.runs.file(call.parameters["id"].orEmpty(), call.parameters["file"].orEmpty())
            ?: throw LabException(404, "not_found", "no such artifact")
        call.respondFile(file)
    }
}
