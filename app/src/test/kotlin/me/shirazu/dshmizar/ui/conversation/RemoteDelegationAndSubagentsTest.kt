package me.shirazu.dshmizar.ui.conversation

import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.DelegationTarget
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.RemoteDelegationPortal
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.TurnNarrativeSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteDelegationAndSubagentsTest {

    private fun provenance(
        delegationId: String = "d1",
        route: String = "local",
        callerHostId: String = "",
        callerHostName: String = "studio",
        callerEngine: String = "dsh",
        callerSessionId: String = "caller-session-id",
        callerTitle: String? = "Caller task",
        promptPreview: String? = "Do the thing",
    ) = DelegationProvenance(
        delegationId = delegationId,
        route = route,
        callerHostId = callerHostId,
        callerHostName = callerHostName,
        callerEngine = callerEngine,
        callerSessionId = callerSessionId,
        callerTitle = callerTitle,
        promptPreview = promptPreview,
    )

    private fun target(
        sessionId: String,
        delegationId: String = "d-$sessionId",
        route: String = "local",
        hostId: String? = null,
        hostName: String = "",
        engine: String = "dsh",
        archived: Boolean = false,
    ) = DelegationTarget(
        delegationId = delegationId,
        route = route,
        targetHostId = hostId,
        targetHostName = hostName,
        targetEngine = engine,
        targetSessionId = sessionId,
        archived = archived,
    )

    private fun row(
        id: String,
        running: Boolean = false,
        origin: String? = "subagent",
        updatedAt: Double = 1.0,
        cwd: String? = "/work/project",
    ) = SessionRow(
        sessionId = id,
        updatedAt = updatedAt,
        running = running,
        blank = false,
        agentAvailable = true,
        cwd = cwd,
        origin = origin,
    )

    private fun action(
        id: String,
        delegation: DelegationTarget? = null,
        children: List<NarrativeAction> = emptyList(),
    ) = NarrativeAction(
        id = id,
        kind = NarrativeActionKind.SUBAGENT,
        status = NarrativeActionStatus.RUNNING,
        presentText = "",
        pastText = "",
        delegation = delegation,
        children = children,
    )

    @Test
    fun presentationMapsDockStateForProvenance() {
        val p = provenance()
        assertEquals(
            RemoteDelegationPresentation.ORB,
            remoteDelegationPresentation(SessionStatusDockState(sessionId = "s1"), p),
        )
        val peek = SessionStatusDockReducer.reduce(
            SessionStatusDockState(sessionId = "s1"),
            SessionStatusDockAction.Peek(SessionStatusCardKind.REMOTE_DELEGATION),
        )
        assertEquals(RemoteDelegationPresentation.PEEK, remoteDelegationPresentation(peek, p))

        val expanded = SessionStatusDockReducer.reduce(
            peek,
            SessionStatusDockAction.Expand(SessionStatusCardKind.REMOTE_DELEGATION),
        )
        assertEquals(RemoteDelegationPresentation.DETAIL, remoteDelegationPresentation(expanded, p))

        val other = SessionStatusDockReducer.reduce(
            SessionStatusDockState(sessionId = "s1"),
            SessionStatusDockAction.Expand(SessionStatusCardKind.GIT),
        )
        assertEquals(RemoteDelegationPresentation.ORB, remoteDelegationPresentation(other, p))
        assertNull(remoteDelegationPresentation(other, null))
    }

    @Test
    fun textUsesPortalCopyAndSafeFallbacks() {
        val p = provenance(
            route = "lan",
            callerHostName = "  Studio Mac  ",
            callerEngine = "claude",
            callerTitle = "  Main task  ",
            promptPreview = "  Fix the login  ",
        )
        val zh = RemoteDelegationProjection.text(p, "zh-CN")
        assertEquals(RemoteDelegationPortal.peekLine(p, "zh-CN"), zh.peekLine)
        assertEquals("Remote 子代理 · 来自 Studio Mac", zh.peekLine)
        assertEquals("局域网", zh.routeTitle)

        val localZh = RemoteDelegationProjection.text(
            provenance(route = "local", callerEngine = "claude"),
            "zh-CN",
        )
        assertEquals("Remote 子代理 · 来自本机 Claude Code", localZh.peekLine)
        assertEquals("Studio Mac", zh.hostName)
        assertEquals("Claude Code", zh.engineTitle)
        assertEquals("Main task", zh.callerTitle)
        assertEquals("Fix the login", zh.taskPreview)

        val en = RemoteDelegationProjection.text(p, "en-US")
        assertEquals(RemoteDelegationPortal.peekLine(p, "en-US"), en.peekLine)
        assertEquals("Local network", en.routeTitle)

        val blankHost = provenance(callerHostName = "   ", callerHostId = " host-1 ")
        assertEquals("host-1", RemoteDelegationProjection.text(blankHost, "en").hostName)

        val noHost = provenance(callerHostName = "", callerHostId = "", callerEngine = "codex")
        assertEquals("Codex", RemoteDelegationProjection.text(noHost, "en").hostName)

        val noTitle = provenance(callerTitle = "  ", callerSessionId = "abcdefghijkl", promptPreview = "   ")
        val fallback = RemoteDelegationProjection.text(noTitle, "en")
        assertEquals("abcdefgh", fallback.callerTitle)
        assertEquals("abcdefghijkl", fallback.callerSessionId)
        assertNull(fallback.taskPreview)
    }

    @Test
    fun collectRemoteDelegationsWalksGroupsAndDeduplicates() {
        val t1 = target("session-1")
        val t2 = target("session-2", route = "wan", hostId = "h2", hostName = "Studio")
        val t3 = target("session-3", engine = "codex")
        val actions = listOf(
            action(
                "a",
                children = listOf(
                    action("a-child", delegation = t1),
                    action(
                        "a-group",
                        children = listOf(
                            action("a-group-child", delegation = t2),
                        ),
                    ),
                ),
            ),
            action(
                "b",
                delegation = t1,
                children = listOf(action("b-child", delegation = t3)),
            ),
        )
        val collected = SubagentsProjection.collectRemoteDelegations(actions)
        assertEquals(
            listOf("session-1", "session-2", "session-3"),
            collected.map { it.targetSessionId },
        )

        val narrative = NarrativeState(
            sessionId = "s1",
            segments = listOf(
                TurnNarrativeSegment(
                    segmentId = "seg-2",
                    anchorSeq = 2L,
                    phase = NarrativePhase.COMPLETED,
                    focus = "",
                    startedAt = 0L,
                    items = listOf(action("s2", delegation = t2)),
                ),
                TurnNarrativeSegment(
                    segmentId = "seg-1",
                    anchorSeq = 1L,
                    phase = NarrativePhase.COMPLETED,
                    focus = "",
                    startedAt = 0L,
                    items = listOf(action("s1", delegation = t1)),
                ),
            ),
        )
        val fromNarrative = SubagentsProjection.collectRemoteDelegations(narrative)
        assertEquals(listOf("session-1", "session-2"), fromNarrative.map { it.targetSessionId })
        assertTrue(SubagentsProjection.collectRemoteDelegations(null as NarrativeState?).isEmpty())
    }

    @Test
    fun rowsSortLocalSubagentsAndFoldMatchedRemoteRows() {
        val localA = row("local-a", running = true, updatedAt = 100.0)
        val localB = row("local-b", running = false, updatedAt = 300.0)
        val localC = row("local-c", running = false, updatedAt = 300.0)
        val operatorRow = row("operator-row", origin = null, updatedAt = 999.0)

        val remoteLocalMatch = target(
            sessionId = "local-a",
            delegationId = "d-local",
            hostId = null,
            hostName = "",
            engine = "dsh",
        )
        val remoteCrossHost = target(
            sessionId = "remote-session-xyz",
            delegationId = "d-remote",
            route = "wan",
            hostId = "h2",
            hostName = "Studio",
            engine = "codex",
            archived = true,
        )

        val titles = mapOf(
            "local-a" to "Child A",
            "remote-session-xyz" to "Remote task",
        )
        val items = SubagentsProjection.rows(
            localSubagents = listOf(localC, localA, operatorRow, localB),
            remoteDelegations = listOf(remoteLocalMatch, remoteCrossHost, remoteCrossHost),
            titles = titles,
            languageTag = "en-US",
        )

        // local-a is folded into its Remote row; operator-row is not a subagent.
        assertEquals(listOf("local-b", "local-c"), items.local.map { it.row.sessionId })
        // sessionTitle falls back to directory + short id when no title was sent.
        assertEquals("project · local-b", items.local[0].title)
        assertEquals("project · local-c", items.local[1].title)

        assertEquals(2, items.remote.size)
        val remoteMatched = items.remote[0]
        assertEquals("Child A", remoteMatched.title)
        assertEquals(true, remoteMatched.running)
        assertEquals("local-a", remoteMatched.endpoint.sessionId)
        assertNull(remoteMatched.endpoint.hostId)
        assertEquals(RemoteDelegationPortal.endpoint(remoteLocalMatch), remoteMatched.endpoint)

        val remoteLan = items.remote[1]
        assertEquals("Remote task", remoteLan.title)
        assertNull(remoteLan.running)
        assertEquals("Studio", remoteLan.hostName)
        assertEquals("Codex", remoteLan.engineTitle)
        assertEquals("Remote", remoteLan.routeTitle)
        assertTrue(remoteLan.target.archived)
        assertEquals("h2", remoteLan.endpoint.hostId)
        assertEquals("remote-session-xyz", remoteLan.endpoint.sessionId)

        val summary = SubagentsProjection.summary(
            localSubagents = listOf(localC, localA, operatorRow, localB),
            remoteDelegations = listOf(remoteLocalMatch, remoteCrossHost, remoteCrossHost),
        )
        // local-b and local-c remain local; local-a is counted as the matched Remote row.
        assertEquals(2, summary.localCount)
        assertEquals(2, summary.remoteCount)
        assertEquals(1, summary.runningCount)
        assertEquals(4, summary.totalCount)
    }

    @Test
    fun remoteRowsFallBackTitleWhenNoTitleOrLocalRowExists() {
        val t = target(
            sessionId = "abcdefghijk",
            hostName = "Studio",
            engine = "grok",
            route = "local",
        )
        val items = SubagentsProjection.rows(
            localSubagents = emptyList(),
            remoteDelegations = listOf(t),
            titles = emptyMap(),
            languageTag = "zh-CN",
        )
        assertTrue(items.local.isEmpty())
        val remote = items.remote.single()
        assertEquals("Grok · abcdefgh", remote.title)
        assertEquals("本机", remote.routeTitle)
        assertNull(remote.running)
        assertFalse(items.isEmpty)
    }
}
