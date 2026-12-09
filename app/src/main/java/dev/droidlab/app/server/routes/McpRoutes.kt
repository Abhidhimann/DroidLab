package dev.droidlab.app.server.routes

import android.content.Context
import dev.droidlab.app.AppGraph
import dev.droidlab.app.core.LabException
import dev.droidlab.app.mcp.AgentGuide
import dev.droidlab.app.mcp.McpHandler
import dev.droidlab.app.mcp.mcpHandler
import dev.droidlab.app.server.LabJson
import dev.droidlab.app.server.receiveTextLimited
import dev.droidlab.app.server.respondJson
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.util.AttributeKey
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** What the call log shows for an MCP call instead of a bare `POST /mcp`: the tool, and whether it failed. */
val MCP_LOG_LABEL = AttributeKey<String>("droidlab.mcpLogLabel")

/** run_flow carries up to 1 MB of YAML, which JSON escaping can grow. */
private const val MAX_MCP_BYTES = 3L * 1024 * 1024

/**
 * `POST /mcp`: the Model Context Protocol over Streamable HTTP, stateless (every reply is a plain JSON body,
 * no sessions, no SSE stream), behind the same bearer token as every other route. `GET /guide`: the same
 * instructions as plain text, for agents that use the REST routes.
 */
fun Route.mcpRoutes(context: Context, graph: AppGraph) {
    val handler = mcpHandler(context, graph)

    post("/mcp") {
        // MCP's guard against DNS rebinding. Agents' MCP clients don't send Origin; browsers always do.
        if (call.request.headers[HttpHeaders.Origin] != null) throw LabException(403, "origin_refused", "browser origins are not accepted")
        // MCP-Protocol-Version isn't checked: clients probe newer versions first (server/discover) and fall back to
        // initialize on "method not found", which the handler answers; a 400 here would only add noise to the call log.
        val text = call.receiveTextLimited(MAX_MCP_BYTES)
        val message = try {
            LabJson.parseToJsonElement(text)
        } catch (e: Exception) {
            null
        } catch (e: StackOverflowError) {
            null
        }
        if (message == null) {
            call.respondJson(McpHandler.error(JsonNull, McpHandler.PARSE_ERROR, "parse error"), HttpStatusCode.BadRequest)
            return@post
        }
        val reply = handler.handle(message)
        call.attributes.put(MCP_LOG_LABEL, logLabel(message, reply))
        when (reply) {
            null -> call.respond(HttpStatusCode.Accepted, "")
            else -> call.respondText(LabJson.encodeToString(JsonElement.serializer(), reply), ContentType.Application.Json)
        }
    }

    // No server-to-client stream and no sessions to end: 405 is how Streamable HTTP says so.
    get("/mcp") {
        call.response.header(HttpHeaders.Allow, "POST")
        call.respond(HttpStatusCode.MethodNotAllowed, "")
    }
    delete("/mcp") {
        call.response.header(HttpHeaders.Allow, "POST")
        call.respond(HttpStatusCode.MethodNotAllowed, "")
    }

    get("/guide") {
        call.respondText(AgentGuide.TEXT + "\n", ContentType.Text.Plain)
    }
}

private fun logLabel(message: JsonElement, reply: JsonElement?): String {
    val request = message as? JsonObject ?: return "batch"
    val method = (request["method"] as? JsonPrimitive)?.contentOrNull ?: return "response"
    if (method != "tools/call") return method
    val tool = ((request["params"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull ?: "?"
    val failed = (reply as? JsonObject)?.let { r ->
        "error" in r || ((r["result"] as? JsonObject)?.get("isError") as? JsonPrimitive)?.booleanOrNull == true
    } ?: false
    return if (failed) "$tool (failed)" else tool
}
