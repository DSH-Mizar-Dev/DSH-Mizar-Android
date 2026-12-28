package me.shirazu.dshmizar.ui.shell

import me.shirazu.dshmizar.domain.AgentEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every engine in the picker has its own non-empty vector mark.
 *
 * The shapes are the brand outlines ported from the iOS asset catalogue, so the
 * test pins that adding a seventh engine cannot silently draw a blank (or reuse
 * another engine's) glyph.
 */
class AgentMarkGeometryTest {

    @Test
    fun `all six engines have a distinct non-empty mark`() {
        assertEquals(AgentEngine.entries.toSet(), AgentMarkGeometry.engines.toSet())
        val paths = AgentEngine.entries.associateWith { AgentMarkGeometry.pathData(it) }
        for ((engine, path) in paths) {
            assertTrue("$engine has no mark", path.isNotBlank())
            assertTrue("$engine mark is not a path", path.startsWith("M") || path.startsWith("m"))
        }
        assertEquals(6, paths.values.toSet().size)
    }

    @Test
    fun `opencode is the squared O and antigravity is the rising apex`() {
        assertEquals("M4 2H20V22H4ZM8 6V18H16V6Z", AgentMarkGeometry.pathData(AgentEngine.OPENCODE))
        assertTrue(AgentMarkGeometry.pathData(AgentEngine.ANTIGRAVITY).startsWith("M12 3.8"))
        assertEquals(24f, AgentMarkGeometry.VIEWPORT, 0f)
    }
}
