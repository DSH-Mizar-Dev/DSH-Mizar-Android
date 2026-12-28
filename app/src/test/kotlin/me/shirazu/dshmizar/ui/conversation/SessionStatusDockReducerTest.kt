package me.shirazu.dshmizar.ui.conversation

import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.DelegationTarget
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionBackgroundTaskStatus
import me.shirazu.mizar.kit.SessionGoal
import me.shirazu.mizar.kit.SessionGoalPlanFrame
import me.shirazu.mizar.kit.SessionPlan
import me.shirazu.mizar.kit.SessionPlanStep
import me.shirazu.mizar.kit.SessionRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStatusDockReducerTest {

    private fun provenance(id: String = "d1") = DelegationProvenance(
        delegationId = id,
        route = "local",
        callerHostId = "",
        callerHostName = "studio",
        callerEngine = "dsh",
        callerSessionId = "caller-session",
        callerTitle = "Caller",
        promptPreview = "Do the thing",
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

    private fun reduce(
        state: SessionStatusDockState,
        action: SessionStatusDockAction,
    ): SessionStatusDockState = SessionStatusDockReducer.reduce(state, action)

    @Test
    fun tapOpensOneCardAndTappingItAgainCollapses() {
        var state = SessionStatusDockState(sessionId = "s1")
        state = reduce(state, SessionStatusDockAction.TapCapsule(SessionStatusCardKind.GIT))
        assertEquals(SessionStatusCardKind.GIT, state.expandedKind)
        assertTrue(state.isActive)

        state = reduce(state, SessionStatusDockAction.TapCapsule(SessionStatusCardKind.GIT))
        assertEquals(SessionStatusPresentation.Collapsed, state.presentation)
        assertEquals(null, state.activeKind)
        assertFalse(state.isActive)
    }

    @Test
    fun tappingAnotherCapsuleReplacesTheOpenCard() {
        var state = SessionStatusDockState(sessionId = "s1")
        state = reduce(state, SessionStatusDockAction.TapCapsule(SessionStatusCardKind.PLAN))
        state = reduce(state, SessionStatusDockAction.TapCapsule(SessionStatusCardKind.GIT))
        assertEquals(SessionStatusCardKind.GIT, state.expandedKind)
        assertEquals(SessionStatusPresentation.Expanded(SessionStatusCardKind.GIT), state.presentation)
        assertEquals(null, state.peekedKind)
    }

    @Test
    fun remoteCapsuleWalksOrbToPeekToDetailToCollapsed() {
        var state = SessionStatusDockState(sessionId = "s1")
        val kind = SessionStatusCardKind.REMOTE_DELEGATION

        state = reduce(state, SessionStatusDockAction.TapCapsule(kind))
        assertEquals(SessionStatusPresentation.Peek(kind), state.presentation)
        assertEquals(kind, state.peekedKind)

        state = reduce(state, SessionStatusDockAction.TapCapsule(kind))
        assertEquals(SessionStatusPresentation.Expanded(kind), state.presentation)
        assertEquals(kind, state.expandedKind)

        state = reduce(state, SessionStatusDockAction.TapCapsule(kind))
        assertEquals(SessionStatusPresentation.Collapsed, state.presentation)
    }

    @Test
    fun tappingAnotherCapsuleClosesTheRemotePeek() {
        val remote = SessionStatusCardKind.REMOTE_DELEGATION
        var state = reduce(
            SessionStatusDockState(sessionId = "s1"),
            SessionStatusDockAction.TapCapsule(remote),
        )
        state = reduce(state, SessionStatusDockAction.TapCapsule(SessionStatusCardKind.SUBAGENTS))
        assertEquals(SessionStatusPresentation.Expanded(SessionStatusCardKind.SUBAGENTS), state.presentation)
    }

    @Test
    fun expandAndPeekKeepOnlyOneActiveItem() {
        var state = reduce(
            SessionStatusDockState(sessionId = "s1"),
            SessionStatusDockAction.Expand(SessionStatusCardKind.GOAL),
        )
        assertEquals(SessionStatusCardKind.GOAL, state.expandedKind)

        state = reduce(state, SessionStatusDockAction.Peek(SessionStatusCardKind.REMOTE_DELEGATION))
        assertEquals(
            SessionStatusPresentation.Peek(SessionStatusCardKind.REMOTE_DELEGATION),
            state.presentation,
        )
        assertEquals(null, state.expandedKind)

        state = reduce(state, SessionStatusDockAction.Expand(SessionStatusCardKind.BACKGROUND_TASKS))
        assertEquals(
            SessionStatusPresentation.Expanded(SessionStatusCardKind.BACKGROUND_TASKS),
            state.presentation,
        )
        assertEquals(null, state.peekedKind)
    }

    @Test
    fun dismissScrollAndKeyboardCollapse() {
        val actions = listOf(
            SessionStatusDockAction.Collapse,
            SessionStatusDockAction.DismissOutside,
            SessionStatusDockAction.ScrollingStarted,
            SessionStatusDockAction.KeyboardShown,
        )
        for (action in actions) {
            val open = SessionStatusDockState(
                sessionId = "s1",
                presentation = SessionStatusPresentation.Expanded(SessionStatusCardKind.GIT),
                autoPeekedDelegationId = "d1",
            )
            val collapsed = reduce(open, action)
            assertEquals(action.toString(), SessionStatusPresentation.Collapsed, collapsed.presentation)
            assertEquals("s1", collapsed.sessionId)
            assertEquals("d1", collapsed.autoPeekedDelegationId)
        }
    }

    @Test
    fun sessionSwitchResetsAndAutoPeeksProvenanceOnlyOnce() {
        val first = provenance("d1")
        val second = provenance("d2")

        var state = SessionStatusDockState(sessionId = null)
        state = reduce(state, SessionStatusDockAction.SessionChanged("s1", null))
        assertEquals("s1", state.sessionId)
        assertEquals(SessionStatusPresentation.Collapsed, state.presentation)

        state = reduce(state, SessionStatusDockAction.Expand(SessionStatusCardKind.GIT))
        state = reduce(state, SessionStatusDockAction.SessionChanged("s2", first))
        assertEquals("s2", state.sessionId)
        assertEquals(
            SessionStatusPresentation.Peek(SessionStatusCardKind.REMOTE_DELEGATION),
            state.presentation,
        )
        assertEquals("d1", state.autoPeekedDelegationId)

        // Collapsing is remembered: a repeated SessionChanged for the same session and
        // provenance must not force the peek open again.
        state = reduce(state, SessionStatusDockAction.DismissOutside)
        state = reduce(state, SessionStatusDockAction.SessionChanged("s2", first))
        assertEquals(SessionStatusPresentation.Collapsed, state.presentation)
        assertEquals("s2", state.sessionId)

        // A new provenance id on the same session is a new delegation and auto-peeks.
        state = reduce(state, SessionStatusDockAction.SessionChanged("s2", second))
        assertEquals(
            SessionStatusPresentation.Peek(SessionStatusCardKind.REMOTE_DELEGATION),
            state.presentation,
        )
        assertEquals("d2", state.autoPeekedDelegationId)

        state = reduce(state, SessionStatusDockAction.SessionChanged("s3", null))
        assertEquals("s3", state.sessionId)
        assertEquals(SessionStatusPresentation.Collapsed, state.presentation)
        assertEquals(null, state.autoPeekedDelegationId)

        state = reduce(state, SessionStatusDockAction.SessionChanged(null, first))
        assertEquals(null, state.sessionId)
        assertEquals(SessionStatusPresentation.Collapsed, state.presentation)
        assertEquals(null, state.autoPeekedDelegationId)
    }

    @Test
    fun visibleKindsFollowStableOrderAndPresence() {
        val empty = SessionStatusProjection.visibleKinds(
            interactions = SessionStatusInteractions(),
            goalPlan = null,
            git = null,
            localSubagents = emptyList(),
            remoteDelegations = emptyList(),
            backgroundTasks = emptyList(),
            provenance = null,
        )
        assertTrue(empty.isEmpty())

        val goalPlan = SessionGoalPlanFrame(
            sessionId = "s1",
            goal = SessionGoal(objective = "Ship it"),
            plan = SessionPlan(steps = listOf(SessionPlanStep(content = "Step"))),
        )
        val git = GitCapsuleSummary(
            files = 2,
            additions = 4,
            deletions = 1,
            branch = "main",
            detached = false,
            shortHead = "abc1234",
        )
        val all = SessionStatusProjection.visibleKinds(
            interactions = SessionStatusInteractions(approvals = 1, questions = 2),
            goalPlan = goalPlan,
            git = git,
            localSubagents = listOf(row("child")),
            remoteDelegations = emptyList(),
            backgroundTasks = listOf(
                SessionBackgroundTask(id = "t1", status = SessionBackgroundTaskStatus.RUNNING),
            ),
            provenance = provenance(),
        )
        assertEquals(
            listOf(
                SessionStatusCardKind.INTERACTIONS,
                SessionStatusCardKind.GOAL,
                SessionStatusCardKind.PLAN,
                SessionStatusCardKind.GIT,
                SessionStatusCardKind.SUBAGENTS,
                SessionStatusCardKind.BACKGROUND_TASKS,
                SessionStatusCardKind.REMOTE_DELEGATION,
            ),
            all,
        )

        val edge = SessionStatusProjection.visibleKinds(
            interactions = SessionStatusInteractions(approvals = 0, questions = 0),
            goalPlan = SessionGoalPlanFrame(
                sessionId = "s1",
                goal = null,
                plan = SessionPlan(steps = emptyList()),
            ),
            git = null,
            localSubagents = listOf(row("operator", origin = null)),
            remoteDelegations = emptyList(),
            backgroundTasks = emptyList(),
            provenance = null,
        )
        assertTrue(edge.isEmpty())

        val remoteOnly = SessionStatusProjection.visibleKinds(
            interactions = SessionStatusInteractions(),
            goalPlan = null,
            git = null,
            localSubagents = emptyList(),
            remoteDelegations = listOf(
                DelegationTarget(
                    delegationId = "d1",
                    route = "wan",
                    targetHostId = "h2",
                    targetHostName = "Studio",
                    targetEngine = "codex",
                    targetSessionId = "remote-session",
                ),
            ),
            backgroundTasks = emptyList(),
            provenance = null,
        )
        assertEquals(listOf(SessionStatusCardKind.SUBAGENTS), remoteOnly)
    }
}
