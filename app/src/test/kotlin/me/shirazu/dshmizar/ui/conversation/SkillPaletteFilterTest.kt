package me.shirazu.dshmizar.ui.conversation

import me.shirazu.mizar.kit.AgentSkill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillPaletteFilterTest {

    private fun skill(
        id: String,
        name: String = id,
        engine: String? = null,
        description: String = "",
    ) = AgentSkill(
        id = id,
        name = name,
        description = description,
        fingerprint = "fp-$id",
        engine = engine,
    )

    @Test
    fun `available engines keep known wire order and sort unknown engines alphabetically`() {
        val skills = listOf(
            skill("z", engine = "Zeta"),
            skill("g", engine = " Grok "),
            skill("c", engine = "codex"),
            skill("d", engine = "DSH"),
            skill("cl", engine = "claude"),
            skill("o", engine = "opencode"),
            skill("a", engine = "antigravity"),
            skill("b1", engine = "beta"),
            skill("b2", engine = "ALPHA"),
            skill("dup", engine = "dsh"),
            skill("none"),
            skill("blank", engine = "   "),
        )

        assertEquals(
            listOf("dsh", "claude", "codex", "opencode", "grok", "antigravity", "alpha", "beta", "zeta"),
            SkillPaletteFilter.availableEngines(skills),
        )
    }

    @Test
    fun `display name maps the six engines and capitalizes unknown names`() {
        assertEquals("DSH", SkillPaletteFilter.displayName("DSH"))
        assertEquals("Claude", SkillPaletteFilter.displayName(" claude "))
        assertEquals("Codex", SkillPaletteFilter.displayName("codex"))
        assertEquals("OpenCode", SkillPaletteFilter.displayName("opencode"))
        assertEquals("Grok", SkillPaletteFilter.displayName("GROK"))
        assertEquals("Antigravity", SkillPaletteFilter.displayName("antigravity"))
        assertEquals("Zeta", SkillPaletteFilter.displayName("  zeta "))
        assertEquals("", SkillPaletteFilter.displayName(null))
        assertEquals("", SkillPaletteFilter.displayName("  "))
    }

    @Test
    fun `filter combines engine selection with case-insensitive search and sorts by name then id`() {
        val skills = listOf(
            skill("b", name = "beta", engine = "Codex", description = "release review"),
            skill("a2", name = "alpha", engine = "CODEX", description = "design audit"),
            skill("a1", name = "alpha", engine = "codex", description = "release notes"),
            skill("d", name = "deploy", engine = "dsh", description = "release review"),
            skill("n", name = "nameless", engine = null, description = "release review"),
        )

        val all = SkillPaletteFilter.filterSkills(skills, query = "  RELEASE ", engine = null)
        assertEquals(listOf("a1", "b", "d", "n"), all.map { it.id })

        val codex = SkillPaletteFilter.filterSkills(skills, query = "", engine = " CoDeX ")
        assertEquals(listOf("a1", "a2", "b"), codex.map { it.id })

        val codexRelease = SkillPaletteFilter.filterSkills(skills, query = "release", engine = "codex")
        assertEquals(listOf("a1", "b"), codexRelease.map { it.id })

        val byId = SkillPaletteFilter.filterSkills(skills, query = "nameless", engine = null)
        assertEquals(listOf("n"), byId.map { it.id })

        val byDescription = SkillPaletteFilter.filterSkills(skills, query = "design", engine = "codex")
        assertEquals(listOf("a2"), byDescription.map { it.id })

        val byEngineText = SkillPaletteFilter.filterSkills(skills, query = "dsh", engine = null)
        assertEquals(listOf("d"), byEngineText.map { it.id })

        assertTrue(SkillPaletteFilter.filterSkills(skills, query = "missing", engine = null).isEmpty())
        assertTrue(SkillPaletteFilter.filterSkills(skills, query = "", engine = "unknown").isEmpty())
    }

    @Test
    fun `engine filter appears only when ready with at least two engines`() {
        val one = listOf(skill("a", engine = "codex"))
        val two = listOf(skill("a", engine = "codex"), skill("b", engine = "custom"))
        val none = listOf(skill("a", engine = "  "))

        assertFalse(SkillPaletteFilter.showsEngineFilter(ready = true, skills = one))
        assertTrue(SkillPaletteFilter.showsEngineFilter(ready = true, skills = two))
        assertFalse(SkillPaletteFilter.showsEngineFilter(ready = false, skills = two))
        assertFalse(SkillPaletteFilter.showsEngineFilter(ready = true, skills = none))
    }
}
