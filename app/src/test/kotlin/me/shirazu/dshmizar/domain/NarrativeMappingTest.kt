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
 * segment lands under its own user bubble and is interleaved with history,
 * one segment is never drawn by two turns or by the tail, and only the paired
 * history or narrative answer is suppressed.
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
            answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, "修好了", final = true)),
        )
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-10", ConversationItem.Role.USER, "修复问题")),
                steps = listOf(message("seq-20", ConversationItem.Role.ASSISTANT, "修好了")),
            ),
            narrative = state,
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )

        assertEquals(setOf("seg-1"), plan.ownedSegmentIds)
        assertEquals(2, plan.rows.size)
        assertTrue(plan.rows[0] is NarrativeTurnPlan.Row.Item)
        assertEquals("seq-10", (plan.rows[0] as NarrativeTurnPlan.Row.Item).item.id)
        assertTrue(plan.rows[1] is NarrativeTurnPlan.Row.Segments)
        val segmentsRow = plan.rows[1] as NarrativeTurnPlan.Row.Segments
        assertEquals(listOf("seg-1"), segmentsRow.segments.map { it.segmentId })
        assertEquals("修好了", segmentsRow.answers["seg-1"]?.text)
        assertFalse(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-20" })
    }

    @Test
    fun `a settled turn without a narrative answer falls back to the history reply`() {
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-10", ConversationItem.Role.USER, "修复问题")),
                steps = listOf(message("seq-20", ConversationItem.Role.ASSISTANT, "修好了")),
            ),
            narrative = narrative(segments = listOf(segment("seg-1", turn = 1, anchor = 12))),
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )
        assertEquals(
            listOf("seq-10", "seg-1", "seq-20"),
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
    fun `a live empty or streaming segment preserves earlier stage history`() {
        val live = segment(
            "seg-1",
            turn = 1,
            anchor = 160,
            phase = NarrativePhase.RUNNING,
            summary = null,
            endedAt = null,
        )
        val first = segment("seg-0", turn = 1, anchor = 110)
        val user = message("seq-100", ConversationItem.Role.USER, "修复问题")
        val earlier = message("seq-150", ConversationItem.Role.ASSISTANT, "阶段一已完成")
        val beforeText = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(user),
                steps = listOf(earlier),
                endedAt = null,
                endSeq = null,
                reason = null,
            ),
            narrative = narrative(segments = listOf(first, live)),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertTrue(beforeText.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-150" })
        assertTrue(beforeText.isActive(waiting = false, turnIsRunning = false))

        val withText = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(user),
                steps = listOf(
                    earlier,
                    message("seq-200", ConversationItem.Role.ASSISTANT, "正在写"),
                ),
                endedAt = null,
                endSeq = null,
                reason = null,
            ),
            narrative = narrative(
                segments = listOf(first, live),
                answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, "正在写", final = false)),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertTrue(withText.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-150" })
        assertFalse(withText.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-200" })
        val row = withText.rows.filterIsInstance<NarrativeTurnPlan.Row.Segments>().last()
        assertEquals("正在写", row.answers["seg-1"]?.text)
    }

    @Test
    fun `settled truncated narrative prefix yields to the longer history answer`() {
        val history = "完整回答，包含更多已持久化的内容"
        val truncated = "完整回答"
        val seg = segment("seg-1", turn = 1, anchor = 12)
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-10", ConversationItem.Role.USER, "修复问题")),
                steps = listOf(message("seq-20", ConversationItem.Role.ASSISTANT, history)),
            ),
            narrative = narrative(
                segments = listOf(seg),
                answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, truncated, final = true)),
            ),
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )
        assertFalse(plan.shownAnswers.containsKey("seg-1"))
        assertTrue(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-20" })

        val realAnswer = "另一段完整回答"
        val normal = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-10", ConversationItem.Role.USER, "修复问题")),
                steps = listOf(message("seq-20", ConversationItem.Role.ASSISTANT, history)),
            ),
            narrative = narrative(
                segments = listOf(seg),
                answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, realAnswer, final = true)),
            ),
            nextAnchorSeq = 50,
            claimsUnanchoredTail = true,
        )
        assertEquals(realAnswer, normal.shownAnswers["seg-1"]?.text)
        assertFalse(normal.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-20" })
        assertTrue(normal.shownAnswers.containsKey("seg-1"))
    }

    @Test
    fun `a running turn keeps its answer and hides only the matching history message`() {
        val history = "完整回答，包含更多内容"
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-10", ConversationItem.Role.USER, "修复问题")),
                steps = listOf(message("seq-20", ConversationItem.Role.ASSISTANT, history)),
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
        assertTrue(plan.shownAnswers.containsKey("seg-1"))
        assertFalse(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-20" })
    }

    @Test
    fun `a settled final stage replaces only its matching assistant message`() {
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-100", ConversationItem.Role.USER, "继续")),
                steps = listOf(
                    message("seq-150", ConversationItem.Role.ASSISTANT, "阶段一已完成"),
                    message("seq-200", ConversationItem.Role.ASSISTANT, "最终答复"),
                ),
            ),
            narrative = narrative(
                segments = listOf(
                    segment("seg-0", turn = 1, anchor = 110),
                    segment("seg-1", turn = 1, anchor = 160),
                ),
                answers = mapOf("seg-1" to NarrativeAnswerState("seg-1", 1, "最终答复", final = true)),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )

        assertTrue(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-150" })
        assertFalse(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-200" })
        assertEquals("最终答复", plan.shownAnswers["seg-1"]?.text)
    }

    @Test
    fun `consecutive assistant messages deduplicate by exact row or joined body only`() {
        val prompt = listOf(message("seq-100", ConversationItem.Role.USER, "继续"))
        val firstMessage = message("seq-120", ConversationItem.Role.ASSISTANT, "旧阶段消息")
        val secondMessage = message("seq-130", ConversationItem.Role.ASSISTANT, "第二条完整答复")
        val segment = segment("seg-0", turn = 1, anchor = 110)
        val exact = NarrativeMapping.planTurn(
            turn = turn(prompts = prompt, steps = listOf(firstMessage, secondMessage)),
            narrative = narrative(
                segments = listOf(segment),
                answers = mapOf("seg-0" to NarrativeAnswerState("seg-0", 1, "第二条完整答复", final = true)),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertTrue(exact.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-120" })
        assertFalse(exact.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-130" })

        val joined = NarrativeMapping.planTurn(
            turn = turn(
                prompts = prompt,
                steps = listOf(
                    message("seq-120", ConversationItem.Role.ASSISTANT, "第一段正文"),
                    message("seq-130", ConversationItem.Role.ASSISTANT, "第二段正文"),
                ),
            ),
            narrative = narrative(
                segments = listOf(segment),
                answers = mapOf(
                    "seg-0" to NarrativeAnswerState("seg-0", 1, "第一段正文\n第二段正文", final = true),
                ),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )
        assertFalse(joined.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-120" })
        assertFalse(joined.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-130" })
    }

    @Test
    fun `an opening answer still visible in history is removed from the later process row`() {
        val plan = NarrativeMapping.planTurn(
            turn = turn(
                prompts = listOf(message("seq-100", ConversationItem.Role.USER, "检查")),
                steps = listOf(
                    message("seq-110", ConversationItem.Role.ASSISTANT, "  先看一下。  "),
                    message("seq-180", ConversationItem.Role.ASSISTANT, "接下来处理。"),
                ),
                endSeq = null,
                endedAt = null,
                reason = null,
            ),
            narrative = narrative(
                segments = listOf(
                    segment(
                        "seg-0",
                        turn = 1,
                        anchor = 120,
                        phase = NarrativePhase.RUNNING,
                        endedAt = null,
                    ),
                ),
                answers = mapOf("seg-0" to NarrativeAnswerState("seg-0", 1, "先看一下。", final = false)),
            ),
            nextAnchorSeq = null,
            claimsUnanchoredTail = true,
        )

        assertTrue(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-110" })
        assertTrue(plan.rows.any { it is NarrativeTurnPlan.Row.Item && it.item.id == "seq-180" })
        assertFalse(plan.shownAnswers.containsKey("seg-0"))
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
