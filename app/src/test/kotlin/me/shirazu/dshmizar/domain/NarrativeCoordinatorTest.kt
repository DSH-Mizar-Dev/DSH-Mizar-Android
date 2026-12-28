package me.shirazu.dshmizar.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import me.shirazu.dshmizar.UiState
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativeAnswerEvent
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativeEvent
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.NarrativeUpdateEvent
import me.shirazu.mizar.kit.PairedHost
import me.shirazu.mizar.kit.SessionMessagesResult
import me.shirazu.mizar.kit.SessionNarrativeSnapshot
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.WIRE_JSON
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Per-session narrative state: isolation, revision guards, snapshot merge, page
 * merge, answer accumulation and refresh hints.
 */
class NarrativeCoordinatorTest {

    private class Fixture(selected: String? = "s1") {
        val host = PairedHost(
            hostId = "h1",
            hostName = "Studio",
            deviceId = "d1",
            deviceToken = "t1",
        )
        val state = MutableStateFlow(UiState(selectedSessionId = selected, host = host))
        val notes = mutableListOf<String>()
        val persisted = mutableListOf<String>()
        val refreshed = mutableListOf<String>()
        val coordinator = NarrativeCoordinator(
            store = FlowStateStore(state),
            scope = CoroutineScope(Dispatchers.Unconfined),
            note = { notes += it },
            hostKey = { state.value.host?.storageKey },
            persist = { _, sessionId, segments, _ ->
                persisted += "$sessionId:${segments.map { it.segmentId }}"
            },
            scheduleRefresh = { refreshed += it },
        )

        val ui get() = state.value
    }

