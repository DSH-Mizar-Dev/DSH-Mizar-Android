package me.shirazu.dshmizar.domain

import me.shirazu.dshmizar.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Agent switch's single-flight ticket and its pure route, scope-confirmation
 * and failure/recovery decisions.
 *
 * Mirrors iOS `AgentSwitchCoordinatorTests`, plus the six-engine/seven-target and
 * offline fallback cases the Android picker depends on.
 */
class AgentSwitchPolicyTest {

    private val dsh = AgentTarget(AgentEngine.DSH)
    private val codexGui = AgentTarget(AgentEngine.CODEX, AgentSurface.GUI)
    private val codexCli = AgentTarget(AgentEngine.CODEX, AgentSurface.CLI)
    private val openCode = AgentTarget(AgentEngine.OPENCODE)
    private val grok = AgentTarget(AgentEngine.GROK)
    private val antigravity = AgentTarget(AgentEngine.ANTIGRAVITY)

    @Test
    fun `duplicate switch is rejected and an old ticket cannot finish the new one`() {
        val coordinator = AgentSwitchCoordinator()
        val first = coordinator.begin(codexGui)
        assertNotNull(first)
        assertTrue(coordinator.isCurrent(first!!))
        assertEquals(codexGui, first.target)

        assertNull(coordinator.begin(dsh))
        assertTrue(coordinator.finish(first))
        assertFalse(coordinator.finish(first))
        assertNull(coordinator.active)

        val second = coordinator.begin(codexGui)
        assertNotNull(second)
        assertTrue(second!!.id > first.id)
        assertFalse(coordinator.isCurrent(first))
        assertFalse(coordinator.finish(first))
        assertTrue(coordinator.isCurrent(second))
    }

    @Test
    fun `retry starts only after the previous ticket finished`() {
        val coordinator = AgentSwitchCoordinator()
        val target = AgentTarget(AgentEngine.CLAUDE)
        val first = coordinator.begin(target)!!
        assertNull(coordinator.begin(target))
        assertTrue(coordinator.finish(first))

        val retry = coordinator.begin(target)
        assertNotNull(retry)
        assertTrue(retry!!.id > first.id)
        assertTrue(coordinator.isCurrent(retry))
    }

    @Test
    fun `single flight accepts all six engines and seven destinations`() {
        for (target in AgentTarget.all) {
            val coordinator = AgentSwitchCoordinator()
            val ticket = coordinator.begin(target)
            assertNotNull("expected to start $target", ticket)
            assertEquals(target, coordinator.active?.target)
            assertTrue(coordinator.finish(ticket!!))
        }
        assertEquals(7, AgentTarget.all.toSet().size)
    }

    @Test
    fun `online OpenCode uses local history only when DSH is known offline`() {
        fun route(available: Boolean?, account: Boolean = true): AgentSwitchPolicy.Route =
            AgentSwitchPolicy.route(
                isOpenHost = true,
                isAccountHost = account,
                isSelfHosted = !account,
                currentEngine = AgentEngine.OPENCODE,
                targetEngine = AgentEngine.DSH,
                targetAvailable = available,
            )

        assertEquals(AgentSwitchPolicy.Route.CACHED_DIRECTORY, route(false))
        assertEquals(AgentSwitchPolicy.Route.CACHED_DIRECTORY, route(false, account = false))
        assertEquals(AgentSwitchPolicy.Route.ACCOUNT_RECONNECT, route(true))
        assertEquals(AgentSwitchPolicy.Route.ACCOUNT_RECONNECT, route(null))
        assertEquals(AgentSwitchPolicy.Route.STORED_RECONNECT, route(null, account = false))
    }

    @Test
    fun `an offline target opens the cached directory on both account and stored computers`() {
        for ((account, selfHosted) in listOf(true to false, false to false, false to true)) {
            for ((current, target) in listOf(
                AgentEngine.DSH to AgentEngine.OPENCODE,
                AgentEngine.OPENCODE to AgentEngine.GROK,
                AgentEngine.GROK to AgentEngine.ANTIGRAVITY,
                AgentEngine.ANTIGRAVITY to AgentEngine.CODEX,
            )) {
                assertEquals(
                    "account=$account selfHosted=$selfHosted $current->$target",
                    AgentSwitchPolicy.Route.CACHED_DIRECTORY,
                    AgentSwitchPolicy.route(
                        isOpenHost = true,
                        isAccountHost = account,
                        isSelfHosted = selfHosted,
                        currentEngine = current,
                        targetEngine = target,
                        targetAvailable = false,
                    ),
                )
            }
        }
    }

