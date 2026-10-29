package dev.droidlab.app.flow

import dev.droidlab.app.device.Selector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowParserTest {

    @Test
    fun `parses a Maestro flow with header`() {
        val flow = FlowParser.parse(
            """
            appId: com.example.shop
            ---
            - launchApp:
                clearState: true
            - extendedWaitUntil:
                visible: "Today's Sales"
                timeout: 8000
            - tapOn: "Stock"
            - tapOn:
                text: "Save"
                index: 1
            - tapOn:
                point: "50%,80%"
            - inputText: "Lays"
            - eraseText: 3
            - hideKeyboard
            - back
            - assertNotVisible: "Error"
            - scroll
            - swipe:
                direction: LEFT
            - takeScreenshot: stock
            """.trimIndent()
        )
        assertEquals("com.example.shop", flow.appId)
        assertEquals(
            listOf(
                FlowStep.LaunchApp("com.example.shop", clearState = true, stopApp = false),
                FlowStep.AssertVisible(Selector(text = "Today's Sales"), visible = true, timeoutMs = 8000, optional = false),
                FlowStep.TapOn(Selector(text = "Stock"), null, optional = false),
                FlowStep.TapOn(Selector(text = "Save", index = 1), null, optional = false),
                FlowStep.TapOn(null, FlowPoint(50f, 80f, percent = true), optional = false),
                FlowStep.InputText("Lays"),
                FlowStep.EraseText(3),
                FlowStep.HideKeyboard,
                FlowStep.PressKey("back"),
                FlowStep.AssertVisible(Selector(text = "Error"), visible = false, timeoutMs = 7000, optional = false),
                FlowStep.Swipe(FlowPoint(50f, 70f, true), FlowPoint(50f, 30f, true), 500),
                FlowStep.Swipe(FlowPoint(85f, 50f, true), FlowPoint(15f, 50f, true), 400),
                FlowStep.TakeScreenshot("stock"),
            ),
            flow.steps,
        )
    }

    @Test
    fun `parses the JSON step list`() {
        val flow = FlowParser.parse(
            """{"steps":[{"launchApp":"com.example.shop"},{"waitFor":{"text":"Today's Sales","timeout":8000}},
               {"tapOn":"Stock"},{"takeScreenshot":"stock"}]}"""
        )
        assertNull(flow.appId)
        assertEquals(FlowStep.LaunchApp("com.example.shop", false, false), flow.steps[0])
        assertEquals(FlowStep.AssertVisible(Selector(text = "Today's Sales"), true, 8000, false), flow.steps[1])
        assertEquals(4, flow.steps.size)
    }

    @Test
    fun `unquoted scalars keep their text`() {
        val steps = FlowParser.parse("- inputText: 1.50\n- tapOn: 100\n- assertVisible: 2024\n- launchApp:\n    appId: a.b\n    clearState: true").steps
        assertEquals(FlowStep.InputText("1.50"), steps[0])
        assertEquals(FlowStep.TapOn(Selector(text = "100"), null, optional = false), steps[1])
        assertEquals(Selector(text = "2024"), (steps[2] as FlowStep.AssertVisible).selector)
        assertEquals(FlowStep.LaunchApp("a.b", clearState = true, stopApp = false), steps[3])
    }

    @Test
    fun `command with an empty value is treated as no argument`() {
        assertEquals(FlowStep.PressKey("back"), FlowParser.parse("- back:").steps.single())
        assertEquals(FlowStep.LaunchApp("a.b", false, false), FlowParser.parse("appId: a.b\n---\n- launchApp:").steps.single())
    }

    @Test
    fun `eraseText defaults to 50 characters`() {
        assertEquals(FlowStep.EraseText(50), FlowParser.parse("- eraseText").steps.single())
    }

    @Test
    fun `unknown command fails with its name and step number`() {
        val e = assertThrows(FlowParseException::class.java) { FlowParser.parse("- back\n- doMagic: yes") }
        assertTrue(e.message!!, e.message!!.startsWith("step 2 (doMagic): unsupported command"))
    }

    @Test
    fun `launchApp without any appId fails`() {
        assertThrows(FlowParseException::class.java) { FlowParser.parse("- launchApp") }
    }

    @Test
    fun `deeply nested YAML fails cleanly instead of overflowing the stack`() {
        val e = assertThrows(FlowParseException::class.java) { FlowParser.parse("- " + "[".repeat(300_000)) }
        assertTrue(e.message!!, "nested too deeply" in e.message!! || "not valid" in e.message!!)
    }

    @Test
    fun `self-referencing alias fails cleanly`() {
        assertThrows(FlowParseException::class.java) { FlowParser.parse("- tapOn: &a [*a]") }
    }

    @Test
    fun `pressKey accepts enter`() {
        assertEquals(FlowStep.PressKey("enter"), FlowParser.parse("- pressKey: Enter").steps.single())
    }

    @Test
    fun `invalid YAML fails cleanly`() {
        assertThrows(FlowParseException::class.java) { FlowParser.parse("- tapOn: [unclosed") }
    }

    @Test
    fun `points in pixels and percent`() {
        assertEquals(FlowPoint(540f, 1200f, false), FlowParser.parsePoint("540, 1200"))
        assertEquals(FlowPoint(50f, 80f, true), FlowParser.parsePoint("50%,80%"))
        assertNull(FlowParser.parsePoint("50%,80"))
        assertNull(FlowParser.parsePoint("150%,80%"))
        assertNull(FlowParser.parsePoint("abc"))
    }

    @Test
    fun `screenshot file names are safe`() {
        assertEquals("1-stock.png", RunStore.fileName("stock", 1))
        assertEquals("2-evil.png", RunStore.fileName("../../evil.png", 2))
        assertEquals("3.png", RunStore.fileName(null, 3))
        assertEquals("4-a_b.png", RunStore.fileName("a b", 4))
        assertTrue(RunStore.SAFE_NAME.matches(RunStore.fileName("x".repeat(500), 5)))
    }
}
