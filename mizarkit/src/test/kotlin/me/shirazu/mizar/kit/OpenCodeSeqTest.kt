package me.shirazu.mizar.kit

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * OpenCode seq is `epoch_ms * 1_000_000 + rank`. That sits near 1.8e18, past
 * `2^53`, so a Double cannot tell two records in the same millisecond apart and
 * Kotlin's 32-bit `Int` truncates it outright.
 *
 * Ported from iOS `OpenCodeSeqTests.swift`, with the same vectors.
 */
class OpenCodeSeqTest {

    private companion object {
        const val EXACT_SEQ: Long = 1_798_025_100_803_000_001
        const val TURN3_START: Long = 1_798_016_797_914_000_000
        const val TURN3_USER: Long = 1_798_016_797_914_000_001
        const val TURN3_START_ROUNDED: Long = 1_798_016_797_913_999_872
        const val TURN3_USER_ROUNDED: Long = 1_798_016_797_914_000_128
        const val TURN4_START: Long = 1_798_016_797_803_000_000
        const val TURN4_USER: Long = 1_798_016_797_803_000_001
        const val TURN4_ROUNDED: Long = 1_798_016_797_803_000_064
    }

    private fun json(text: String) = WIRE_JSON.parseToJsonElement(text)

    @Test
    fun `an integer above 2^53 decodes and encodes as Long, and 1_5 and true do not`() {
        val decoded = json(
            """{"seq":1798025100803000001,"ok":true,"half":1.5,"n":42,"items":[1798025100803000001]}""",
        )
        assertEquals(EXACT_SEQ, decoded["seq"].longValue())
        assertNull(decoded["seq"].intValue(), "a 64-bit seq does not fit Int")
        assertEquals(true, decoded["ok"].boolValue())
        assertNull(decoded["ok"].longValue())
        assertEquals(1.5, decoded["half"].doubleValue())
        assertNull(decoded["half"].longValue())
        assertEquals(42L, decoded["n"].longValue())
        assertEquals(EXACT_SEQ, decoded["seq"].longValue())
        assertEquals(EXACT_SEQ, jsonLong(EXACT_SEQ).longValue())
        assertEquals(EXACT_SEQ.toString(), jsonLong(EXACT_SEQ).toString())
        assertEquals(EXACT_SEQ, jsonLong(EXACT_SEQ).let { WIRE_JSON.parseToJsonElement(it.toString()).longValue() })
        assertEquals(listOf(EXACT_SEQ), decoded["items"].arrayValue()?.map { it.longValue() })
        assertNull(jsonString("1798025100803000001").longValue(), "a string is not a number")
        assertEquals(3L, JsonPrimitive(3.0).longValue())
        assertEquals(3, jsonInt(3).longValue())
        assertNull(jsonLong(EXACT_SEQ).intValue(), "intValue() must not truncate a 64-bit value")
        assertNull(JsonPrimitive(3.5).longValue())
        assertNull(JsonPrimitive(9.223372036854776E18).longValue(), "2^63 is outside Long")
    }

    @Test
    fun `two OpenCode records in one millisecond keep distinct seq ids`() {
        val page = WIRE_JSON.decodeFromJsonElement<SessionMessagesResult>(
            json(
                """{"sessionId":"s","asOfSeq":1798016797914000001,"hasMore":false,"records":[
                   {"type":"event","event":{"type":"turn/start","seq":1798016797914000000,"time":1,"data":{"turn":3}}},
                   {"type":"event","event":{"type":"turn/end","seq":1798016797914000001,"time":1,"data":{"turn":3,"reason":{"kind":"completed"}}}}
                 ]}""",
            ),
        )
        assertEquals(TURN3_USER, page.asOfSeq)
        assertEquals(listOf(TURN3_START, TURN3_USER), page.records.map { SessionRecord(it).seq })
        assertEquals(
            listOf("seq-$TURN3_START", "seq-$TURN3_USER"),
            page.records.map { SessionRecord(it).recordId },
        )
        assertEquals(2, page.records.map { SessionRecord(it).recordId }.toSet().size)

        val turns = Conversation.turns(page)
        assertEquals(TURN3_START, turns.single().startSeq)
        assertEquals(TURN3_USER, turns.single().endSeq)
        assertEquals(TURN3_START, turns.single().orderSeq)
        // The same two numbers through Double land on different magnitudes and
        // would have shared or swapped identities.
        assertEquals(TURN3_START_ROUNDED, TURN3_START.toDouble().toLong())
        assertEquals(TURN3_USER_ROUNDED, TURN3_USER.toDouble().toLong())
        assertEquals(TURN4_ROUNDED, TURN4_START.toDouble().toLong())
        assertEquals(TURN4_ROUNDED, TURN4_USER.toDouble().toLong())
    }

