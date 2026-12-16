package dev.droidlab.app.mcp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import dev.droidlab.app.AppGraph
import dev.droidlab.app.BuildConfig
import dev.droidlab.app.core.LabException
import dev.droidlab.app.device.DeviceController
import dev.droidlab.app.flow.FlowRunner
import dev.droidlab.app.mcp.McpHandler.Companion.prop
import dev.droidlab.app.mcp.McpHandler.Companion.schema
import dev.droidlab.app.security.UploadTickets
import dev.droidlab.app.server.LabJson
import dev.droidlab.app.server.ServerState
import dev.droidlab.app.server.routes.KeyRequest
import dev.droidlab.app.server.routes.SwipeRequest
import dev.droidlab.app.server.routes.TapRequest
import dev.droidlab.app.server.routes.TypeRequest
import dev.droidlab.app.server.routes.WaitRequest
import dev.droidlab.app.server.routes.statusJson
import dev.droidlab.app.server.routes.tap
import dev.droidlab.app.server.routes.waitFor
import dev.droidlab.app.tunnel.TunnelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Locale

private const val MAX_FLOW_CHARS = 1024 * 1024
private const val LAUNCH_TIMEOUT_MS = 10_000L
private const val MAX_LAUNCH_TIMEOUT_MS = 30_000L

/**
 * The MCP tools: the same actions as the REST routes, through the same [AppGraph] calls, so the allowlist,
 * the device lock and every limit apply unchanged. Arguments decode into the REST request classes.
 */
