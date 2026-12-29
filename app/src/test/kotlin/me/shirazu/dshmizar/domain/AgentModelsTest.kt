package me.shirazu.dshmizar.domain

import me.shirazu.mizar.kit.HostEngine
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.WorkspaceGroup
import me.shirazu.mizar.kit.WorkspaceRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The agent picker's model and the two filters that keep a scoped connection's
 * screens honest.
 *
 * The important cases are the two that were reported as bugs on iOS: a list from
 * one agent showing another agent's folders, and a session whose id happens to
 * contain a colon being read as an extra agent and hidden from every list. The
 * picker now spans six engines and seven destinations, and an unknown future
 * engine must still be ignored rather than break the picker.
 */
class AgentModelsTest {

    private fun session(id: String, cwd: String? = "/work/a") = SessionRow(
        sessionId = id,
        updatedAt = 0.0,
        running = false,
        blank = false,
        agentAvailable = true,
        cwd = cwd,
    )

    private fun workspace(id: String, path: String = "/work/a") =
        WorkspaceRow(workspaceId = id, path = path, title = path)

    @Test
    fun `wire names are the six engines and nothing else`() {
        assertEquals(AgentEngine.DSH, AgentEngine.fromWire("dsh"))
        assertEquals(AgentEngine.CLAUDE, AgentEngine.fromWire("claude"))
        assertEquals(AgentEngine.CODEX, AgentEngine.fromWire("codex"))
        assertEquals(AgentEngine.OPENCODE, AgentEngine.fromWire("opencode"))
        assertEquals(AgentEngine.GROK, AgentEngine.fromWire("grok"))
        assertEquals(AgentEngine.ANTIGRAVITY, AgentEngine.fromWire("antigravity"))
        assertEquals(AgentEngine.DSH, AgentEngine.fromWire(" dsh "))
        assertEquals(AgentEngine.ANTIGRAVITY, AgentEngine.fromWire(" antigravity "))
        assertNull(AgentEngine.fromWire("build"))
        assertNull(AgentEngine.fromWire("future-agent"))
        assertNull(AgentEngine.fromWire(null))
        assertNull(AgentEngine.fromWire(""))
        assertEquals(
            linkedSetOf("dsh", "claude", "codex", "opencode", "grok", "antigravity"),
            AgentEngine.knownWireNames,
        )
    }

    @Test
    fun `only Codex splits into GUI and CLI surfaces`() {
        assertFalse(AgentEngine.CLAUDE.hasSurfaces)
        assertTrue(AgentEngine.CODEX.hasSurfaces)
        assertFalse(AgentEngine.DSH.hasSurfaces)
        assertFalse(AgentEngine.OPENCODE.hasSurfaces)
        assertFalse(AgentEngine.GROK.hasSurfaces)
        assertFalse(AgentEngine.ANTIGRAVITY.hasSurfaces)
        assertEquals("Claude Code", AgentEngine.CLAUDE.productName)
        assertEquals("Claude", AgentEngine.CLAUDE.shortTitle)
        assertEquals("Antigravity", AgentEngine.ANTIGRAVITY.productName)
        assertEquals("AGY", AgentEngine.ANTIGRAVITY.shortTitle)
        assertEquals("OpenCode", AgentEngine.OPENCODE.productName)
        assertEquals("Grok", AgentEngine.GROK.productName)
        assertEquals("opencode", AgentEngine.OPENCODE.wireName)
        assertEquals("grok", AgentEngine.GROK.wireName)
        assertEquals("antigravity", AgentEngine.ANTIGRAVITY.wireName)
    }

