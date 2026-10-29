package dev.droidlab.app.flow

import dev.droidlab.app.device.Selector
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.ConstructNode
import org.snakeyaml.engine.v2.constructor.ConstructYamlNull
import org.snakeyaml.engine.v2.nodes.Tag
import org.snakeyaml.engine.v2.resolver.ScalarResolver
import org.snakeyaml.engine.v2.schema.FailsafeSchema
import org.snakeyaml.engine.v2.schema.Schema

class FlowParseException(message: String) : Exception(message)

/**
 * Parses a flow file. JSON is valid YAML, so one parser covers both shapes:
 * - Maestro: an optional header document (`appId: …`), `---`, then a list of commands.
 * - JSON:    `{"appId": "…", "steps": [ …commands… ]}`.
 * Commands are Maestro's: a bare string (`back`) or a one-key map (`tapOn: Save`).
 */
object FlowParser {

    /** Every scalar stays a string, like Maestro ("1.50" must not become 1.5); empty values are null. */
    private object TextSchema : Schema {
        private val failsafe = FailsafeSchema()
        override fun getScalarResolver(): ScalarResolver = failsafe.scalarResolver
        override fun getSchemaTagConstructors(): Map<Tag, ConstructNode> =
            failsafe.schemaTagConstructors + (Tag.NULL to ConstructYamlNull())
    }

    fun parse(source: String): Flow = try {
        parseDocuments(source)
    } catch (e: StackOverflowError) {
        // Deep nesting, or an alias that refers to itself (snakeyaml-engine builds the cycle; printing it recurses).
        throw FlowParseException("flow is nested too deeply or refers to itself")
    }

    private fun parseDocuments(source: String): Flow {
        val documents = try {
            Load(LoadSettings.builder().setSchema(TextSchema).build()).loadAllFromString(source).filterNotNull().toList()
        } catch (e: Exception) {
            throw FlowParseException("flow is not valid YAML/JSON: ${e.message?.lineSequence()?.firstOrNull()}")
        }
        var appId: String? = null
        var commands: List<*>? = null
        for (doc in documents) {
            when {
                doc is List<*> -> commands = doc
                doc is Map<*, *> && doc["steps"] is List<*> -> {
                    appId = doc["appId"]?.toString() ?: appId
                    commands = doc["steps"] as List<*>
                }
                doc is Map<*, *> -> appId = doc["appId"]?.toString() ?: appId
                else -> throw FlowParseException("unexpected document: $doc")
            }
        }
        val list = commands ?: throw FlowParseException("flow has no commands (expected a list after '---', or {\"steps\": [...]})")
        return Flow(appId, list.mapIndexed { i, command -> parseCommand(command, appId, i + 1) })
    }

    private fun parseCommand(command: Any?, appId: String?, number: Int): FlowStep {
        val (name, arg) = when (command) {
            is String -> command to null
            is Map<*, *> if command.size == 1 -> command.keys.first().toString() to command.values.first()?.takeUnless { it == "" }
            else -> throw FlowParseException("step $number: expected a command name or a one-key map, got $command")
        }
        fun fail(message: String): Nothing = throw FlowParseException("step $number ($name): $message")
        fun app(): String = (arg as? String) ?: (arg as? Map<*, *>)?.get("appId")?.toString() ?: appId
            ?: fail("no appId (set it in the flow header or on the command)")

        return when (name) {
            "launchApp" -> {
                val map = arg as? Map<*, *>
                FlowStep.LaunchApp(app(), clearState = map.bool("clearState", false), stopApp = map.bool("stopApp", false))
            }
            "stopApp" -> FlowStep.StopApp(app())
            "clearState" -> FlowStep.ClearState(app())
            "tapOn" -> {
                val map = arg as? Map<*, *>
                val point = map?.get("point")?.let { parsePoint(it.toString()) ?: fail("bad point \"$it\"") }
                val selector = if (point == null) selector(arg) ?: fail("needs text, id or point") else null
                FlowStep.TapOn(selector, point, optional = map.bool("optional", false))
            }
            "inputText" -> FlowStep.InputText(arg?.toString() ?: fail("needs the text to type"))
            "eraseText" -> FlowStep.EraseText(
                when (arg) {
                    null -> DEFAULT_ERASE
                    is Number -> arg.toInt()
                    is Map<*, *> -> arg.int("charactersToErase") ?: DEFAULT_ERASE
                    else -> arg.toString().toIntOrNull() ?: fail("expected a number of characters")
                }
            )
            "hideKeyboard" -> FlowStep.HideKeyboard
            "back" -> FlowStep.PressKey("back")
            "pressKey" -> FlowStep.PressKey(
                when (val key = arg?.toString()?.lowercase()) {
                    "back", "home", "enter" -> key
                    else -> fail("only back, home and enter are supported, got \"$arg\"")
                }
            )
            "assertVisible", "assertNotVisible" -> FlowStep.AssertVisible(
                selector(arg) ?: fail("needs text or id"),
                visible = name == "assertVisible",
                timeoutMs = ASSERT_TIMEOUT_MS,
                optional = (arg as? Map<*, *>).bool("optional", false),
            )
            "waitFor" -> FlowStep.AssertVisible(
                selector(arg) ?: fail("needs text or id"),
                visible = true,
                timeoutMs = (arg as? Map<*, *>)?.long("timeout") ?: ASSERT_TIMEOUT_MS,
                optional = false,
            )
            "extendedWaitUntil" -> {
                val map = arg as? Map<*, *> ?: fail("needs visible/notVisible and timeout")
                val timeout = map.long("timeout") ?: ASSERT_TIMEOUT_MS
                val visible = map["visible"]
                val notVisible = map["notVisible"]
                when {
                    visible != null -> FlowStep.AssertVisible(selector(visible) ?: fail("bad visible selector"), true, timeout, map.bool("optional", false))
                    notVisible != null -> FlowStep.AssertVisible(selector(notVisible) ?: fail("bad notVisible selector"), false, timeout, map.bool("optional", false))
                    else -> fail("needs visible or notVisible")
                }
            }
            "scroll" -> FlowStep.Swipe(FlowPoint(50f, 70f, true), FlowPoint(50f, 30f, true), SCROLL_MS)
            "swipe" -> parseSwipe(arg as? Map<*, *> ?: fail("needs direction, or start and end")) { fail(it) }
            "takeScreenshot" -> FlowStep.TakeScreenshot(
                (arg as? Map<*, *>)?.get("path")?.toString() ?: arg?.takeUnless { it is Map<*, *> }?.toString()
            )
            "waitForAnimationToEnd" -> FlowStep.WaitForAnimationToEnd((arg as? Map<*, *>)?.long("timeout") ?: SETTLE_MS)
            else -> fail("unsupported command; supported: $SUPPORTED")
        }
    }