    @Test
    fun `afterSeq and session activity encode the exact integer`() {
        val after = SessionMessagesCursor.After(EXACT_SEQ)
        val field = SessionSyncRequest("s-1", after).toPayload()["afterSeq"]
        assertEquals(EXACT_SEQ, field.longValue())
        assertEquals(EXACT_SEQ.toString(), field.toString())

        val activity = WIRE_JSON.decodeFromJsonElement<SessionActivityResult>(
            json(
                """{"sessionId":"s","asOfSeq":1798025100803000001,"turn":4,
                    "entries":[{"id":"e","seq":1798025100803000001,"kind":"tool","title":"x"}],
                    "hasMore":true,"oldestSeq":1798025100803000000}""",
            ),
        )
        assertEquals(EXACT_SEQ, activity.asOfSeq)
        assertEquals(EXACT_SEQ - 1, activity.oldestSeq)
        assertEquals(EXACT_SEQ, activity.entries.single().seq)
    }

    @Test
    fun `a narrative update keeps the exact anchorSeq`() {
        val data = json(
            """{"sessionId":"s","revision":1,"segment":{"segmentId":"seg","phase":"running","focus":"查阅","startedAt":1,"turn":3,"anchorSeq":1798016797914000001}}""",
        )
        val event = NarrativeReducer.decode("narrative.update", data)
        val update = (event as? NarrativeEvent.Update)?.update
        assertNotNull(update)
        assertEquals(TURN3_USER, update.segment.anchorSeq)
        assertEquals(3, update.segment.turn)
        assertEquals("running", update.segment.phase.wire)
    }