    @Test
    fun `the seven destinations keep their ids, names and order`() {
        assertEquals(
            listOf(
                "dsh",
                "claude",
                "codex-gui",
                "codex-cli",
                "opencode",
                "grok",
                "antigravity",
            ),
            AgentTarget.all.map { it.id },
        )
        assertEquals(
            listOf(
                "DSH",
                "Claude Code",
                "Codex GUI",
                "Codex CLI",
                "OpenCode",
                "Grok",
                "Antigravity",
            ),
            AgentTarget.all.map { it.title },
        )
        assertEquals(
            listOf(
                "DSH",
                "Claude",
                "Codex GUI",
                "Codex CLI",
                "OpenCode",
                "Grok",
                "AGY",
            ),
            AgentTarget.all.map { it.shortTitle },
        )
        assertEquals(
            listOf(
                AgentEngine.DSH,
                AgentEngine.CLAUDE,
                AgentEngine.OPENCODE,
                AgentEngine.GROK,
                AgentEngine.ANTIGRAVITY,
            ),
            AgentTarget.all.filter { it.surface == null }.map { it.engine },
        )
        assertEquals(7, AgentTarget.all.size)
        assertFalse(AgentTarget.all[0].isExperimental)
        assertTrue(AgentTarget.all[1].isExperimental)
        assertEquals(6, AgentTarget.all.count { it.isExperimental })
        assertTrue(AgentTarget.all.last().isExperimental)
    }

    @Test
    fun `a connection with no scope reads as DSH, and new engines never invent a surface`() {
        assertEquals(AgentTarget(AgentEngine.DSH), AgentTarget.forConnection(null))
        assertEquals(
            AgentTarget(AgentEngine.CLAUDE),
            AgentTarget.forConnection(AgentEngine.CLAUDE, null),
        )
        assertEquals(
            AgentTarget(AgentEngine.CLAUDE),
            AgentTarget.forConnection(AgentEngine.CLAUDE, AgentSurface.GUI),
        )
        assertEquals(
            AgentTarget(AgentEngine.CODEX, AgentSurface.GUI),
            AgentTarget.forConnection(AgentEngine.CODEX, AgentSurface.GUI),
        )
        assertEquals(
            AgentTarget(AgentEngine.OPENCODE),
            AgentTarget.forConnection(AgentEngine.OPENCODE, AgentSurface.GUI),
        )
        assertEquals(
            AgentTarget(AgentEngine.GROK),
            AgentTarget.forConnection(AgentEngine.GROK, AgentSurface.CLI),
        )
        assertEquals(
            AgentTarget(AgentEngine.ANTIGRAVITY),
            AgentTarget.forConnection(AgentEngine.ANTIGRAVITY, AgentSurface.GUI),
        )
        assertEquals(
            AgentTarget(AgentEngine.OPENCODE),
            AgentTarget.forConnection(AgentEngine.OPENCODE, null),
        )
    }

    @Test
    fun `the picker is offered only when the computer serves more than one agent`() {
        assertTrue(SampleAgents.threeAgents().showsPicker)
        assertFalse(SampleAgents.singleAgent().showsPicker)
        assertFalse(AgentCatalog().showsPicker)
    }

    @Test
    fun `availability reads the host's own connected flag`() {
        val catalog = SampleAgents.threeAgents()
        val dsh = AgentTarget(AgentEngine.DSH)
        val codex = AgentTarget(AgentEngine.CODEX, AgentSurface.CLI)
        assertTrue(catalog.isAvailable(dsh))
        assertFalse(catalog.isAvailable(codex))
        // The host never said anything: an old host, and "cannot say" draws as
        // available rather than as offline.
        assertTrue(AgentCatalog().isAvailable(codex))
        // The host fronts DSH only: Claude and the new engines are not on offer.
        assertFalse(SampleAgents.singleAgent().isAvailable(AgentTarget(AgentEngine.CLAUDE)))
        assertFalse(SampleAgents.singleAgent().isAvailable(AgentTarget(AgentEngine.OPENCODE)))
        assertFalse(SampleAgents.singleAgent().isAvailable(AgentTarget(AgentEngine.GROK)))
        assertFalse(SampleAgents.singleAgent().isAvailable(AgentTarget(AgentEngine.ANTIGRAVITY)))
    }