    @Test
    fun `a row that is not the open computer only stores the preference`() {
        for (current in listOf(null, AgentEngine.DSH, AgentEngine.OPENCODE)) {
            assertEquals(
                AgentSwitchPolicy.Route.STORED_PREFERENCE,
                AgentSwitchPolicy.route(
                    isOpenHost = false,
                    isAccountHost = true,
                    isSelfHosted = false,
                    currentEngine = current,
                    targetEngine = AgentEngine.GROK,
                    targetAvailable = false,
                ),
            )
        }
    }

    @Test
    fun `account route never falls through when the directory has no row yet`() {
        assertTrue(
            AgentSwitchPolicy.isAccountPairing(
                isSelfHosted = false,
                deviceId = "account-device",
                hostId = "account-device",
                usesAccountRelay = true,
            ),
        )
        assertEquals(
            AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
            AgentSwitchPolicy.route(
                isOpenHost = true,
                isAccountHost = true,
                isSelfHosted = false,
                currentEngine = AgentEngine.DSH,
                targetEngine = AgentEngine.CODEX,
            ),
        )
    }

    @Test
    fun `account pairing requires an account relay and matching device id`() {
        assertFalse(
            AgentSwitchPolicy.isAccountPairing(
                isSelfHosted = false,
                deviceId = "manual-host",
                hostId = "canonical-host",
                usesAccountRelay = true,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.isAccountPairing(
                isSelfHosted = true,
                deviceId = "account-device",
                hostId = "account-device",
                usesAccountRelay = true,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.isAccountPairing(
                isSelfHosted = false,
                deviceId = "account-device",
                hostId = "account-device",
                usesAccountRelay = false,
            ),
        )
    }

    @Test
    fun `same engine surface shares the socket`() {
        for (engine in listOf(AgentEngine.CLAUDE, AgentEngine.CODEX, AgentEngine.OPENCODE, AgentEngine.GROK, AgentEngine.ANTIGRAVITY)) {
            assertEquals(
                "$engine",
                AgentSwitchPolicy.Route.SAME_ENGINE_SURFACE,
                AgentSwitchPolicy.route(
                    isOpenHost = true,
                    isAccountHost = true,
                    isSelfHosted = false,
                    currentEngine = engine,
                    targetEngine = engine,
                    targetAvailable = false,
                ),
            )
        }
        // Codex CLI -> GUI is the same check.
        assertEquals(
            AgentSwitchPolicy.Route.SAME_ENGINE_SURFACE,
            AgentSwitchPolicy.route(
                isOpenHost = true,
                isAccountHost = false,
                isSelfHosted = true,
                currentEngine = codexCli.engine,
                targetEngine = codexGui.engine,
                targetAvailable = true,
            ),
        )
    }

    @Test
    fun `stored host still redials without an account roster`() {
        assertEquals(
            AgentSwitchPolicy.Route.STORED_RECONNECT,
            AgentSwitchPolicy.route(
                isOpenHost = true,
                isAccountHost = false,
                isSelfHosted = false,
                currentEngine = AgentEngine.DSH,
                targetEngine = AgentEngine.CLAUDE,
            ),
        )
        assertEquals(
            AgentSwitchPolicy.Route.STORED_RECONNECT,
            AgentSwitchPolicy.route(
                isOpenHost = true,
                isAccountHost = true,
                isSelfHosted = true,
                currentEngine = AgentEngine.OPENCODE,
                targetEngine = AgentEngine.ANTIGRAVITY,
                targetAvailable = true,
            ),
        )
    }

    @Test
    fun `host scope confirmation distinguishes match, legacy and mismatch`() {
        for (engine in AgentEngine.entries) {
            assertEquals(
                AgentSwitchPolicy.Confirmation.MATCHES,
                AgentSwitchPolicy.confirmation(expected = engine, reported = engine.wireName),
            )
            assertEquals(
                AgentSwitchPolicy.Confirmation.LEGACY_WITHOUT_SCOPE,
                AgentSwitchPolicy.confirmation(expected = engine, reported = null),
            )
        }
        assertEquals(
            AgentSwitchPolicy.Confirmation.MISMATCH,
            AgentSwitchPolicy.confirmation(expected = AgentEngine.CODEX, reported = "claude"),
        )
        assertEquals(
            AgentSwitchPolicy.Confirmation.MISMATCH,
            AgentSwitchPolicy.confirmation(expected = AgentEngine.GROK, reported = "opencode"),
        )
        assertEquals(
            AgentSwitchPolicy.Confirmation.MISMATCH,
            AgentSwitchPolicy.confirmation(expected = AgentEngine.CODEX, reported = "unexpected"),
        )
        assertEquals(
            AgentSwitchPolicy.Confirmation.MISMATCH,
            AgentSwitchPolicy.confirmation(expected = AgentEngine.CODEX, reported = ""),
        )
    }

    @Test
    fun `legacy host without scope is accepted and only a mismatch rejects`() {
        assertTrue(AgentSwitchPolicy.accepts(AgentSwitchPolicy.Confirmation.MATCHES))
        assertTrue(AgentSwitchPolicy.accepts(AgentSwitchPolicy.Confirmation.LEGACY_WITHOUT_SCOPE))
        assertFalse(AgentSwitchPolicy.accepts(AgentSwitchPolicy.Confirmation.MISMATCH))
    }

    @Test
    fun `offline fallback only applies to redial routes without a forced reload`() {
        assertTrue(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                isConnected = false,
            ),
        )
        assertTrue(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.STORED_RECONNECT,
                isConnected = false,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                isConnected = true,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                isConnected = false,
                forceReload = true,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                isConnected = false,
                returningToAccountEngine = true,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.SAME_ENGINE_SURFACE,
                isConnected = false,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldUseOfflineDirectory(
                route = AgentSwitchPolicy.Route.STORED_PREFERENCE,
                isConnected = false,
            ),
        )
    }

    @Test
    fun `returning to the account engine is recognised, other engines are not`() {
        assertTrue(
            AgentSwitchPolicy.isReturningToAccountEngine(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                browsingOfflineAgent = true,
                recordEngine = AgentEngine.OPENCODE,
                targetEngine = AgentEngine.OPENCODE,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.isReturningToAccountEngine(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                browsingOfflineAgent = false,
                recordEngine = AgentEngine.OPENCODE,
                targetEngine = AgentEngine.OPENCODE,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.isReturningToAccountEngine(
                route = AgentSwitchPolicy.Route.ACCOUNT_RECONNECT,
                browsingOfflineAgent = true,
                recordEngine = AgentEngine.OPENCODE,
                targetEngine = AgentEngine.DSH,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.isReturningToAccountEngine(
                route = AgentSwitchPolicy.Route.STORED_RECONNECT,
                browsingOfflineAgent = true,
                recordEngine = AgentEngine.OPENCODE,
                targetEngine = AgentEngine.OPENCODE,
            ),
        )
    }

    @Test
    fun `offline directory keeps a failed phase and otherwise lands ready`() {
        assertEquals(Phase.READY, AgentSwitchPolicy.offlineDirectoryPhase(Phase.LAUNCHING))
        assertEquals(Phase.READY, AgentSwitchPolicy.offlineDirectoryPhase(Phase.CONNECTING))
        assertEquals(Phase.READY, AgentSwitchPolicy.offlineDirectoryPhase(Phase.READY))
        assertEquals(Phase.FAILED, AgentSwitchPolicy.offlineDirectoryPhase(Phase.FAILED))
    }

    @Test
    fun `only Codex carries a surface and surface filtering follows source`() {
        assertNull(AgentSwitchPolicy.storedSurface(AgentEngine.CLAUDE, AgentSurface.GUI))
        assertNull(AgentSwitchPolicy.storedSurface(AgentEngine.CLAUDE, AgentSurface.CLI))
        assertEquals(AgentSurface.CLI, AgentSwitchPolicy.storedSurface(AgentEngine.CODEX, AgentSurface.CLI))
        assertNull(AgentSwitchPolicy.storedSurface(AgentEngine.OPENCODE, AgentSurface.GUI))
        assertNull(AgentSwitchPolicy.storedSurface(AgentEngine.GROK, AgentSurface.CLI))
        assertNull(AgentSwitchPolicy.storedSurface(AgentEngine.ANTIGRAVITY, AgentSurface.GUI))
        assertNull(AgentSwitchPolicy.storedSurface(AgentEngine.DSH, AgentSurface.CLI))

        // An invented surface on a data class is stripped before it is trusted.
        assertEquals(openCode, AgentSwitchPolicy.normalized(openCode.copy(surface = AgentSurface.GUI)))
        assertEquals(
            AgentTarget(AgentEngine.CLAUDE),
            AgentSwitchPolicy.normalized(AgentTarget(AgentEngine.CLAUDE, AgentSurface.GUI)),
        )
        assertEquals(grok, AgentSwitchPolicy.normalized(grok.copy(surface = AgentSurface.CLI)))
        assertEquals(antigravity, AgentSwitchPolicy.normalized(antigravity.copy(surface = AgentSurface.GUI)))
        assertEquals(codexGui, AgentSwitchPolicy.normalized(codexGui))

        assertTrue(AgentSwitchPolicy.surfaceMatches(AgentEngine.CODEX, AgentSurface.GUI, "codex_desktop"))
        assertFalse(AgentSwitchPolicy.surfaceMatches(AgentEngine.CODEX, AgentSurface.GUI, null))
        assertFalse(AgentSwitchPolicy.surfaceMatches(AgentEngine.CODEX, AgentSurface.CLI, "codex_desktop"))
        assertTrue(AgentSwitchPolicy.surfaceMatches(AgentEngine.CODEX, AgentSurface.CLI, null))
        // Claude Code is unified: a legacy surface never filters its rows.
        assertTrue(AgentSwitchPolicy.surfaceMatches(AgentEngine.CLAUDE, AgentSurface.GUI, "claude_desktop"))
        assertTrue(AgentSwitchPolicy.surfaceMatches(AgentEngine.CLAUDE, AgentSurface.CLI, null))
        // Engines without surfaces and unfiltered rows keep every session.
        assertTrue(AgentSwitchPolicy.surfaceMatches(AgentEngine.OPENCODE, null, "opencode_desktop"))
        assertTrue(AgentSwitchPolicy.surfaceMatches(AgentEngine.GROK, AgentSurface.GUI, null))
    }

    @Test
    fun `failed switch restores host engine surface phase and retries original connection once`() {
        val origin = AgentSwitchPolicy.Origin(
            hostId = "host-1",
            target = AgentTarget(AgentEngine.OPENCODE, AgentSurface.GUI),
            phase = Phase.READY,
            wasConnected = true,
        )
        val recovery = AgentSwitchPolicy.recovery(
            origin = origin,
            scopeChanged = true,
            connectedNow = false,
        )
        assertEquals(openCode, recovery.target)
        assertTrue(recovery.restoreHost)
        assertEquals(Phase.READY, recovery.phase)
        assertTrue(recovery.loadCachedDirectory)
        assertTrue(recovery.retryOriginalConnection)

        // The one bounded retry is spent after the first attempt.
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
                attemptsUsed = 1,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldRetryOriginalConnection(
                originalWasConnected = false,
                connectedNow = false,
                attemptsUsed = 0,
            ),
        )
        assertFalse(
            AgentSwitchPolicy.shouldRetryOriginalConnection(
                originalWasConnected = true,
                connectedNow = true,
                attemptsUsed = 0,
            ),
        )
    }

    @Test
    fun `failed switch without a scope change keeps the host and only restores phase`() {
        val origin = AgentSwitchPolicy.Origin(
            hostId = "host-1",
            target = codexCli,
            phase = Phase.READY,
            wasConnected = true,
        )
        val recovery = AgentSwitchPolicy.recovery(
            origin = origin,
            scopeChanged = false,
            connectedNow = true,
        )
        assertFalse(recovery.restoreHost)
        assertEquals(codexCli, recovery.target)
        assertEquals(Phase.READY, recovery.phase)
        assertFalse(recovery.loadCachedDirectory)
        assertFalse(recovery.retryOriginalConnection)

        // Offline after a failure with no scope change still reloads the original
        // cached directory, but a computer that was offline before gets no retry.
        val offlineOrigin = origin.copy(wasConnected = false)
        val offlineRecovery = AgentSwitchPolicy.recovery(
            origin = offlineOrigin,
            scopeChanged = false,
            connectedNow = false,
        )
        assertTrue(offlineRecovery.loadCachedDirectory)
        assertFalse(offlineRecovery.retryOriginalConnection)
        assertNull(AgentSwitchPolicy.recoveredOfflinePhase(hasCachedDirectory = false))
        assertEquals(Phase.READY, AgentSwitchPolicy.recoveredOfflinePhase(hasCachedDirectory = true))
    }

    @Test
    fun `a failed target selection rolls back to the original destination`() {
        val original = codexGui
        val attempted = antigravity
        assertNotEquals(original, attempted)
        val coordinator = AgentSwitchCoordinator()
        val ticket = coordinator.begin(attempted)!!
        assertEquals(attempted, ticket.target)

        // Failure: the ticket finishes, and the origin snapshot decides the restore.
        assertTrue(coordinator.finish(ticket))
        val recovery = AgentSwitchPolicy.recovery(
            origin = AgentSwitchPolicy.Origin("host-1", original, Phase.READY, wasConnected = true),
            scopeChanged = true,
            connectedNow = false,
        )
        assertEquals(original, recovery.target)
        assertTrue(recovery.retryOriginalConnection)
    }
}
