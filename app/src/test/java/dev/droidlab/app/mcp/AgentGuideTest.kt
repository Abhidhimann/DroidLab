package dev.droidlab.app.mcp

import org.junit.Assert.assertTrue
import org.junit.Test

class AgentGuideTest {

    /** Claude Code cuts server instructions after 4,096 characters, and the agent only sees what comes before. */
    @Test
    fun `instructions fit in Claude Code's limit`() {
        assertTrue("guide is ${AgentGuide.TEXT.length} chars", AgentGuide.TEXT.length <= 4096)
    }

    /** With tool search on, the instructions are what tells the agent to look for these tools at all. */
    @Test
    fun `instructions open with when to use the tools`() {
        assertTrue(AgentGuide.TEXT.startsWith("Use these tools for anything about an Android phone"))
    }
}