    private fun segment(
        id: String,
        turn: Int? = 1,
        anchor: Long? = 10,
        phase: NarrativePhase = NarrativePhase.COMPLETED,
        focus: String = "检查",
        summary: String? = "已检查",
        revision: Int = 1,
    ): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = id,
        turn = turn,
        anchorSeq = anchor,
        phase = phase,
        focus = focus,
        summary = summary,
        startedAt = 1_000L,
        endedAt = if (phase.isLive) null else 2_000L,
        items = listOf(
            NarrativeAction(
                id = "act-$id",
                kind = NarrativeActionKind.READ,
                status = NarrativeActionStatus.DONE,
                presentText = "正在读取",
                pastText = "已读取",
                startedAt = 1_000L,
                endedAt = 1_500L,
            ),
        ),
    ).let { if (revision == 1) it else it.copy(segmentId = it.segmentId) }

    private fun update(
        sessionId: String = "s1",
        revision: Int,
        segment: TurnNarrativeSegment,
        provenance: DelegationProvenance? = null,
    ) = NarrativeEvent.Update(
        NarrativeUpdateEvent(
            sessionId = sessionId,
            revision = revision,
            segment = segment,
            provenance = provenance,
        ),
    )

    private fun answer(
        sessionId: String = "s1",
        segmentId: String = "seg-1",
        delta: String,
        full: Boolean = false,
        final: Boolean = false,
    ) = NarrativeEvent.Answer(
        NarrativeAnswerEvent(
            sessionId = sessionId,
            segmentId = segmentId,
            delta = delta,
            full = full,
            final = final,
        ),
    )

    private fun provenance(caller: String = "parent") = DelegationProvenance(
        delegationId = "d1",
        route = "local",
        callerHostId = "h1",
        callerHostName = "Studio",
        callerEngine = "dsh",
        callerSessionId = caller,
    )

    @Test
    fun `switching sessions clears old rows and events stay in their own session`() {
        val f = Fixture()
        f.coordinator.onEvent(update(revision = 1, segment = segment("seg-1", focus = "第一轮")))
        assertEquals("第一轮", f.ui.narrative?.segments?.single()?.focus)

        f.state.value = f.state.value.copy(selectedSessionId = "s2")
        f.coordinator.select("s2")
        assertNull(f.ui.narrative)
        assertNull(f.ui.provenance)
        assertTrue(f.ui.notices.isEmpty())

        // A newer event for s1 arrives while s2 is open: it must not paint under s2.
        f.coordinator.onEvent(update(revision = 2, segment = segment("seg-1", focus = "第二轮")))
        assertNull(f.ui.narrative)

        // s2 has its own update; then an s1 answer must not touch s2's answers.
        f.coordinator.onEvent(update(sessionId = "s2", revision = 1, segment = segment("seg-2", focus = "s2")))
        assertEquals("seg-2", f.ui.narrative?.segments?.single()?.segmentId)
        f.coordinator.onEvent(answer(sessionId = "s1", segmentId = "seg-1", delta = "漏进来", full = true))
        assertNull(f.ui.narrative?.answers?.get("seg-1"))
        assertEquals("s2", f.ui.narrative?.sessionId)
    }

    @Test
    fun `stale revisions are dropped without publishing or refreshing`() {
        val f = Fixture()
        f.coordinator.onEvent(update(revision = 5, segment = segment("seg-1", focus = "新")))
        assertEquals("seg-1", f.ui.narrative?.segments?.single()?.segmentId)
        f.coordinator.onEvent(update(revision = 4, segment = segment("seg-1", focus = "旧")))
        assertEquals("新", f.ui.narrative?.segments?.single()?.focus)
        assertEquals(5, f.ui.narrative?.revision)
        assertTrue(f.notes.any { it.contains("stale revision") })
    }

    @Test
    fun `prime and snapshot union cached and snapshot segments, keeping active answer`() {
        val f = Fixture()
        val cached = segment("cached", turn = 1, anchor = 10, focus = "缓存")
        f.coordinator.prime("s1", listOf(cached), provenance())
        assertEquals(listOf("cached"), f.ui.narrative?.segments?.map { it.segmentId })
        assertEquals(provenance(), f.ui.provenance)

        val snapshot = SessionNarrativeSnapshot(
            sessionId = "s1",
            revision = 4,
            segments = listOf(
                segment("cached", turn = 1, anchor = 10, focus = "快照"),
                segment("fresh", turn = 2, anchor = 20, phase = NarrativePhase.RUNNING, focus = "进行中", summary = null),
            ),
            activeAnswer = NarrativeAnswerEvent(
                sessionId = "s1",
                segmentId = "fresh",
                delta = "已开始",
                full = true,
                final = false,
            ),
            provenance = provenance(caller = "other"),
        )
        f.coordinator.onEvent(NarrativeEvent.Snapshot(snapshot))

        val state = assertNotNull(f.ui.narrative).let { f.ui.narrative!! }
        assertEquals(4, state.revision)
        assertEquals(setOf("cached", "fresh"), state.segments.map { it.segmentId }.toSet())
        assertEquals("快照", state.segments.first { it.segmentId == "cached" }.focus)
        assertEquals("已开始", state.answers["fresh"]?.text)
        assertEquals("other", f.ui.provenance?.callerSessionId)
        assertTrue(f.persisted.isNotEmpty())

        // Lower snapshot revision is ignored entirely.
        f.coordinator.onEvent(
            NarrativeEvent.Snapshot(
                snapshot.copy(revision = 3, segments = listOf(segment("old", turn = 1, anchor = 1))),
            ),
        )
        assertEquals(4, f.ui.narrative?.revision)
        assertEquals("快照", f.ui.narrative?.segments?.first { it.segmentId == "cached" }?.focus)
        assertFalse(f.ui.narrative?.segments?.any { it.segmentId == "old" } == true)
    }

    @Test
    fun `pages union narratives in order and older pages keep the newer copy`() {
        val f = Fixture()
        val tail = SessionMessagesResult(
            sessionId = "s1",
            narratives = listOf(segment("seg-1", focus = "新")),
            provenance = provenance(),
            records = listOf(
                WIRE_JSON.parseToJsonElement(
                    """{"type":"notice","seq":9,"time":2000,"data":{"text":"mizar:compacted"}}""",
                ),
                WIRE_JSON.parseToJsonElement(
                    """{"type":"notice","seq":8,"time":1000,"data":{"text":"mizar:compacting"}}""",
                ),
            ),
        )
        f.coordinator.onPage("s1", tail, older = false)
        assertEquals("新", f.ui.narrative?.segments?.single { it.segmentId == "seg-1" }?.focus)
        assertEquals(1, f.ui.notices.size)
        assertEquals(ConversationNoticeStyle.COMPACTED, f.ui.notices.single().style)

        // An older page must add missing rows but not regress a newer copy of seg-1.
        f.coordinator.onPage(
            "s1",
            SessionMessagesResult(
                sessionId = "s1",
                narratives = listOf(
                    segment("seg-1", focus = "旧"),
                    segment("seg-0", turn = 0, anchor = 5, focus = "更早"),
                ),
            ),
            older = true,
        )
        assertEquals("新", f.ui.narrative?.segments?.first { it.segmentId == "seg-1" }?.focus)
        assertEquals(setOf("seg-0", "seg-1"), f.ui.narrative?.segments?.map { it.segmentId }?.toSet())
        assertEquals(provenance(), f.ui.provenance)

        // A tail page still lets a fresh copy win.
        f.coordinator.onPage(
            "s1",
            SessionMessagesResult(
                sessionId = "s1",
                narratives = listOf(segment("seg-1", focus = "更新")),
            ),
            older = false,
        )
        assertEquals("更新", f.ui.narrative?.segments?.first { it.segmentId == "seg-1" }?.focus)
    }

    @Test
    fun `answers append, a full flag replaces, and a final answer asks for a refresh`() {
        val f = Fixture()
        f.coordinator.onEvent(update(revision = 1, segment = segment("seg-1", phase = NarrativePhase.RUNNING, summary = null)))
        assertEquals(listOf("s1"), f.refreshed)

        f.coordinator.onEvent(answer(delta = "已", full = false, final = false))
        f.coordinator.onEvent(answer(delta = "修好", full = false, final = false))
        assertEquals("已修好", f.ui.narrative?.answers?.get("seg-1")?.text)
        assertEquals(1, f.refreshed.size)

        f.coordinator.onEvent(answer(delta = "最终回答", full = true, final = true))
        assertEquals("最终回答", f.ui.narrative?.answers?.get("seg-1")?.text)
        assertTrue(f.ui.narrative?.answers?.get("seg-1")?.final == true)
        assertEquals(2, f.refreshed.size)

        // A repeated final pushes text but does not ask for another refresh.
        f.coordinator.onEvent(answer(delta = "最终回答！", full = true, final = true))
        assertEquals("最终回答！", f.ui.narrative?.answers?.get("seg-1")?.text)
        assertEquals(2, f.refreshed.size)

        // Settling the segment refreshes the log again.
        f.coordinator.onEvent(
            update(
                revision = 2,
                segment = segment("seg-1", phase = NarrativePhase.COMPLETED, focus = "完成", summary = "完成了"),
            ),
        )
        assertEquals(3, f.refreshed.size)
    }

    @Test
    fun `cache page show feeds narrative and notices through conversation coordinator`() {
        val f = Fixture()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val conversation = ConversationCoordinator(
            store = FlowStateStore(f.state),
            scope = scope,
            note = {},
            describe = { it.message ?: "error" },
            epoch = { 1 },
            link = { null },
            applyStats = {},
            recordPage = { _, _, _ -> },
            recordStats = { _, _, _ -> },
            stashProjection = { _, _, _ -> null },
            onPageNarrative = { sessionId, page, older -> f.coordinator.onPage(sessionId, page, older) },
        )
        val cached = SessionMessagesResult(
            sessionId = "s1",
            narratives = listOf(segment("seg-cache", focus = "缓存过程")),
            provenance = provenance(),
            records = listOf(
                ConversationItem.Message(
                    id = "seq-1",
                    role = ConversationItem.Role.USER,
                    text = "你好",
                    atMillis = 1_000L,
                ).let {
                    WIRE_JSON.parseToJsonElement(
                        """{"type":"user/message","seq":1,"time":1000,"data":{"source":{"kind":"user"},"message":{"content":[{"type":"text","text":"你好"}]}}}""",
                    )
                },
                WIRE_JSON.parseToJsonElement(
                    """{"type":"notice","seq":2,"time":1200,"data":{"text":"mizar:model:gpt-5"}}""",
                ),
            ),
        )
        conversation.show(cached, "s1")

        assertEquals("缓存过程", f.ui.narrative?.segments?.single()?.focus)
        assertEquals(provenance(), f.ui.provenance)
        assertEquals(1, f.ui.notices.size)
        assertEquals("gpt-5", f.ui.notices.single().model)
        assertEquals(1, f.ui.conversation.size)
        assertEquals(1, f.ui.turns.size)
    }
}
