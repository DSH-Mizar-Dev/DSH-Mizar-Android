package me.shirazu.dshmizar.domain

import kotlinx.serialization.json.JsonElement
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.WIRE_JSON
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The four notice families, their folding window, and turn placement. */
class ConversationNoticesTest {

    private fun raw(
        id: String,
        text: String,
        seq: Long? = id.filter { it.isDigit() }.toLongOrNull(),
        at: Long? = 1_000L,
    ) = RawNotice(id = id, text = text, seq = seq, atMillis = at)

    private fun line(
        id: String,
        style: ConversationNoticeStyle,
        model: String? = null,
        effort: String? = null,
        seq: Long? = null,
        at: Long? = 1_000L,
    ) = ConversationNoticeLine(id, style, model, effort, seq, at)

    @Test
    fun `classifier recognises tagged and prose notices and drops the rest`() {
        assertEquals(ConversationNotices.Kind.Compacting, ConversationNotices.kindOf("mizar:compacting"))
        assertEquals(ConversationNotices.Kind.Compacted, ConversationNotices.kindOf("mizar:compacted"))
        assertEquals(
            ConversationNotices.Kind.CompactionCancelled,
            ConversationNotices.kindOf("mizar:compaction-cancelled"),
        )
        assertEquals(
            ConversationNotices.Kind.ModelChanged("deepseek-v4"),
            ConversationNotices.kindOf("mizar:model:deepseek/deepseek-v4"),
        )
        assertEquals(
            ConversationNotices.Kind.EffortChanged("high"),
            ConversationNotices.kindOf("mizar:effort:high"),
        )
        assertEquals(
            ConversationNotices.Kind.ModelAndEffortChanged("gpt-x", "low"),
            ConversationNotices.kindOf("mizar:model-effort:openai/gpt-x|low"),
        )
        assertEquals(ConversationNotices.Kind.Compacted, ConversationNotices.kindOf("auto_compact_completed"))
        assertEquals(
            ConversationNotices.Kind.CompactionCancelled,
            ConversationNotices.kindOf("compaction: failed"),
        )
        assertEquals(
            ConversationNotices.Kind.Compacting,
            ConversationNotices.kindOf("Compacting history…"),
        )
        assertEquals(
            ConversationNotices.Kind.ModelChanged("claude-sonnet"),
            ConversationNotices.kindOf("model switched to \"claude-sonnet\""),
        )
        assertEquals(
            ConversationNotices.Kind.ModelChanged("gpt-5"),
            ConversationNotices.kindOf("model-selection changed to \"gpt-5\""),
        )
        assertEquals(
            ConversationNotices.Kind.EffortChanged("medium"),
            ConversationNotices.kindOf("reasoning effort set to medium"),
        )
        assertEquals(ConversationNotices.Kind.Other, ConversationNotices.kindOf("session backgrounded"))
        assertEquals(ConversationNotices.Kind.Other, ConversationNotices.kindOf("   "))
    }

    @Test
    fun `compaction in-flight retires on completion or cancellation`() {
        val completed = ConversationNotices.fold(
            listOf(
                raw("seq-1", "mizar:compacting", seq = 1, at = 1_000),
                raw("seq-2", "mizar:compacted", seq = 2, at = 2_000),
            ),
        )
        assertEquals(1, completed.size)
        assertEquals(ConversationNoticeStyle.COMPACTED, completed.single().style)
        assertEquals("seq-2", completed.single().id)

        val cancelled = ConversationNotices.fold(
            listOf(
                raw("seq-1", "mizar:compacting", seq = 1, at = 1_000),
                raw("seq-2", "mizar:compaction-cancelled", seq = 2, at = 2_000),
            ),
        )
        assertTrue(cancelled.isEmpty())

        val repeated = ConversationNotices.fold(
            listOf(
                raw("seq-1", "mizar:compacted", seq = 1, at = 1_000),
                raw("seq-2", "mizar:compacted", seq = 2, at = 3_000),
                raw("seq-3", "mizar:compacted", seq = 3, at = 10_000),
            ),
        )
        assertEquals(listOf("seq-1", "seq-3"), repeated.map { it.id })
    }