    @Test
    fun `the current destination is ticked, and only it`() {
        val catalog = AgentCatalog(
            served = SampleAgents.threeAgents().served,
            current = AgentTarget(AgentEngine.CLAUDE),
        )
        val options = catalog.options()
        assertEquals(7, options.size)
        assertEquals(listOf("claude"), options.filter { it.current }.map { it.target.id })
    }

    @Test
    fun `the catalogue is built from the host's answer`() {
        val catalog = AgentCatalog.from(
            served = listOf(
                HostAgent(AgentEngine.DSH, connected = true),
                HostAgent(AgentEngine.CLAUDE, connected = true),
            ),
            engineWire = "claude",
            surfaceWire = "gui",
        )
        assertEquals(AgentTarget(AgentEngine.CLAUDE), catalog.current)
        assertTrue(catalog.showsPicker)
        assertFalse(catalog.isAvailable(AgentTarget(AgentEngine.CODEX, AgentSurface.CLI)))
        assertFalse(catalog.isAvailable(AgentTarget(AgentEngine.OPENCODE)))
    }

    @Test
    fun `six engines are parsed from host info and unknown engines are ignored`() {
        val catalog = AgentCatalog.fromHostEngines(
            engines = listOf(
                HostEngine(id = "dsh", label = "DSH", connected = true),
                HostEngine(id = "claude", label = "Claude Code", connected = true),
                HostEngine(id = "codex", label = "Codex", connected = true),
                HostEngine(id = "opencode", label = "OpenCode", connected = true),
                HostEngine(id = "grok", label = "Grok", connected = false, detail = "not installed"),
                HostEngine(id = "antigravity", label = "Antigravity", connected = true),
                HostEngine(id = "future-agent", label = "Future", connected = true),
            ),
            engineWire = "opencode",
            surfaceWire = "gui",
        )
        assertEquals(
            listOf(
                AgentEngine.DSH,
                AgentEngine.CLAUDE,
                AgentEngine.CODEX,
                AgentEngine.OPENCODE,
                AgentEngine.GROK,
                AgentEngine.ANTIGRAVITY,
            ),
            catalog.served.map { it.engine },
        )
        assertTrue(catalog.showsPicker)
        // OpenCode has no surface split: a stored GUI surface must not stick to it.
        assertEquals(AgentTarget(AgentEngine.OPENCODE), catalog.current)
        val options = catalog.options()
        assertEquals(7, options.size)
        assertEquals(listOf("opencode"), options.filter { it.current }.map { it.target.id })
        assertTrue(catalog.isAvailable(AgentTarget(AgentEngine.OPENCODE)))
        assertTrue(catalog.isAvailable(AgentTarget(AgentEngine.ANTIGRAVITY)))
        val grok = options.first { it.target.engine == AgentEngine.GROK }
        assertFalse(grok.available)
        assertEquals("not installed", grok.host?.detail)
        assertTrue(options.none { it.target.engine.wireName == "future-agent" })
    }

    @Test
    fun `parser drops unknown ids and keeps only valid rows`() {
        val parsed = AgentCatalog.parseHostEngines(
            listOf(
                HostEngine(id = "future", label = "Future", connected = true),
                HostEngine(id = "grok", label = "", connected = true),
                HostEngine(id = "opencode", label = "OpenCode", connected = false, detail = "not configured"),
            ),
        )
        assertEquals(listOf(AgentEngine.GROK, AgentEngine.OPENCODE), parsed.map { it.engine })
        assertNull(parsed.first().label)
        assertEquals(false, parsed.last().connected)
        assertEquals("not configured", parsed.last().detail)
        assertTrue(AgentCatalog.parseHostEngines(listOf(HostEngine(id = "unknown"))).isEmpty())
    }

    @Test
    fun `unknown engine or surface wire falls back safely`() {
        val catalog = AgentCatalog.from(
            served = listOf(HostAgent(AgentEngine.GROK, connected = true)),
            engineWire = "future-agent",
            surfaceWire = "future-surface",
        )
        // An unknown bound engine reads as the unscoped DSH fallback and an unknown
        // surface falls back to CLI, the same shape an old connection always had.
        assertEquals(AgentTarget(AgentEngine.DSH), catalog.current)
        assertEquals(AgentTarget(AgentEngine.CLAUDE), AgentTarget.forConnection(AgentEngine.CLAUDE, null))
        assertTrue(catalog.isAvailable(AgentTarget(AgentEngine.GROK)))
        assertFalse(catalog.isAvailable(AgentTarget(AgentEngine.CODEX, AgentSurface.CLI)))
        assertEquals(7, catalog.options().size)
    }