fun deviceTools(context: Context, graph: AppGraph): List<McpTool> {
    val device = graph.device
    val pkg = "package" to prop("string", "Package name of an allowlisted app, e.g. com.example.shop")
    val selectorProps = arrayOf(
        "text" to prop("string", "Text, content description or hint: equal to it, or a full-match regex of it"),
        "id" to prop("string", "Full-match regex of the resource id, e.g. \".*:id/save\""),
        "index" to prop("integer", "Which match to use when several match (default 0)", mapOf("minimum" to JsonPrimitive(0))),
    )

    return listOf(
        McpTool(
            name = "status",
            description = "Phone and server state: accessibility service on, foreground app (\"other\" or \"system: …\" when " +
                "something not allowlisted is in front), busy, battery, screen on/locked, fullControl and the allowlist. Call it first.",
            inputSchema = schema(),
            readOnly = true,
        ) { McpResult.text(LabJson.encodeToString(JsonElement.serializer(), statusJson(context, graph))) },

        McpTool(
            name = "screenshot",
            description = "A PNG of the screen while an allowlisted app is in front. System bars and the keyboard are blacked out. " +
                "Prefer hierarchy for finding what to tap; use this to check layout and visuals.",
            inputSchema = schema(
                "scale" to prop("number", "Size factor in (0, 1]; default 0.5 keeps the image small", mapOf("exclusiveMinimum" to JsonPrimitive(0), "maximum" to JsonPrimitive(1))),
            ),
            readOnly = true,
        ) { args ->
            val scale = args.number("scale")?.toFloat() ?: 0.5f
            if (scale <= 0f || scale > 1f) throw LabException.badRequest("scale must be in (0, 1]")
            val shot = device.exclusive { device.screenshot(scale) }
            val notes = buildList {
                add("${shot.width}x${shot.height} at scale $scale")
                if (shot.redacted > 0) add("${shot.redacted} system window(s) blacked out")
                if (shot.blank) add("all black: a secure (FLAG_SECURE) window or the screen is off")
            }
            McpResult(listOf(McpContent.Image(Base64.getEncoder().encodeToString(shot.png), "image/png"), McpContent.Text(notes.joinToString("; "))))
        },

        McpTool(
            name = "hierarchy",
            description = "The UI tree of the allowlisted app on screen, Maestro-style: each node has attributes (text, " +
                "accessibilityText, hintText, resource-id, class, bounds \"[l,t][r,b]\", enabled, checked, focused, …) and children.",
            inputSchema = schema(
                "summary" to prop("boolean", "true: just the visible text and tappable elements, one line each (much shorter)"),
            ),
            readOnly = true,
        ) { args ->
            if (args.bool("summary")) McpResult.text(device.exclusive { device.summary() })
            else McpResult.text(LabJson.encodeToString(JsonElement.serializer(), device.exclusive { device.hierarchy() }))
        },

        McpTool(
            name = "tap",
            description = "Taps an element (by text or id, waiting up to timeout ms for it) or a point (x and y in screen pixels). " +
                "Returns the tapped element's bounds.",
            inputSchema = schema(
                *selectorProps,
                "x" to prop("number", "Screen x in pixels (with y, instead of a selector)"),
                "y" to prop("number", "Screen y in pixels"),
                "timeout" to prop("integer", "How long to wait for the element, ms (default 5000, max 60000)"),
            ),
        ) { args ->
            val bounds = graph.tap(args.decode(TapRequest.serializer()))
            McpResult.text(if (bounds == null) "tapped" else "tapped $bounds")
        },

        McpTool(
            name = "type_text",
            description = "Types into the focused field of the allowlisted app (tap the field first). Appends unless erase is true.",
            inputSchema = schema(
                "text" to prop("string", "The text to type"),
                "erase" to prop("boolean", "Replace the field's content instead of appending (default false)"),
                required = listOf("text"),
            ),
        ) { args ->
            val body = args.decode(TypeRequest.serializer())
            device.exclusive { device.type(body.text, body.erase) }
            McpResult.text("typed")
        },

        McpTool(
            name = "swipe",
            description = "Swipes from one point to another, in screen pixels. To scroll a list down, swipe from low to high on screen.",
            inputSchema = schema(
                "from" to pointProp("Start [x, y]"),
                "to" to pointProp("End [x, y]"),
                "ms" to prop("integer", "Duration in ms (default 300)"),
                required = listOf("from", "to"),
            ),
        ) { args ->
            val body = args.decode(SwipeRequest.serializer())
            if (body.from.size != 2 || body.to.size != 2) throw LabException.badRequest("from and to must be [x, y]")
            device.exclusive { device.swipe(body.from[0], body.from[1], body.to[0], body.to[1], body.ms) }
            McpResult.text("swiped")
        },

        McpTool(
            name = "press_key",
            description = "Presses a key: back, home, recents, enter (the keyboard's action key on the focused field) or hide_keyboard. " +
                "With full control on: notifications and quick_settings open the shade.",
            inputSchema = schema(
                "key" to prop("string", "The key", mapOf("enum" to JsonArray(DeviceController.KEYS.map(::JsonPrimitive)))),
                required = listOf("key"),
            ),
        ) { args ->
            val body = args.decode(KeyRequest.serializer())
            device.exclusive { device.key(body.key) }
            McpResult.text("pressed ${body.key}")
        },

        McpTool(
            name = "wait_for",
            description = "Waits until an element is visible (or, with visible=false, gone). Fails with timeout (408) if it doesn't happen.",
            inputSchema = schema(
                *selectorProps,
                "visible" to prop("boolean", "Wait for it to appear (true, default) or to disappear (false)"),
                "timeout" to prop("integer", "ms (default 8000, max 60000)"),
            ),
            readOnly = true,
        ) { args ->
            graph.waitFor(args.decode(WaitRequest.serializer()))
            McpResult.text("ok")
        },

        McpTool(
            name = "launch_app",
            description = "Starts an allowlisted app's launcher activity in a fresh task and waits until it is in front. " +
                "Returns what is on screen (as hierarchy summary=true), so no separate wait or look is needed.",
            inputSchema = schema(
                pkg,
                "timeout" to prop("integer", "ms to wait for the app to come to the front (default 10000, max 30000)"),
                required = listOf("package"),
            ),
        ) { args ->
            val p = args.string("package")
            val timeout = (args.number("timeout")?.toLong() ?: LAUNCH_TIMEOUT_MS).coerceIn(0, MAX_LAUNCH_TIMEOUT_MS)
            val (ms, screen) = device.exclusive { device.launchAndWait(p, timeout) }
            McpResult.text("launched $p; in front after ${"%.1f".format(Locale.ROOT, ms / 1000.0)}s\n\nScreen:\n$screen")
        },

        McpTool(
            name = "stop_app",
            description = "Force-stops an allowlisted app (through its Settings page).",
            inputSchema = schema(pkg, required = listOf("package")),
        ) { args ->
            val p = args.string("package")
            val wasRunning = device.exclusive { graph.settingsAutomation.forceStop(p) }
            McpResult.text(if (wasRunning) "stopped $p" else "$p was not running")
        },

        McpTool(
            name = "clear_app_data",
            description = "Clears an allowlisted app's storage (through its Settings page): its data on the phone is gone.",
            inputSchema = schema(pkg, required = listOf("package")),
            destructive = true,
        ) { args ->
            val p = args.string("package")
            val cleared = device.exclusive { graph.settingsAutomation.clearData(p) }
            McpResult.text(if (cleared) "cleared $p" else "$p had nothing to clear")
        },

        McpTool(
            name = "install_apk",
            description = "Gives a one-time URL for installing or updating an APK of an allowlisted app. MCP can't carry the " +
                "file, so run the curl command it returns from your shell. The URL works once and expires in 10 minutes.",
            inputSchema = schema(
                "path" to prop("string", "Optional: the APK's path on your machine, to fill into the command"),
            ),
        ) { args ->
            val path = (args["path"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "app/build/outputs/apk/debug/app-debug.apk"
            val url = "${baseUrl(graph)}/install/upload/${graph.uploadTickets.issue()}"
            McpResult.text(
                """
                Run this from your shell within ${UploadTickets.DEFAULT_TTL_MS / 60_000} minutes (the URL works once, whatever the outcome):

                curl -sS -m 600 --retry 3 --retry-delay 3 --data-binary @${shellQuote(path)} ${shellQuote(url)}

                It prints {"ok":true,"package":…,"versionCode":…} or an error. The first install of an app waits for the
                owner's tap on the phone. signature_mismatch: this build is signed with a different key than the installed one.
                Call install_apk again for each new upload.
                """.trimIndent()
            )
        },

        McpTool(
            name = "run_flow",
            description = "Runs a Maestro-style YAML flow (or {\"steps\":[…]} JSON) and reports passed, seconds, run_id, the step " +
                "log and the paths of the screenshots it took. See the server instructions for the supported commands.",
            inputSchema = schema(
                "flow" to prop("string", "The flow file's text: an appId header, ---, then the commands"),
                required = listOf("flow"),
            ),
        ) { args ->
            val source = args.string("flow")
            if (source.length > MAX_FLOW_CHARS) throw LabException(413, "too_large", "flow is larger than 1 MB")
            val report = device.exclusive { graph.flows.run(source) }
            McpResult(
                listOf(McpContent.Text(LabJson.encodeToString(FlowRunner.Report.serializer(), report))),
                isError = !report.passed,
            )
        },

        McpTool(
            name = "run_artifact",
            description = "A screenshot a flow saved, as an image: give the run_id and the file name from the flow's artifacts " +
                "(/runs/<run_id>/<file>). The newest 20 runs are kept.",
            inputSchema = schema(
                "run_id" to prop("string", "The run_id from run_flow"),
                "file" to prop("string", "The file name, e.g. 1-home.png"),
                "scale" to prop("number", "Size factor in (0, 1]; default 0.5", mapOf("exclusiveMinimum" to JsonPrimitive(0), "maximum" to JsonPrimitive(1))),
                required = listOf("run_id", "file"),
            ),
            readOnly = true,
        ) { args ->
            val file = graph.runs.file(args.string("run_id"), args.string("file"))
                ?: throw LabException(404, "not_found", "no such artifact")
            val scale = args.number("scale")?.toFloat() ?: 0.5f
            if (scale <= 0f || scale > 1f) throw LabException.badRequest("scale must be in (0, 1]")
            val png = withContext(Dispatchers.IO) { scaledPng(file.readBytes(), scale) }
            McpResult(listOf(McpContent.Image(Base64.getEncoder().encodeToString(png), "image/png")))
        },
    )
}

fun mcpHandler(context: Context, graph: AppGraph) =
    McpHandler(serverName = "droidlab", serverVersion = BuildConfig.VERSION_NAME, instructions = AgentGuide.TEXT, tools = deviceTools(context, graph))

/** Where the agent reaches this server: the tunnel, or localhost (an adb-forwarded emulator, a Termux tunnel). */
private fun baseUrl(graph: AppGraph): String {
    (graph.tunnel.state.value as? TunnelManager.State.Running)?.let { return it.url.trimEnd('/') }
    val port = (graph.serverState.value as? ServerState.Running)?.port ?: graph.prefs.port.value
    return "http://127.0.0.1:$port"
}

private fun pointProp(description: String) = prop(
    "array",
    description,
    mapOf("items" to JsonObject(mapOf("type" to JsonPrimitive("number"))), "minItems" to JsonPrimitive(2), "maxItems" to JsonPrimitive(2)),
)

private fun shellQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

private fun scaledPng(png: ByteArray, scale: Float): ByteArray {
    if (scale >= 1f) return png
    val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: throw LabException(500, "bad_artifact", "artifact is not an image")
    val scaled = bitmap.scale((bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1))
    return ByteArrayOutputStream().use { out ->
        scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        out.toByteArray()
    }
}

private fun <T> JsonObject.decode(serializer: KSerializer<T>): T = try {
    LabJson.decodeFromJsonElement(serializer, this)
} catch (e: Exception) {
    throw LabException.badRequest("invalid arguments: ${e.message?.lineSequence()?.firstOrNull()}")
}

private fun JsonObject.string(name: String): String =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        ?: throw LabException.badRequest("missing \"$name\"")

private fun JsonObject.bool(name: String): Boolean = when (val v = this[name]) {
    null -> false
    is JsonPrimitive -> v.takeIf { !it.isString }?.booleanOrNull ?: throw LabException.badRequest("\"$name\" must be true or false")
    else -> throw LabException.badRequest("\"$name\" must be true or false")
}

private fun JsonObject.number(name: String): Double? = when (val v = this[name]) {
    null -> null
    is JsonPrimitive -> v.takeIf { !it.isString }?.doubleOrNull ?: throw LabException.badRequest("\"$name\" must be a number")
    else -> throw LabException.badRequest("\"$name\" must be a number")
}
