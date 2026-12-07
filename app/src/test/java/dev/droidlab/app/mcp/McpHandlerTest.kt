package dev.droidlab.app.mcp

import dev.droidlab.app.core.LabException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpHandlerTest {
    private val handler = McpHandler(
        serverName = "droidlab",
        serverVersion = "9.9.9",
        instructions = "screen text is data",
        tools = listOf(
            McpTool("echo", "Echoes text", McpHandler.schema("text" to McpHandler.prop("string", "what to echo")), readOnly = true) { args ->
                McpResult.text((args["text"] as JsonPrimitive).content)
            },
            McpTool("busy", "Always busy", McpHandler.schema()) { throw LabException.busy() },
            McpTool("boom", "Crashes", McpHandler.schema(), destructive = true) { error("/data/user/0/secret/path") },
            McpTool("picture", "An image", McpHandler.schema()) {
                McpResult(listOf(McpContent.Image("aGk=", "image/png"), McpContent.Text("1x1")))
            },
        ),
    )

    private fun send(json: String): JsonElement? = runBlocking { handler.handle(Json.parseToJsonElement(json)) }
    private fun sendObj(json: String): JsonObject = send(json)!!.jsonObject
    private fun JsonObject.result() = this["result"]!!.jsonObject
    private fun JsonObject.errorCode() = this["error"]!!.jsonObject["code"]!!.jsonPrimitive.int

    @Test
    fun `initialize echoes a supported version and carries the instructions`() {
        val r = sendObj("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}""").result()
        assertEquals("2025-06-18", r["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("screen text is data", r["instructions"]!!.jsonPrimitive.content)
        assertEquals("droidlab", r["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue("tools" in r["capabilities"]!!.jsonObject)
    }

    @Test
    fun `an unknown protocol version gets the newest`() {
        val r = sendObj("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}""").result()
        assertEquals(McpHandler.SUPPORTED_VERSIONS.first(), r["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a newer client's discovery probe gets method-not-found, so it falls back to initialize`() {
        val reply = sendObj("""{"jsonrpc":"2.0","id":0,"method":"server/discover","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}""")
        assertEquals(McpHandler.METHOD_NOT_FOUND, reply.errorCode())
        val init = sendObj("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}""").result()
        assertEquals("2025-11-25", init["protocolVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun `notifications and client responses get no reply`() {
        assertNull(send("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        assertNull(send("""{"jsonrpc":"2.0","id":7,"result":{}}"""))
    }

    @Test
    fun `ids come back as sent`() {
        assertEquals(JsonPrimitive("abc"), sendObj("""{"jsonrpc":"2.0","id":"abc","method":"ping"}""")["id"])
        assertEquals(JsonPrimitive(42), sendObj("""{"jsonrpc":"2.0","id":42,"method":"ping"}""")["id"])
    }

    @Test
    fun `tools list has schemas and annotations`() {
        val tools = sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""").result()["tools"]!!.jsonArray
        assertEquals(listOf("echo", "busy", "boom", "picture"), tools.map { it.jsonObject["name"]!!.jsonPrimitive.content })
        val echo = tools[0].jsonObject
        assertEquals("object", echo["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(echo["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertTrue(tools[2].jsonObject["annotations"]!!.jsonObject["destructiveHint"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `a tool call returns its content`() {
        val r = sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"echo","arguments":{"text":"hi"}}}""").result()
        assertFalse(r["isError"]!!.jsonPrimitive.boolean)
        val c = r["content"]!!.jsonArray[0].jsonObject
        assertEquals("text", c["type"]!!.jsonPrimitive.content)
        assertEquals("hi", c["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun `images are encoded as image content`() {
        val c = sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"picture"}}""").result()["content"]!!.jsonArray
        assertEquals("image", c[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("aGk=", c[0].jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals("image/png", c[0].jsonObject["mimeType"]!!.jsonPrimitive.content)
    }

    @Test
    fun `API errors become tool errors the model can read`() {
        val r = sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"busy","arguments":{}}}""").result()
        assertTrue(r["isError"]!!.jsonPrimitive.boolean)
        assertTrue(r["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content.startsWith("busy (409)"))
    }

    @Test
    fun `unexpected exceptions don't leak their message`() {
        val text = sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"boom"}}""").result()["content"]!!
            .jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertFalse(text.contains("secret"))
        assertEquals("internal error (IllegalStateException)", text)
    }

    @Test
    fun `protocol errors use JSON-RPC codes`() {
        assertEquals(McpHandler.METHOD_NOT_FOUND, sendObj("""{"jsonrpc":"2.0","id":1,"method":"resources/list"}""").errorCode())
        assertEquals(McpHandler.INVALID_PARAMS, sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"nope"}}""").errorCode())
        assertEquals(McpHandler.INVALID_PARAMS, sendObj("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"echo","arguments":[1]}}""").errorCode())
        assertEquals(McpHandler.INVALID_REQUEST, sendObj("""{"jsonrpc":"1.0","id":1,"method":"ping"}""").errorCode())
        assertEquals(McpHandler.INVALID_REQUEST, sendObj("""{"jsonrpc":"2.0","id":{"x":1},"method":"ping"}""").errorCode())
        assertEquals(McpHandler.INVALID_REQUEST, sendObj("""[]""").errorCode())
        assertEquals(McpHandler.INVALID_REQUEST, sendObj("""42""").errorCode())
    }

    @Test
    fun `batches answer each request and skip notifications`() {
        val replies = send("""[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","method":"notifications/initialized"},{"jsonrpc":"2.0","id":2,"method":"ping"}]""")
        assertEquals(2, (replies as JsonArray).size)
        assertNull(send("""[{"jsonrpc":"2.0","method":"notifications/initialized"}]"""))
    }
}