    @Test
    fun `a session id names its agent only when the prefix is one of the six`() {
        assertEquals(AgentEngine.DSH, AgentScoping.namedEngine("dsh:session-1"))
        assertEquals(AgentEngine.CLAUDE, AgentScoping.namedEngine("claude:abc-123"))
        assertEquals(AgentEngine.OPENCODE, AgentScoping.namedEngine("opencode:abc-123"))
        assertEquals(AgentEngine.GROK, AgentScoping.namedEngine("grok:abc-123"))
        assertEquals(AgentEngine.ANTIGRAVITY, AgentScoping.namedEngine("antigravity:abc-123"))
        assertNull(AgentScoping.namedEngine("session-1"))
        // Not an agent: a session whose own id contains a colon must not be hidden.
        assertNull(AgentScoping.namedEngine("build:steps"))
        assertNull(AgentScoping.namedEngine("future:session-1"))
        assertNull(AgentScoping.namedEngine("dsh:"))
        assertNull(AgentScoping.namedEngine(":session"))
    }

    @Test
    fun `a workspace row names its agent by field first, then by prefix`() {
        assertEquals(AgentEngine.CLAUDE, AgentScoping.namedEngine("dsh:ws-1", engine = "claude"))
        assertEquals(AgentEngine.DSH, AgentScoping.namedEngine("dsh:ws-1"))
        assertEquals(AgentEngine.GROK, AgentScoping.namedEngine("grok:ws-1"))
        assertEquals(AgentEngine.OPENCODE, AgentScoping.namedEngine("dsh:ws-1", engine = "opencode"))
        assertNull(AgentScoping.namedEngine("ws-1"))
    }

    @Test
    fun `scoped sessions keep the rows that name no agent`() {
        val rows = listOf(
            session("dsh:1"),
            session("claude:2"),
            session("opencode:3"),
            session("grok:4"),
            session("antigravity:5"),
            session("bare-6"),
        )
        assertEquals(
            listOf("opencode:3", "bare-6"),
            AgentScoping.sessions(rows, AgentEngine.OPENCODE).map { it.sessionId },
        )
        assertEquals(
            listOf("grok:4", "bare-6"),
            AgentScoping.sessions(rows, AgentEngine.GROK).map { it.sessionId },
        )
        assertEquals(rows, AgentScoping.sessions(rows, null))
    }

    @Test
    fun `scoped workspaces keep the rows that name no agent`() {
        val rows = listOf(
            workspace("dsh:ws-1"),
            workspace("codex:ws-2"),
            workspace("antigravity:ws-6"),
            workspace("ws-3"),
        )
        assertEquals(
            listOf("antigravity:ws-6", "ws-3"),
            AgentScoping.workspaces(rows, AgentEngine.ANTIGRAVITY).map { it.workspaceId },
        )
    }

    @Test
    fun `a group that belonged entirely to another agent is dropped, a mixed one is trimmed`() {
        val groups = listOf(
            WorkspaceGroup("/work/dsh", "dsh", listOf(session("dsh:1"))),
            WorkspaceGroup("/work/codex", "codex", listOf(session("codex:1"))),
            WorkspaceGroup("/work/both", "both", listOf(session("dsh:2"), session("codex:2"))),
        )
        val scoped = AgentScoping.groups(groups, AgentEngine.DSH)
        assertEquals(listOf("/work/dsh", "/work/both"), scoped.map { it.path })
        assertEquals(listOf("dsh:2"), scoped.last().sessions.map { it.sessionId })
        assertEquals(groups, AgentScoping.groups(groups, null))
    }
}
