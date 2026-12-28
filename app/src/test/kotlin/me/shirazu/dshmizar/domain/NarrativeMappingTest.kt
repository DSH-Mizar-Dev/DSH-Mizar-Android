package me.shirazu.dshmizar.domain

import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.TurnNarrativeSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure mapping from narrative segments and history into drawable rows.
 *
 * These cases pin the iOS parity rules that are invisible in a screenshot: a
 * segment lands under its own user bubble and before the answer, one segment is
 * never drawn by two turns or by the tail, a live empty answer hides the stale
 * history line, and a settled truncated prefix yields to the persisted reply.
 */
class NarrativeMappingTest {

    private fun message(
        id: String,
        role: ConversationItem.Role,
        text: String,
        at: Long = 1_000L,
    ): ConversationItem.Message = ConversationItem.Message(
        id = id,
        role = role,
        text = text,
        atMillis = at,
    )

    private fun segment(
        id: String,
        turn: Int? = 1,
        anchor: Long? = 10,
        phase: NarrativePhase = NarrativePhase.COMPLETED,
        focus: String = "正在检查",
        summary: String? = "已检查",
        startedAt: Long = 1_000L,
        endedAt: Long? = 2_000L,
        items: List<me.shirazu.mizar.kit.NarrativeAction> = emptyList(),
    ): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = id,
        turn = turn,
        anchorSeq = anchor,
        phase = phase,
        focus = focus,
        summary = summary,
        startedAt = startedAt,
        endedAt = endedAt,
        items = items,
    )

    private fun narrative(
        sessionId: String = "s",
        segments: List<TurnNarrativeSegment> = emptyList(),
        answers: Map<String, NarrativeAnswerState> = emptyMap(),
    ) = NarrativeState(sessionId = sessionId, segments = segments, answers = answers)

    private fun turn(
        number: Int? = 1,
        prompts: List<ConversationItem> = listOf(message("u1", ConversationItem.Role.USER, "修复问题")),
        steps: List<ConversationItem> = listOf(message("a1", ConversationItem.Role.ASSISTANT, "修好了")),
        startedAt: Long? = 1_000L,
        endedAt: Long? = 2_000L,
        startSeq: Long? = 5,
        endSeq: Long? = 40,
        reason: String? = "completed",
    ): ConversationTurn = ConversationTurn(
        turn = number,
        prompts = prompts,
        steps = steps,
        startedAtMillis = startedAt,
        endedAtMillis = endedAt,
        endedReason = reason,
        startSeq = startSeq,
        endSeq = endSeq,
    )

    @Test
    fun `segment sits under the user bubble and before the reply`() {
        val seg = segment("seg-1", turn = 1, anchor = 12)
        val state = narrative(
            segments = listOf(seg),
            answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, "叙事回答", final = true)),
        )
        val plan = NarrativeMapping.planTurn(
            turn = turn(),
            narrative = state,
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )

        assertEquals(setOf("seg-1"), plan.ownedSegmentIds)
        assertEquals(2, plan.rows.size)
        assertTrue(plan.rows[0] is NarrativeTurnPlan.Row.Item)
        assertEquals("u1", (plan.rows[0] as NarrativeTurnPlan.Row.Item).item.id)
        assertTrue(plan.rows[1] is NarrativeTurnPlan.Row.Segments)
        val segmentsRow = plan.rows[1] as NarrativeTurnPlan.Row.Segments
        assertEquals(listOf("seg-1"), segmentsRow.segments.map { it.segmentId })
        assertEquals("叙事回答", segmentsRow.answers["seg-1"]?.text)
        assertFalse("narrative answer replaces the history assistant line", plan.showsHistoryAnswer)
    }

    @Test
    fun `a settled turn without a narrative answer falls back to the history reply`() {
        val plan = NarrativeMapping.planTurn(
            turn = turn(),
            narrative = narrative(segments = listOf(segment("seg-1", turn = 1, anchor = 12))),
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )
        assertTrue(plan.showsHistoryAnswer)
        assertEquals(
            listOf("u1", "seg-1", "a1"),
            plan.rows.map { row ->
                when (row) {
                    is NarrativeTurnPlan.Row.Item -> row.item.id
                    is NarrativeTurnPlan.Row.Segments -> row.segments.single().segmentId
                    is NarrativeTurnPlan.Row.Notice -> "notice:${row.line.id}"
                }
            },
        )
    }

    @Test
    fun `a live empty answer hides history until its narrative text arrives`() {
        val live = segment(
            "live",
            turn = 1,
            anchor = 12,
            phase = NarrativePhase.RUNNING,
            summary = null,
            endedAt = null,
        )
        val beforeText = NarrativeMapping.planTurn(
            turn = turn(endedAt = null, endSeq = null, reason = null),
            narrative = narrative(segments = listOf(live)),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertFalse("a live monologue must not be painted as the answer", beforeText.showsHistoryAnswer)
        assertFalse(beforeText.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "a1" })

        val withText = NarrativeMapping.planTurn(
            turn = turn(endedAt = null, endSeq = null, reason = null),
            narrative = narrative(
                segments = listOf(live),
                answers = mapOf("live" to NarrativeAnswerState("live", 1, "正在写", final = false)),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertFalse(withText.showsHistoryAnswer)
        val row = withText.rows.filterIsInstance<NarrativeTurnPlan.Row.Segments>().single()
        assertEquals("正在写", row.answers["live"]?.text)
    }

    @Test
    fun `settled truncated narrative prefix yields to the longer history answer`() {
        val history = "完整回答，包含更多已持久化的内容"
        val truncated = "完整回答"
        val seg = segment("seg-1", turn = 1, anchor = 12)
        val plan = NarrativeMapping.planTurn(
            turn = turn(steps = listOf(message("a1", ConversationItem.Role.ASSISTANT, history))),
            narrative = narrative(
                segments = listOf(seg),
                answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, truncated, final = true)),
            ),
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )
        assertTrue(plan.showsHistoryAnswer)
        assertFalse(plan.shownAnswers.containsKey("seg-1"))
        assertTrue(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "a1" })

        val realAnswer = "另一段完整回答"
        val normal = NarrativeMapping.planTurn(
            turn = turn(steps = listOf(message("a1", ConversationItem.Role.ASSISTANT, history))),
            narrative = narrative(
                segments = listOf(seg),
                answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, realAnswer, final = true)),
            ),
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )
        assertFalse(normal.showsHistoryAnswer)
        assertEquals(realAnswer, normal.shownAnswers["seg-1"]?.text)
        assertFalse(normal.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "a1" })
    }

    @Test
    fun `a running turn with a final truncated prefix also yields to history`() {
        val history = "完整回答，包含更多内容"
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                steps = listOf(message("a1", ConversationItem.Role.ASSISTANT, history)),
                endedAt = null,
                endSeq = null,
                reason = null,
            ),
            narrative = narrative(
                segments = listOf(segment("seg-1", turn = 1, anchor = 12)),
                answers = mapOf(
                    "seg-1" to NarrativeAnswerState("seg-1", 1, "完整回答", final = true),
                ),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertTrue(plan.showsHistoryAnswer)
        assertFalse(plan.shownAnswers.containsKey("seg-1"))
    }

    @Test
    fun `leading and unanchored live segments are split from owned turn rows`() {
        val leading = segment("leading", turn = null, anchor = 50)
        val owned = segment("owned", turn = 2, anchor = 150)
        val live = segment(
            "live",
            turn = 2,
            anchor = null,
            phase = NarrativePhase.RUNNING,
            summary = null,
            endedAt = null,
        )
        val turns = listOf(
            turn(number = 1, startSeq = 100, endSeq = 190),
            turn(
                number = 2,
                prompts = listOf(message("u2", ConversationItem.Role.USER, "继续")),
                steps = emptyList(),
                startSeq = 140,
                endSeq = null,
                reason = null,
            ),
        )
        val state = narrative(segments = listOf(leading, owned, live))
        val layouts = turns.mapIndexed { index, current ->
            NarrativeMapping.layoutFor(
                turn = current,
                narrative = state,
                nextAnchorSeq = turns.getOrNull(index + 1)?.orderSeq,
                claimsUnanchoredTail = index == turns.lastIndex,
            )
        }
        val ownedIds = layouts.flatMap { it.ownedSegmentIds }.toSet()
        assertEquals(setOf("owned", "live"), ownedIds)
        assertTrue(layouts[0].ownedSegmentIds.isEmpty())
        assertEquals(1, layouts[1].rows.count { it is me.shirazu.mizar.kit.NarrativeFlow.NarrativeTurnLayout.Row.Narrative })

        val orphans = NarrativeMapping.orphans(state, turns, ownedIds)
        assertEquals(listOf("leading"), orphans.leading.map { it.segmentId })
        assertTrue("nothing already owned may be drawn again in the tail", orphans.tail.isEmpty())

        val withoutTailClaim = NarrativeMapping.layoutFor(
            turn = turns.last(),
            narrative = state,
            nextAnchorSeq = null,
            claimsUnanchoredTail = false,
        )
        assertFalse(withoutTailClaim.ownedSegmentIds.contains("live"))
        val tailNow = NarrativeMapping.orphans(state, turns, ownedIds - "live")
        assertEquals(listOf("live"), tailNow.tail.map { it.segmentId })
    }

    @Test
    fun `a new prompt with no history rows still shows its live segment at the bottom`() {
        val live = segment(
            "live",
            turn = 2,
            anchor = null,
            phase = NarrativePhase.RUNNING,
            summary = null,
            endedAt = null,
        )
        val state = narrative(segments = listOf(live))
        val orphans = NarrativeMapping.orphans(state, emptyList(), emptySet())
        assertTrue(orphans.leading.isEmpty())
        assertEquals(listOf("live"), orphans.tail.map { it.segmentId })
        assertTrue(NarrativeMapping.hasDisplayableNarrative(state))
        assertFalse(NarrativeMapping.usesLegacyStream(state))
    }

    @Test
    fun `one segment belongs to one turn and is not duplicated in the tail`() {
        val turn1Seg = segment("t1", turn = 1, anchor = 150)
        val turn2Seg = segment("t2", turn = 2, anchor = 250)
        val turns = listOf(
            turn(number = 1, startSeq = 100, endSeq = 190),
            turn(
                number = 2,
                prompts = listOf(message("u2", ConversationItem.Role.USER, "第二轮", at = 2_000L)),
                steps = emptyList(),
                startSeq = 200,
                endSeq = null,
                reason = null,
            ),
        )
        val state = narrative(segments = listOf(turn1Seg, turn2Seg))
        val plans = turns.mapIndexed { index, current ->
            NarrativeMapping.planTurn(
                turn = current,
                narrative = state,
                nextAnchorSeq = turns.getOrNull(index + 1)?.orderSeq,
                claimsUnanchoredTail = index == turns.lastIndex,
            )
        }
        assertEquals(setOf("t1"), plans[0].ownedSegmentIds)
        assertEquals(setOf("t2"), plans[1].ownedSegmentIds)
        val owned = plans.flatMap { it.ownedSegmentIds }.toSet()
        val orphans = NarrativeMapping.orphans(state, turns, owned)
        assertTrue(orphans.leading.isEmpty())
        assertTrue(orphans.tail.isEmpty())
    }

    @Test
    fun `legacy fallback is chosen only when no narrative data exists`() {
        assertFalse(NarrativeMapping.hasDisplayableNarrative(null))
        assertTrue(NarrativeMapping.usesLegacyStream(null))
        val empty = NarrativeState(sessionId = "s")
        assertFalse(NarrativeMapping.hasDisplayableNarrative(empty))
        assertTrue(NarrativeMapping.usesLegacyStream(empty))
        val blankAnswer = NarrativeState(
            sessionId = "s",
            answers = mapOf("s" to NarrativeAnswerState("s", 1, "   ", final = false)),
        )
        assertFalse(NarrativeMapping.hasDisplayableNarrative(blankAnswer))
        assertTrue(NarrativeMapping.usesLegacyStream(blankAnswer))
        val live = NarrativeState(sessionId = "s", segments = listOf(segment("live")))
        assertTrue(NarrativeMapping.hasDisplayableNarrative(live))
        assertFalse(NarrativeMapping.usesLegacyStream(live))
    }
}
