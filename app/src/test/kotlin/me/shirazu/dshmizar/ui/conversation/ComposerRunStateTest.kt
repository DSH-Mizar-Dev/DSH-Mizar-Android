package me.shirazu.dshmizar.ui.conversation

import me.shirazu.dshmizar.domain.LiveTurnView
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.SessionState
import me.shirazu.mizar.kit.StreamBlock
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.TurnStreamSnapshot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerRunStateTest {

    private fun endedTurn(number: Int = 1, startSeq: Long = 10, endSeq: Long = 20) = ConversationTurn(
        turn = number,
        prompts = emptyList(),
        steps = emptyList(),
        startedAtMillis = 1_000L,
        endedAtMillis = 2_000L,
        endedReason = "completed",
        startSeq = startSeq,
        endSeq = endSeq,
    )

    private fun pendingTurn() = ConversationTurn(
        turn = null,
        prompts = emptyList(),
        steps = emptyList(),
        startedAtMillis = null,
        endedAtMillis = null,
        endedReason = null,
    )

    private fun liveStream(finished: Boolean, running: Boolean = true, sessionId: String = "s1") =
        LiveTurnView(
            sessionId = sessionId,
            stream = TurnStreamSnapshot(
                turn = 2,
                blocks = listOf(
                    StreamBlock(
                        id = 1,
                        interval = 1,
                        kind = StreamBlock.Kind.STATUS,
                        states = listOf(SessionState.THINKING),
                    ),
                ),
                finished = finished,
                endState = if (finished) SessionState.COMPLETED else null,
            ),
            turn = 2,
            running = running,
        )

    private fun narrative(
        phase: NarrativePhase,
        segmentTurn: Int? = 2,
        anchor: Long? = 20,
    ) = NarrativeState(
        sessionId = "s1",
        segments = listOf(
            TurnNarrativeSegment(
                segmentId = "seg-1",
                turn = segmentTurn,
                anchorSeq = anchor,
                phase = phase,
                focus = "working",
                startedAt = 3_000L,
                endedAt = if (phase.isLive) null else 4_000L,
            ),
        ),
    )

    private fun running(
        sessionRunning: Boolean = false,
        lastTurn: ConversationTurn? = null,
        recent: Boolean = false,
        liveTurn: LiveTurnView? = null,
        narrative: NarrativeState? = null,
        selectedSessionId: String? = "s1",
    ) = ComposerRunState.isRunning(
        sessionRunning = sessionRunning,
        lastTurn = lastTurn,
        recent = recent,
        liveTurn = liveTurn,
        narrative = narrative,
        selectedSessionId = selectedSessionId,
    )

    @Test
    fun `session row running keeps stop shown`() {
        assertTrue(running(sessionRunning = true))
    }

    @Test
    fun `live narrative keeps stop shown when the session row and history lag`() {
        assertTrue(
            running(
                sessionRunning = false,
                lastTurn = endedTurn(number = 1, startSeq = 10, endSeq = 20),
                narrative = narrative(NarrativePhase.RUNNING, segmentTurn = 2, anchor = 20),
            ),
        )
    }

    @Test
    fun `waiting approval narrative phase still counts as live`() {
        assertTrue(
            running(
                sessionRunning = false,
                narrative = narrative(NarrativePhase.WAITING_APPROVAL),
            ),
        )
        assertTrue(
            running(
                sessionRunning = false,
                narrative = narrative(NarrativePhase.WAITING_USER),
            ),
        )
    }

    @Test
    fun `live state stream keeps stop shown while the row lags`() {
        assertTrue(running(liveTurn = liveStream(finished = false)))
    }

    @Test
    fun `finished state stream drops stop even with a stale running row`() {
        assertFalse(
            running(
                sessionRunning = true,
                lastTurn = endedTurn(number = 2, startSeq = 30, endSeq = 40),
                liveTurn = liveStream(finished = true),
            ),
        )
    }

    @Test
    fun `superseded live narrative does not hold stop after the turn ended`() {
        assertFalse(
            running(
                sessionRunning = false,
                lastTurn = endedTurn(number = 2, startSeq = 40, endSeq = 50),
                narrative = narrative(NarrativePhase.RUNNING, segmentTurn = 1, anchor = 10),
            ),
        )
    }

    @Test
    fun `pending turn holds stop only while its window is recent`() {
        assertTrue(running(lastTurn = pendingTurn(), recent = true))
        assertFalse(running(lastTurn = pendingTurn(), recent = false))
    }

    @Test
    fun `idle and other-session live streams do not show stop`() {
        assertFalse(running())
        assertFalse(running(liveTurn = liveStream(finished = false, sessionId = "other")))
    }
}
