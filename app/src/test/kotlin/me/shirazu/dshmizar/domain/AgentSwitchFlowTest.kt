package me.shirazu.dshmizar.domain

import me.shirazu.dshmizar.AccountPhase
import me.shirazu.dshmizar.AccountUiState
import me.shirazu.dshmizar.Phase
import me.shirazu.dshmizar.UiState
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.PairedHost
import me.shirazu.mizar.kit.ServerMode
import me.shirazu.mizar.kit.ServerSelection
import me.shirazu.mizar.kit.SessionIndex
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.WorkspaceGroup
import me.shirazu.mizar.kit.WorkspaceRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure coverage for the Agent switch flow's state decisions: offline directories,
 * cross-engine cleanup, scope confirmation and the single-flight ticket that keeps
 * concurrent taps from opening two full-screen switches.
 */
class AgentSwitchFlowTest {

    private fun session(
        id: String,
        cwd: String? = "/work/api",
        running: Boolean = false,
    ) = SessionRow(
        sessionId = id,
        updatedAt = 1_700_000_000_000.0,
        running = running,
        blank = false,
        agentAvailable = true,
        cwd = cwd,
    )

    private fun workspace(path: String) = WorkspaceRow(workspaceId = "ws:$path", path = path, title = path)

    private val codexCli = AgentTarget(AgentEngine.CODEX, AgentSurface.CLI)
    private val openCode = AgentTarget(AgentEngine.OPENCODE)

    @Test
    fun `an offline target routes to its cached directory and never dials`() {
        for ((account, selfHosted) in listOf(true to false, false to false, false to true)) {
            val route = AgentSwitchPolicy.route(
                isOpenHost = true,
                isAccountHost = account,
                isSelfHosted = selfHosted,
                currentEngine = AgentEngine.DSH,
                targetEngine = AgentEngine.CODEX,
                targetAvailable = false,
            )
            assertEquals(AgentSwitchPolicy.Route.CACHED_DIRECTORY, route)
            assertFalse("offline target must not dial", AgentSwitchPolicy.dialsNetwork(route))
        }
        assertTrue(AgentSwitchPolicy.dialsNetwork(AgentSwitchPolicy.Route.ACCOUNT_RECONNECT))
        assertTrue(AgentSwitchPolicy.dialsNetwork(AgentSwitchPolicy.Route.STORED_RECONNECT))
        assertFalse(AgentSwitchPolicy.dialsNetwork(AgentSwitchPolicy.Route.SAME_ENGINE_SURFACE))
        assertFalse(AgentSwitchPolicy.dialsNetwork(AgentSwitchPolicy.Route.STORED_PREFERENCE))
    }

    @Test
    fun `many concurrent taps while a switch runs open only one ticket`() {
        val coordinator = AgentSwitchCoordinator()
        val started = mutableListOf<AgentSwitchCoordinator.Ticket>()
        for (target in AgentTarget.all) {
            coordinator.begin(target)?.let { started += it }
        }
        assertEquals(1, started.size)
        assertEquals(AgentTarget.all.first(), started.single().target)
        assertEquals(started.single(), coordinator.active)

        assertTrue(coordinator.finish(started.single()))
        val retry = coordinator.begin(openCode)
        assertNotNull(retry)
        assertTrue(retry!!.id > started.single().id)
        assertFalse(coordinator.finish(started.single()))
        assertTrue(coordinator.finish(retry))
    }

    @Test
    fun `a cached directory never relabels old-engine sessions as the new engine`() {
        val index = SessionIndex(
            hostId = "host-1",
            storageKey = "host-1",
            sessions = listOf(
                session("dsh:one"),
                session("codex:two", cwd = "/work/site"),
                session("legacy-no-prefix", cwd = "/work/api"),
            ),
            titles = mapOf(
                "dsh:one" to "DSH work",
                "codex:two" to "Codex work",
                "legacy-no-prefix" to "Legacy work",
            ),
            workspacePaths = listOf("/work/api", "/work/site"),
        )

        val codex = AgentSwitchPolicy.cachedDirectory(index, codexCli, targetScoped = false)
        assertTrue(codex.hasDirectory)
        assertEquals(listOf("codex:two"), codex.sessions.map { it.sessionId })
        assertEquals(mapOf("codex:two" to "Codex work"), codex.titles)
        assertEquals(listOf("/work/api", "/work/site"), codex.workspaces.map { it.path })

        val openCodeDir = AgentSwitchPolicy.cachedDirectory(index, openCode, targetScoped = false)
        assertFalse(openCodeDir.hasDirectory)
        assertTrue(openCodeDir.sessions.isEmpty())

        // DSH is the legacy default, so unprefixed rows belong to it.
        val dsh = AgentSwitchPolicy.cachedDirectory(index, AgentTarget(AgentEngine.DSH), targetScoped = false)
        assertTrue(dsh.hasDirectory)
        assertEquals(listOf("dsh:one", "legacy-no-prefix"), dsh.sessions.map { it.sessionId })
    }

    @Test
    fun `a target-scoped cache trusts its legacy unprefixed rows but still drops other engines`() {
        val scoped = SessionIndex(
            hostId = "host-1",
            storageKey = "host-1.agent.grok",
            sessions = listOf(session("unprefixed-grok"), session("codex:other")),
            titles = mapOf("unprefixed-grok" to "Grok work"),
            workspacePaths = listOf("/work/api"),
        )
        val grok = AgentSwitchPolicy.cachedDirectory(scoped, AgentTarget(AgentEngine.GROK), targetScoped = true)
        assertTrue(grok.hasDirectory)
        assertEquals(listOf("unprefixed-grok"), grok.sessions.map { it.sessionId })
        assertEquals(mapOf("unprefixed-grok" to "Grok work"), grok.titles)
        assertEquals("api", grok.workspaces.single().title)

        // A target-scoped index with zero rows is still an empty valid directory.
        val empty = AgentSwitchPolicy.cachedDirectory(
            scoped.copy(sessions = emptyList(), titles = emptyMap()),
            openCode,
            targetScoped = true,
        )
        assertTrue(empty.hasDirectory)
        assertTrue(empty.sessions.isEmpty())

        val missing = AgentSwitchPolicy.cachedDirectory(null, openCode, targetScoped = true)
        assertFalse(missing.hasDirectory)
    }