    private inline fun parseSwipe(map: Map<*, *>, fail: (String) -> Nothing): FlowStep.Swipe {
        val duration = map.long("duration") ?: SWIPE_MS
        map["direction"]?.let { direction ->
            val (from, to) = when (direction.toString().uppercase()) {
                "UP" -> FlowPoint(50f, 70f, true) to FlowPoint(50f, 30f, true)
                "DOWN" -> FlowPoint(50f, 30f, true) to FlowPoint(50f, 70f, true)
                "LEFT" -> FlowPoint(85f, 50f, true) to FlowPoint(15f, 50f, true)
                "RIGHT" -> FlowPoint(15f, 50f, true) to FlowPoint(85f, 50f, true)
                else -> fail("direction must be UP, DOWN, LEFT or RIGHT")
            }
            return FlowStep.Swipe(from, to, duration)
        }
        val start = map["start"]?.toString()?.let(::parsePoint) ?: fail("needs direction, or start and end points")
        val end = map["end"]?.toString()?.let(::parsePoint) ?: fail("needs an end point")
        return FlowStep.Swipe(start, end, duration)
    }

    /** "50%,80%" or "540,1200". */
    fun parsePoint(value: String): FlowPoint? {
        val parts = value.split(',').map { it.trim() }
        if (parts.size != 2) return null
        val percent = parts.all { it.endsWith('%') }
        if (!percent && parts.any { it.endsWith('%') }) return null
        val x = parts[0].removeSuffix("%").toFloatOrNull() ?: return null
        val y = parts[1].removeSuffix("%").toFloatOrNull() ?: return null
        if (percent && (x !in 0f..100f || y !in 0f..100f)) return null
        return FlowPoint(x, y, percent)
    }

    private fun selector(arg: Any?): Selector? = when (arg) {
        is String -> Selector(text = arg)
        is Map<*, *> -> {
            val text = arg["text"]?.toString()
            val id = arg["id"]?.toString()
            if (text == null && id == null) null else Selector(text, id, arg.int("index") ?: 0)
        }
        else -> null
    }

    private fun Map<*, *>?.bool(key: String, default: Boolean): Boolean = when (val v = this?.get(key)) {
        is Boolean -> v
        is String -> v.toBooleanStrictOrNull() ?: default
        else -> default
    }

    private fun Map<*, *>.int(key: String): Int? = long(key)?.toInt()

    private fun Map<*, *>.long(key: String): Long? = when (val v = this[key]) {
        is Number -> v.toLong()
        is String -> v.toLongOrNull()
        else -> null
    }

    private const val DEFAULT_ERASE = 50
    private const val ASSERT_TIMEOUT_MS = 7_000L
    private const val SCROLL_MS = 500L
    private const val SWIPE_MS = 400L
    private const val SETTLE_MS = 1_000L
    private const val SUPPORTED = "launchApp, stopApp, clearState, tapOn, inputText, eraseText, hideKeyboard, back, " +
        "pressKey, assertVisible, assertNotVisible, extendedWaitUntil, waitFor, scroll, swipe, takeScreenshot, waitForAnimationToEnd"
}