    @Test
    fun `neighbouring model and effort changes merge inside the five second window`() {
        val merged = ConversationNotices.fold(
            listOf(
                raw("seq-1", "mizar:model:anthropic/claude-sonnet", seq = 1, at = 1_000),
                raw("seq-2", "mizar:effort:high", seq = 2, at = 2_000),
            ),
        )
        assertEquals(1, merged.size)
        val line = merged.single()
        assertEquals(ConversationNoticeStyle.MODEL, line.style)
        assertEquals("claude-sonnet", line.model)
        assertEquals("high", line.effort)
        assertEquals("seq-1", line.id)
        assertEquals(1_000L, line.atMillis)

        val updatedModel = ConversationNotices.fold(
            listOf(
                raw("seq-1", "mizar:model:claude-sonnet", seq = 1, at = 1_000),
                raw("seq-2", "mizar:effort:high", seq = 2, at = 2_000),
                raw("seq-3", "mizar:model:gpt-5", seq = 3, at = 3_000),
            ),
        )
        assertEquals(1, updatedModel.size)
        assertEquals("gpt-5", updatedModel.single().model)
        assertEquals("high", updatedModel.single().effort)

        val outsideWindow = ConversationNotices.fold(
            listOf(
                raw("seq-1", "mizar:model:claude-sonnet", seq = 1, at = 1_000),
                raw("seq-2", "mizar:effort:high", seq = 2, at = 7_000),
            ),
        )
        assertEquals(2, outsideWindow.size)
        assertEquals(ConversationNoticeStyle.MODEL, outsideWindow[0].style)
        assertEquals(ConversationNoticeStyle.EFFORT, outsideWindow[1].style)
    }

    @Test
    fun `notice extraction reads wrapped and bare records and merges by id`() {
        val records = listOf<JsonElement>(
            WIRE_JSON.parseToJsonElement(
                """{"type":"event","event":{"type":"notice","seq":9007199254740993123,"time":1000,"data":{"text":"mizar:compacted"}}}""",
            ),
            WIRE_JSON.parseToJsonElement(
                """{"type":"notice","seq":9007199254740993124,"time":2000,"data":{"message":{"content":[{"type":"text","text":"model switched to gpt-5"}]}}}""",
            ),
            WIRE_JSON.parseToJsonElement("""{"type":"assistant/message","seq":3,"data":{}}"""),
        )
        val extracted = ConversationNotices.extract(records)
        assertEquals(2, extracted.size)
        assertEquals(9007199254740993123L, extracted[0].seq)
        assertEquals("mizar:compacted", extracted[0].text)
        assertEquals("model switched to gpt-5", extracted[1].text)

        val merged = ConversationNotices.merge(
            listOf(raw("seq-1", "mizar:compacting", seq = 1, at = 1_000)),
            extracted + raw("seq-1", "mizar:compacted", seq = 1, at = 1_500),
        )
        assertEquals(listOf("seq-1", "seq-9007199254740993123", "seq-9007199254740993124"), merged.map { it.id })
        assertEquals("mizar:compacted", merged.first().text)
    }

    @Test
    fun `folded notices land in the turn window or at the edges`() {
        fun turn(number: Int, startSeq: Long, startedAt: Long) = ConversationTurn(
            turn = number,
            prompts = listOf(
                ConversationItem.Message("u$number", ConversationItem.Role.USER, "p", startedAt),
            ),
            steps = emptyList(),
            startedAtMillis = startedAt,
            endedAtMillis = startedAt + 1_000,
            endedReason = "completed",
            startSeq = startSeq,
            endSeq = startSeq + 50,
        )
        val turns = listOf(turn(1, 100, 1_000), turn(2, 200, 2_000))
        val placement = ConversationNotices.place(
            turns,
            listOf(
                line("before", ConversationNoticeStyle.COMPACTED, seq = 50, at = 500),
                line("first", ConversationNoticeStyle.COMPACTED, seq = 150, at = 1_500),
                line("second", ConversationNoticeStyle.MODEL, model = "gpt-5", seq = 250, at = 2_500),
                line("timed", ConversationNoticeStyle.EFFORT, effort = "low", at = 2_600),
                line("floating", ConversationNoticeStyle.COMPACTED, at = null),
            ),
        )
        assertEquals(listOf("before"), placement.leading.map { it.id })
        assertEquals(listOf("first"), placement.byTurn["1"]?.map { it.id })
        assertEquals(listOf("second", "timed"), placement.byTurn["2"]?.map { it.id })
        assertEquals(listOf("floating"), placement.trailing.map { it.id })
    }
}