    @Test
    fun `Turn 3 keeps the process row under the prompt when the cache seq was rounded`() {
        val anchor = TURN3_USER
        val segment = segment("proc", turn = 3, anchor = anchor)
        val assistant = TURN3_USER + 10_000
        for (order in listOf(TURN3_START, TURN3_START_ROUNDED)) {
            for (userSeq in listOf(TURN3_USER, TURN3_USER_ROUNDED)) {
                val layout = layout(
                    turn = 3,
                    orderSeq = order,
                    items = listOf(
                        item("user", seq = userSeq, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                        item("assistant", seq = assistant, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
                    ),
                    segments = listOf(segment),
                    nextAnchorSeq = assistant + 1_000,
                )
                assertEquals(listOf("item:user", "narrative:proc", "item:assistant"), rowLabels(layout))
                assertEquals(true, processStaysAboveAnswers(layout))
                assertEquals(setOf("proc"), layout.ownedSegmentIds)
            }
        }
    }

    @Test
    fun `Turn 4 owns its process row, and Turn 3 cannot take it`() {
        val turn4 = segment("turn4", turn = 4, anchor = TURN4_USER)
        val turn3 = segment("turn3", turn = 3, anchor = TURN3_USER)
        val leaked = layout(
            turn = 3,
            orderSeq = TURN3_START_ROUNDED,
            items = listOf(
                item("user-3", seq = TURN3_USER_ROUNDED, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant-3", seq = TURN3_USER + 5_000, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
            ),
            segments = listOf(turn3, turn4),
            nextAnchorSeq = null,
        )
        assertEquals(setOf("turn3"), leaked.ownedSegmentIds)
        assertEquals(listOf("item:user-3", "narrative:turn3", "item:assistant-3"), rowLabels(leaked))

        val owned = layout(
            turn = 4,
            orderSeq = TURN4_ROUNDED,
            items = listOf(
                item("user-4", seq = TURN4_ROUNDED, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant-4", seq = TURN4_ROUNDED + 5_000, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
            ),
            segments = listOf(turn3, turn4),
            nextAnchorSeq = TURN4_ROUNDED + 9_000,
        )
        assertEquals(setOf("turn4"), owned.ownedSegmentIds)
        assertEquals(listOf("item:user-4", "narrative:turn4", "item:assistant-4"), rowLabels(owned))
        assertEquals(true, processStaysAboveAnswers(owned))
    }

    @Test
    fun `a same-turn anchor past the next rounded boundary stays under the prompt`() {
        val segment = segment("late", turn = 5, anchor = 1_060)
        val layout = layout(
            turn = 5,
            orderSeq = 1_000,
            items = listOf(
                item("user", seq = 1_001, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant", seq = 1_200, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
            ),
            segments = listOf(segment),
            nextAnchorSeq = 1_050,
        )
        assertEquals(listOf("item:user", "narrative:late", "item:assistant"), rowLabels(layout))
        assertEquals(setOf("late"), layout.ownedSegmentIds)
    }

    @Test
    fun `a steer splits each process row under its own user bubble, above each answer`() {
        val first = segment("first", turn = 8, anchor = 150)
        val second = segment("second", turn = 8, anchor = 250)
        val layout = layout(
            turn = 8,
            orderSeq = 100,
            items = listOf(
                item("user-1", seq = 100, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant-1", seq = 180, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
                item("user-2", seq = 200, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant-2", seq = 280, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
            ),
            segments = listOf(second, first),
            nextAnchorSeq = 400,
        )
        assertEquals(
            listOf(
                "item:user-1",
                "narrative:first",
                "item:assistant-1",
                "item:user-2",
                "narrative:second",
                "item:assistant-2",
            ),
            rowLabels(layout),
        )
        assertEquals(true, processStaysAboveAnswers(layout))
        assertEquals(setOf("first", "second"), layout.ownedSegmentIds)
    }

    @Test
    fun `multiple narrative groups interleave with assistant messages and keep unique ids`() {
        val layout = layout(
            turn = 9,
            orderSeq = 100,
            items = listOf(
                item("user", seq = 100, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant-1", seq = 120, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
                item("assistant-2", seq = 140, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
            ),
            segments = listOf(
                segment("seg-0", turn = 9, anchor = 120),
                segment("seg-1", turn = 9, anchor = 130),
                segment("seg-2", turn = 9, anchor = 150),
            ),
            nextAnchorSeq = 200,
        )

        assertEquals(
            listOf(
                "item:user",
                "narrative:seg-0",
                "item:assistant-1",
                "narrative:seg-1",
                "item:assistant-2",
                "narrative:seg-2",
            ),
            rowLabels(layout),
        )
        val narrativeIds = layout.rows
            .filterIsInstance<NarrativeFlow.NarrativeTurnLayout.Row.Narrative>()
            .map { it.id }
        assertEquals(listOf("narrative-user", "narrative-user-seg-1", "narrative-user-seg-2"), narrativeIds)
        assertEquals(narrativeIds.size, narrativeIds.toSet().size)
    }

    @Test
    fun `assistant opening before a tool stays before its narrative segment`() {
        val layout = layout(
            turn = 10,
            orderSeq = 100,
            items = listOf(
                item("user", seq = 100, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.USER),
                item("assistant-0", seq = 110, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
                item("assistant-1", seq = 130, role = NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT),
            ),
            segments = listOf(segment("seg-0", turn = 10, anchor = 120)),
            nextAnchorSeq = 200,
        )

        assertEquals(
            listOf("item:user", "item:assistant-0", "narrative:seg-0", "item:assistant-1"),
            rowLabels(layout),
        )
    }

    private fun segment(id: String, turn: Int?, anchor: Long?): TurnNarrativeSegment =
        TurnNarrativeSegment(
            segmentId = id,
            turn = turn,
            anchorSeq = anchor,
            phase = NarrativePhase.COMPLETED,
            focus = "查阅源代码",
            startedAt = 1,
        )

    private fun item(
        id: String,
        seq: Long?,
        role: NarrativeFlow.NarrativeTurnLayoutItem.Role,
    ): NarrativeFlow.NarrativeTurnLayoutItem =
        NarrativeFlow.NarrativeTurnLayoutItem(id = id, seq = seq, role = role)

    private fun layout(
        turn: Int?,
        orderSeq: Long?,
        items: List<NarrativeFlow.NarrativeTurnLayoutItem>,
        segments: List<TurnNarrativeSegment>,
        nextAnchorSeq: Long?,
    ): NarrativeFlow.NarrativeTurnLayout = NarrativeFlow.layoutTurn(
        turnNumber = turn,
        orderSeq = orderSeq,
        items = items,
        segments = segments,
        nextAnchorSeq = nextAnchorSeq,
        claimsUnanchoredTail = false,
        turnStartedAtMillis = null,
        isNoticeOnly = false,
    )

    private fun rowLabels(layout: NarrativeFlow.NarrativeTurnLayout): List<String> =
        layout.rows.map { row ->
            when (row) {
                is NarrativeFlow.NarrativeTurnLayout.Row.Item -> "item:${row.id}"
                is NarrativeFlow.NarrativeTurnLayout.Row.Narrative ->
                    "narrative:" + row.segmentIds.joinToString("+")
            }
        }

    /** A process row may follow an earlier answer in a steer. It may not follow the answer of the user bubble it hangs under. */
    private fun processStaysAboveAnswers(layout: NarrativeFlow.NarrativeTurnLayout): Boolean {
        var assistantSinceUser = false
        for (row in layout.rows) {
            when (row) {
                is NarrativeFlow.NarrativeTurnLayout.Row.Item -> {
                    if (row.id.startsWith("user")) assistantSinceUser = false
                    else if (row.id.startsWith("assistant")) assistantSinceUser = true
                }

                is NarrativeFlow.NarrativeTurnLayout.Row.Narrative -> {
                    if (assistantSinceUser) return false
                }
            }
        }
        return true
    }
}
