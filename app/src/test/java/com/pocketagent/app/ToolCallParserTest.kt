package com.pocketagent.app

import com.pocketagent.app.agent.ToolCallParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ToolCallParserTest {

    @Test
    fun `extracts plain json tool call`() {
        val call = ToolCallParser.extract("""{"tool": "open_app", "args": {"name": "Maps"}}""")
        assertNotNull(call)
        assertEquals("open_app", call?.tool)
        assertEquals("Maps", call?.args?.get("name"))
    }

    @Test
    fun `extracts markdown fenced json tool call`() {
        val raw = """
            Sure, I'll open that for you:
            ```json
            {"tool": "set_timer", "args": {"seconds": "120", "label": "Pasta"}}
            ```
        """.trimIndent()
        val call = ToolCallParser.extract(raw)
        assertEquals("set_timer", call?.tool)
        assertEquals("120", call?.args?.get("seconds"))
        assertEquals("Pasta", call?.args?.get("label"))
    }

    @Test
    fun `extracts embedded json ignoring surrounding braces text`() {
        val raw = """Note {context} -> {"tool": "finish", "args": {"summary": "All done!"}} thank you."""
        val call = ToolCallParser.extract(raw)
        assertEquals("finish", call?.tool)
        assertEquals("All done!", call?.args?.get("summary"))
    }

    @Test
    fun `converts numeric json arg values cleanly to strings`() {
        val call = ToolCallParser.extract("""{"tool": "take_photo_timer", "args": {"seconds": 5}}""")
        assertEquals("take_photo_timer", call?.tool)
        assertEquals("5", call?.args?.get("seconds"))
    }

    @Test
    fun `returns null for plain text or invalid json`() {
        assertNull(ToolCallParser.extract("Just a normal helpful response."))
        assertNull(ToolCallParser.extract("""{"not_a_tool": "foo"}"""))
        assertNull(ToolCallParser.extract("""{"tool": "   "}"""))
        assertNull(ToolCallParser.extract("{broken json"))
    }
}
