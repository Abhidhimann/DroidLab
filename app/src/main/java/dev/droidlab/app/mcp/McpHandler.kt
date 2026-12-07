package dev.droidlab.app.mcp

import dev.droidlab.app.core.LabException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One MCP tool: what `tools/list` shows, and what `tools/call` runs. */
class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    /** Shown to clients as `annotations`, so they can decide what needs the user's approval. */
    val readOnly: Boolean = false,
    val destructive: Boolean = false,
    val call: suspend (arguments: JsonObject) -> McpResult,
)

sealed interface McpContent {
    data class Text(val text: String) : McpContent
    data class Image(val base64: String, val mimeType: String) : McpContent
}

class McpResult(val content: List<McpContent>, val isError: Boolean = false) {
    companion object {
        fun text(text: String) = McpResult(listOf(McpContent.Text(text)))
        fun error(text: String) = McpResult(listOf(McpContent.Text(text)), isError = true)
    }
}

/**
 * The JSON-RPC side of the Model Context Protocol (tools only), for the Streamable HTTP transport in its
 * stateless form: every POST carries one message (or a batch) and gets its answer in the response body,
 * so there are no sessions and no server-sent events. Transport concerns (auth, body limits, status codes)
 * stay in the route; this class only maps messages to replies, so it runs in plain JVM unit tests.
 */
class McpHandler(
    private val serverName: String,
    private val serverVersion: String,
    private val instructions: String,
    tools: List<McpTool>,
) {
    private val tools = tools.associateBy { it.name }

    /** The reply to [message], or null when nothing is owed (notifications, client responses). */
    suspend fun handle(message: JsonElement): JsonElement? = when (message) {
        is JsonArray ->
            if (message.isEmpty()) error(JsonNull, INVALID_REQUEST, "empty batch")
            else message.mapNotNull { handleOne(it) }.takeIf { it.isNotEmpty() }?.let(::JsonArray)
        else -> handleOne(message)
    }

    private suspend fun handleOne(message: JsonElement): JsonElement? {
        val obj = message as? JsonObject ?: return error(JsonNull, INVALID_REQUEST, "expected a JSON-RPC object")
        val id = obj["id"]
        val validId = id == null || (id is JsonPrimitive && id !is JsonNull)
        if ((obj["jsonrpc"] as? JsonPrimitive)?.contentOrNull != "2.0" || !validId) {
            return error(id.orNullJson(), INVALID_REQUEST, "not a JSON-RPC 2.0 message")
        }
        val method = (obj["method"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            // A response to something we never send (sampling, elicitation): nothing to do.
            ?: return if (id != null && ("result" in obj || "error" in obj)) null else error(id.orNullJson(), INVALID_REQUEST, "missing method")
        val params = obj["params"] as? JsonObject ?: JsonObject(emptyMap())
        if (id == null) return null // A notification (initialized, cancelled, …): no reply, ever.
        return when (method) {
            "initialize" -> result(id, initialize(params))
            "ping" -> result(id, JsonObject(emptyMap()))
            "tools/list" -> result(id, toolList())
            "tools/call" -> callTool(id, params)
            else -> error(id, METHOD_NOT_FOUND, "method not found: $method")
        }
    }

    private fun initialize(params: JsonObject): JsonObject {
        val requested = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
        return buildJsonObject {
            put("protocolVersion", negotiateVersion(requested))
            putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            putJsonObject("serverInfo") {
                put("name", serverName)
                put("version", serverVersion)
            }
            put("instructions", instructions)
        }
    }

    private fun toolList() = buildJsonObject {
        putJsonArray("tools") {
            tools.values.forEach { tool ->
                addJsonObject {
                    put("name", tool.name)
                    put("description", tool.description)
                    put("inputSchema", tool.inputSchema)
                    putJsonObject("annotations") {
                        put("readOnlyHint", tool.readOnly)
                        put("destructiveHint", tool.destructive)
                        put("openWorldHint", false)
                    }
                }
            }
        }
    }

    private suspend fun callTool(id: JsonElement, params: JsonObject): JsonElement {
        val name = (params["name"] as? JsonPrimitive)?.contentOrNull
            ?: return error(id, INVALID_PARAMS, "tools/call needs a tool name")
        val tool = tools[name] ?: return error(id, INVALID_PARAMS, "unknown tool: $name")
        val arguments = when (val a = params["arguments"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> a
            else -> return error(id, INVALID_PARAMS, "arguments must be an object")
        }
        // Failures of the tool itself are results with isError, so the model sees them and can react.
        val outcome = try {
            tool.call(arguments)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LabException) {
            McpResult.error("${e.code} (${e.status}): ${e.message}")
        } catch (e: Exception) {
            // Details stay out of the reply: exception text can carry file paths.
            McpResult.error("internal error (${e.javaClass.simpleName})")
        }
        return result(id, encode(outcome))
    }

    private fun encode(outcome: McpResult) = buildJsonObject {
        put("content", buildJsonArray {
            outcome.content.forEach { c ->
                addJsonObject {
                    when (c) {
                        is McpContent.Text -> { put("type", "text"); put("text", c.text) }
                        is McpContent.Image -> { put("type", "image"); put("data", c.base64); put("mimeType", c.mimeType) }
                    }
                }
            }
        })
        put("isError", outcome.isError)
    }

    private fun result(id: JsonElement, result: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun JsonElement?.orNullJson(): JsonElement = this?.takeIf { it is JsonPrimitive } ?: JsonNull

    companion object {
        /** Newest first. A client asking for one of these gets it; anything else gets the newest. */
        val SUPPORTED_VERSIONS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")

        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602

        fun negotiateVersion(requested: String?): String =
            requested?.takeIf { it in SUPPORTED_VERSIONS } ?: SUPPORTED_VERSIONS.first()

        fun error(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            putJsonObject("error") {
                put("code", code)
                put("message", message)
            }
        }

        /** A JSON Schema object for a tool's arguments. */
        fun schema(vararg properties: Pair<String, JsonObject>, required: List<String> = emptyList()): JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", JsonObject(properties.toMap()))
            if (required.isNotEmpty()) putJsonArray("required") { required.forEach { add(it) } }
            put("additionalProperties", false)
        }

        /** One property of a [schema]: `type` is a JSON Schema type name. */
        fun prop(type: String, description: String, extra: Map<String, JsonElement> = emptyMap()): JsonObject =
            JsonObject(mapOf("type" to JsonPrimitive(type), "description" to JsonPrimitive(description)) + extra)
    }
}
