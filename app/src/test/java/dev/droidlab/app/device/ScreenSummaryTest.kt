package dev.droidlab.app.device

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSummaryTest {

    private fun node(vararg attrs: Pair<String, String>, children: List<JsonObject> = emptyList()) = JsonObject(
        mapOf(
            "attributes" to JsonObject(attrs.associate { it.first to JsonPrimitive(it.second) }),
            "children" to JsonArray(children),
        )
    )

    @Test
    fun `text, fields and tap targets in screen order`() {
        val tree = node(
            children = listOf(
                node("text" to "Welcome back", "clickable" to "false"),
                node("hintText" to "Email", "class" to "android.widget.EditText", "bounds" to "[0,780][1080,844]"),
                // A clickable row named by its child text, which isn't repeated on its own line.
                node(
                    "clickable" to "true", "bounds" to "[0,1150][1080,1256]",
                    children = listOf(node("text" to "Sign in", "clickable" to "false")),
                ),
                node("text" to "Remember me", "clickable" to "true", "checked" to "true", "bounds" to "[100,1300][260,1380]"),
                node("resource-id" to "com.x:id/fab", "clickable" to "true", "enabled" to "false", "bounds" to "[900,2000][1060,2160]"),
            ),
        )
        assertEquals(
            """
            Welcome back
            [field] Email @540,812
            [button] Sign in @540,1203
            [button, checked] Remember me @180,1340
            [button, disabled] fab @980,2080
            """.trimIndent(),
            ScreenSummary.of(tree),
        )
    }

    @Test
    fun `long screens are capped and repeated lines collapse`() {
        val tree = node(children = List(10) { node("text" to "row ${it / 2}") })
        val summary = ScreenSummary.of(tree, maxLines = 3)
        assertEquals(listOf("row 0", "row 1", "row 2", "… 2 more lines; use the full hierarchy"), summary.lines())
    }

    @Test
    fun `an empty screen says so`() {
        assertTrue(ScreenSummary.of(node()).startsWith("(nothing"))
    }
}