    @Test
    fun `clearing for an engine change drops every old-scope screen fact and keeps identity`() {
        val host = PairedHost(
            hostId = "host-1",
            hostName = "Studio",
            baseUrl = "https://relay.example/r/room/",
            deviceId = "phone-1",
            deviceToken = "token",
            serverScope = "server",
        )
        val server = ServerSelection(mode = ServerMode.SELF_HOSTED, origin = "https://relay.example")
        val account = AccountUiState(phase = AccountPhase.READY)
        val oldCatalog = AgentCatalog.from(
            served = listOf(
                HostAgent(AgentEngine.DSH, connected = true),
                HostAgent(AgentEngine.CODEX, connected = true),
                HostAgent(AgentEngine.OPENCODE, connected = true),
            ),
            engineWire = "dsh",
        )
        val state = UiState(
            phase = Phase.READY,
            host = host,
            hosts = listOf(host),
            sessions = listOf(session("dsh:one")),
            titles = mapOf("dsh:one" to "Old title"),
            workspacePaths = setOf("/work/api"),
            workspaces = listOf(workspace("/work/api")),
            groups = listOf(WorkspaceGroup("/work/api", "api", listOf(session("dsh:one")))),
            selectedSessionId = "dsh:one",
            conversation = listOf(
                ConversationItem.Message(id = "m1", role = ConversationItem.Role.USER, text = "hi", atMillis = 1L),
            ),
            pending = me.shirazu.mizar.kit.PendingInteractions(),
            narrative = me.shirazu.mizar.kit.NarrativeState(sessionId = "dsh:one"),
            agentCatalog = oldCatalog,
            account = account,
            serverSelection = server,
            hapticsEnabled = false,
            quietHours = true,
        )

        val cleared = AgentSwitchPolicy.clearedForEngineChange(state, codexCli)

        assertTrue(cleared.sessions.isEmpty())
        assertTrue(cleared.titles.isEmpty())
        assertTrue(cleared.workspacePaths.isEmpty())
        assertTrue(cleared.workspaces.isEmpty())
        assertTrue(cleared.groups.isEmpty())
        assertNull(cleared.selectedSessionId)
        assertTrue(cleared.conversation.isEmpty())
        assertTrue(cleared.turns.isEmpty())
        assertTrue(cleared.attachments.isEmpty())
        assertNull(cleared.narrative)
        assertNull(cleared.liveTurn)
        assertNull(cleared.pending)
        assertEquals(codexCli, cleared.agentCatalog.current)
        assertEquals(oldCatalog.served, cleared.agentCatalog.served)
        // Identity and preferences survive the scope cleanup.
        assertEquals(host, cleared.host)
        assertEquals(listOf(host), cleared.hosts)
        assertEquals(account, cleared.account)
        assertEquals(server, cleared.serverSelection)
        assertFalse(cleared.hapticsEnabled)
        assertTrue(cleared.quietHours)
    }

    @Test
    fun `only a contradictory target scope is rejected`() {
        for (expected in AgentEngine.entries) {
            for (reported in AgentEngine.entries) {
                val verdict = AgentSwitchPolicy.confirmation(expected, reported.wireName)
                assertEquals(
                    if (expected == reported) {
                        AgentSwitchPolicy.Confirmation.MATCHES
                    } else {
                        AgentSwitchPolicy.Confirmation.MISMATCH
                    },
                    verdict,
                )
                assertEquals(
                    expected == reported,
                    AgentSwitchPolicy.accepts(verdict),
                )
            }
            assertTrue(
                AgentSwitchPolicy.accepts(
                    AgentSwitchPolicy.confirmation(expected, reported = null),
                ),
            )
            assertFalse(
                AgentSwitchPolicy.accepts(
                    AgentSwitchPolicy.confirmation(expected, reported = "unknown-engine"),
                ),
            )
        }
    }

    @Test
    fun `a failed switch after scope change restores the origin and retries once`() {
        val origin = AgentSwitchPolicy.Origin(
            hostId = "host-1",
            target = codexCli,
            phase = Phase.READY,
            wasConnected = true,
        )
        val recovery = AgentSwitchPolicy.recovery(origin, scopeChanged = true, connectedNow = false)
        assertEquals(codexCli, recovery.target)
        assertTrue(recovery.restoreHost)
        assertTrue(recovery.loadCachedDirectory)
        assertEquals(Phase.READY, recovery.phase)
        assertTrue(recovery.retryOriginalConnection)
        assertTrue(
            AgentSwitchPolicy.shouldRetryOriginalConnection(
                originalWasConnected = true,
                connectedNow = false,
                attemptsUsed = 0,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldRetryOriginalConnection(
                originalWasConnected = true,
                connectedNow = false,
                attemptsUsed = AgentSwitchPolicy.RECOVERY_ATTEMPTS,
            ),
        )
        assertEquals(Phase.READY, AgentSwitchPolicy.recoveredOfflinePhase(hasCachedDirectory = true))
        assertNull(AgentSwitchPolicy.recoveredOfflinePhase(hasCachedDirectory = false))
    }
}
