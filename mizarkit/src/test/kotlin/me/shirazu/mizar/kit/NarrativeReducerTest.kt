package me.shirazu.mizar.kit

import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The narrative wire and the reductions that hang a process row under a prompt.
 *
 * Ported from iOS `NarrativeReducerTests.swift`.
 */
class NarrativeReducerTest {

    private fun json(text: String) = WIRE_JSON.parseToJsonElement(text)

    private inline fun <reified T> decodeJson(text: String): T =
        WIRE_JSON.decodeFromString(text)

    @Test
    fun `nullable lineage fields decode, and a missing archived flag is false`() {
        val target = decodeJson<DelegationTarget>(
            """{"delegationId":"d1","route":"local","targetHostId":null,"targetHostName":"这台手机","targetEngine":"local","targetSessionId":"s2"}""",
        )
        assertNull(target.targetHostId)
        assertFalse(target.archived)

        val omittedHost = decodeJson<DelegationTarget>(
            """{"delegationId":"d1","route":"local","targetHostName":"这台手机","targetEngine":"local","targetSessionId":"s2","archived":true}""",
        )
        assertNull(omittedHost.targetHostId)
        assertTrue(omittedHost.archived)

        val provenance = decodeJson<DelegationProvenance>(
            """{"delegationId":"d1","route":"local","callerHostId":"h","callerHostName":"phone","callerEngine":"local","callerSessionId":"s","callerTitle":null}""",
        )
        assertNull(provenance.callerTitle)
        assertNull(provenance.promptPreview)
    }

    @Test
    fun `a segment may omit its turn and anchor, and an answer full flag is a bool`() {
        val segment = decodeJson<TurnNarrativeSegment>(
            """{"segmentId":"seg","phase":"starting","focus":"正在理解你的请求…","startedAt":10,"turn":null}""",
        )
        assertNull(segment.turn)
        assertNull(segment.anchorSeq)
        assertTrue(segment.items.isEmpty())
        assertTrue(segment.isLive)

        val appended = decodeJson<NarrativeAnswerEvent>(
            """{"sessionId":"s","segmentId":"seg","delta":"已","full":false,"final":false}""",
        )
        assertFalse(appended.full)
        assertFalse(appended.final)
        assertNull(appended.turn)
        assertEquals("已", appended.delta)

        val replaced = decodeJson<NarrativeAnswerEvent>(
            """{"sessionId":"s","segmentId":"seg","turn":2,"delta":"全部","full":true,"final":true}""",
        )
        assertTrue(replaced.full)
        assertTrue(replaced.final)
        assertEquals(2, replaced.turn)

        val missingFlag = decodeJson<NarrativeAnswerEvent>(
            """{"sessionId":"s","segmentId":"seg","delta":"keep","final":true}""",
        )
        assertFalse(missingFlag.full)
        assertTrue(missingFlag.final)
        assertEquals("keep", missingFlag.delta)

        val nullFlag = decodeJson<NarrativeAnswerEvent>(
            """{"sessionId":"s","segmentId":"seg","delta":"keep","full":null,"final":null}""",
        )
        assertFalse(nullFlag.full)
        assertFalse(nullFlag.final)

        // A host that still puts the whole answer in a string `full` is one replacement.
        val legacy = decodeJson<NarrativeAnswerEvent>(
            """{"sessionId":"s","segmentId":"seg","delta":"old","full":"replacement text","final":false}""",
        )
        assertTrue(legacy.full)
        assertEquals("replacement text", legacy.delta)

        val emptyString = decodeJson<NarrativeAnswerEvent>(
            """{"sessionId":"s","segmentId":"seg","delta":"keep","full":"","final":false}""",
        )
        assertFalse(emptyString.full)
        assertEquals("keep", emptyString.delta)

        val encoded = json(WIRE_JSON.encodeToString(NarrativeAnswerEvent("s", "seg", delta = "x", full = true, final = false)))
        assertEquals(true, encoded["full"].boolValue())
        assertEquals(false, encoded["final"].boolValue())
    }

    @Test
    fun `unknown phase kind and status degrade and unknown fields are ignored`() {
        val snapshot = NarrativeJson.snapshot(
            json(
                """{"sessionId":"s","revision":2,"futureTop":123,
                    "segments":[{"segmentId":"seg","phase":"teleporting","focus":"x","startedAt":1,
                      "futureSegment":{"a":1},
                      "items":[
                        {"id":"a","kind":"telepathy","status":"unknown","presentText":"p","pastText":"q","futureAction":true},
                        {"id":"b","presentText":"defaulted fields","futureChild":[{"x":1}]}
                      ]}],
                    "activeAnswer":{"segmentId":"seg","text":"whole","final":false,"futureAnswer":1}}""",
            ),
        )
        val value = assertNotNull(snapshot)
        assertEquals(2, value.revision)
        val segment = value.segments.single()
        assertEquals(NarrativePhase.RUNNING, segment.phase)
        assertTrue(segment.isLive)
        val unknownAction = segment.items[0]
        assertEquals(NarrativeActionKind.TOOL, unknownAction.kind)
        assertEquals(NarrativeActionStatus.DONE, unknownAction.status)
        assertTrue(unknownAction.isSettled)
        val defaulted = segment.items[1]
        assertEquals(NarrativeActionKind.TOOL, defaulted.kind)
        assertEquals(NarrativeActionStatus.DONE, defaulted.status)
        assertEquals("defaulted fields", defaulted.presentText)
        assertEquals("", defaulted.pastText)
        assertTrue(defaulted.children.isEmpty())
        assertEquals("whole", value.activeAnswer?.delta)
        assertTrue(value.activeAnswer?.full == true)

        // An unknown wire event name is not a narrative event.
        assertNull(NarrativeReducer.decode("narrative.future", json("{}")))
    }

    @Test
    fun `answer events append, then a full flag replaces, and the wrong session is ignored`() {
        val store = NarrativeStore("s")
        val value = json("""{"sessionId":"s","segmentId":"seg","delta":"已","full":false,"final":false}""")
        store.apply(assertNotNull(NarrativeReducer.decode("narrative.answer", value)))
        store.apply(
            NarrativeEvent.Answer(
                NarrativeAnswerEvent(sessionId = "s", segmentId = "seg", delta = "修好", full = false, final = false),
            ),
        )
        assertEquals("已修好", store.state.answers["seg"]?.text)
        assertFalse(store.state.answers["seg"]!!.final)

        store.apply(
            NarrativeEvent.Answer(
                NarrativeAnswerEvent(sessionId = "s", segmentId = "seg", delta = "全部替换", full = true, final = true),
            ),
        )
        assertEquals("全部替换", store.state.answers["seg"]?.text)
        assertTrue(store.state.answers["seg"]!!.final)

        store.apply(
            NarrativeEvent.Answer(
                NarrativeAnswerEvent(sessionId = "other", segmentId = "seg", delta = "no", full = true, final = true),
            ),
        )
        assertEquals("全部替换", store.state.answers["seg"]?.text)
    }

    @Test
    fun `a desktop snapshot answer uses text and borrows the outer session id`() {
        val snapshot = decodeJson<SessionNarrativeSnapshot>(
            """{"sessionId":"sess-rust","revision":4,"segments":[{"segmentId":"seg","phase":"running","focus":"正在写回复","startedAt":10}],"activeAnswer":{"segmentId":"seg","turn":4,"text":"修好了","final":false}}""",
        )
        val answer = assertNotNull(snapshot.activeAnswer)
        assertEquals("sess-rust", answer.sessionId)
        assertEquals("seg", answer.segmentId)
        assertEquals(4, answer.turn)
        assertEquals("修好了", answer.delta)
        assertTrue(answer.full)
        assertFalse(answer.final)
        assertEquals(1, snapshot.segments.size)
    }

    @Test
    fun `dance B keeps a short batch in its original order and sinks running rows`() {
        // `c` finishes before `b`, inside the same short window, and they overlapped.
        // The drawer must not jump `c` above `b`: the batch keeps input order.
        val a = row("a", status = NarrativeActionStatus.DONE, started = 100, ended = 1_000)
        val b = row("b", status = NarrativeActionStatus.DONE, started = 2_000, ended = 2_300)
        val c = row("c", status = NarrativeActionStatus.DONE, started = 2_100, ended = 2_200)
        val newer = row("newer", status = NarrativeActionStatus.RUNNING, started = 4_000, ended = null, target = "newer.swift")
        val older = row("older", status = NarrativeActionStatus.RUNNING, started = 2_500, ended = null, target = "older.swift")

        val flow = NarrativeFlow.partition(listOf(a, b, c, newer, older))

        assertEquals(listOf("a", "b", "c"), flow.completedFlow.map { it.id })
        assertEquals(listOf("older", "newer"), flow.activeCluster.map { it.id })
        assertEquals(listOf("a", "b", "c", "older", "newer"), flow.all.map { it.id })
    }

    @Test
    fun `same-target reads collapse, and remote, subagent, and delegated rows do not`() {
        val delegated = DelegationTarget(
            delegationId = "d1",
            route = "local",
            targetHostId = null,
            targetHostName = "这台手机",
            targetEngine = "local",
            targetSessionId = "child",
            archived = false,
        )
        val merged = NarrativeFlow.coalesce(
            listOf(
                row("1", status = NarrativeActionStatus.DONE, started = 1, ended = 2),
                row("2", status = NarrativeActionStatus.DONE, started = 3, ended = 4),
                row("3", status = NarrativeActionStatus.DONE, started = 5, ended = 6, kind = NarrativeActionKind.REMOTE),
                row("4", status = NarrativeActionStatus.DONE, started = 7, ended = 8, kind = NarrativeActionKind.SUBAGENT),
                row("5", status = NarrativeActionStatus.DONE, started = 9, ended = 10, delegation = delegated),
            ),
        )

        assertEquals(
            listOf(
                NarrativeActionKind.GROUP,
                NarrativeActionKind.REMOTE,
                NarrativeActionKind.SUBAGENT,
                NarrativeActionKind.READ,
            ),
            merged.map { it.kind },
        )
        assertEquals("group:1+2", merged[0].id)
        assertEquals(listOf("1", "2"), merged[0].children.map { it.id })
        assertEquals("正在多处查阅 AppModel.swift（2 处）", merged[0].presentText)
        assertEquals("已查阅 AppModel.swift（2 处）", merged[0].pastText)
    }

    @Test
    fun `an older revision is ignored, and the same segment wakes in place`() {
        val store = NarrativeStore("s")
        val done = segment(
            "same",
            phase = NarrativePhase.COMPLETED,
            anchor = 10,
            items = listOf(row("1", status = NarrativeActionStatus.DONE, started = 1, ended = 2)),
        )
        store.apply(NarrativeEvent.Update(NarrativeUpdateEvent("s", 2, done)))
        val live = segment(
            "same",
            phase = NarrativePhase.RUNNING,
            anchor = 10,
            items = listOf(row("2", status = NarrativeActionStatus.RUNNING, started = 9, ended = null)),
        )
        store.apply(NarrativeEvent.Update(NarrativeUpdateEvent("s", 3, live)))

        assertEquals(1, store.state.segments.size)
        assertTrue(store.state.segments[0].isLive)
        assertEquals(listOf("2"), store.state.segments[0].items.map { it.id })

        store.apply(NarrativeEvent.Update(NarrativeUpdateEvent("s", 1, done)))
        assertEquals(3, store.state.revision)
        assertTrue(store.state.segments[0].isLive)
        assertEquals(listOf("2"), store.state.segments[0].items.map { it.id })

        // Same revision is accepted (>=), a different session is ignored.
        val sameRevision = live.copy(focus = "updated")
        store.apply(NarrativeEvent.Update(NarrativeUpdateEvent("s", 3, sameRevision)))
        assertEquals("updated", store.state.segments[0].focus)
        store.apply(NarrativeEvent.Update(NarrativeUpdateEvent("other", 99, live.copy(focus = "wrong"))))
        assertEquals("updated", store.state.segments[0].focus)
        assertEquals(3, store.state.revision)
    }

    @Test
    fun `snapshot replaces segments in reading order and applies its active answer`() {
        val store = NarrativeStore(
            NarrativeState(
                sessionId = "s",
                revision = 4,
                segments = listOf(segment("old", NarrativePhase.COMPLETED, anchor = 1)),
                answers = mapOf("old" to NarrativeAnswerState("old", text = "old answer", final = true)),
            ),
        )
        val snapshot = SessionNarrativeSnapshot(
            sessionId = "s",
            revision = 5,
            segments = listOf(
                segment("late", NarrativePhase.RUNNING, anchor = 30),
                segment("early", NarrativePhase.COMPLETED, anchor = 10),
            ),
            activeAnswer = NarrativeAnswerEvent("s", "late", delta = "stream", full = true, final = false),
            provenance = DelegationProvenance("d", "remote", "h", "mac", "dsh", "parent"),
        )
        store.apply(NarrativeEvent.Snapshot(snapshot))
        assertEquals(5, store.state.revision)
        assertEquals(listOf("early", "late"), store.state.segments.map { it.segmentId })
        assertEquals("stream", store.state.answers["late"]?.text)
        assertEquals("old answer", store.state.answers["old"]?.text)
        assertEquals("parent", store.state.provenance?.callerSessionId)

        // Older snapshot revision is ignored.
        store.apply(NarrativeEvent.Snapshot(snapshot.copy(revision = 4, segments = emptyList())))
        assertEquals(listOf("early", "late"), store.state.segments.map { it.segmentId })
    }

    @Test
    fun `steer splits one turn by anchor, and an unanchored segment stays on the open tail`() {
        val early = segment("early", phase = NarrativePhase.COMPLETED, turn = 4, anchor = 10)
        val late = segment("late", phase = NarrativePhase.RUNNING, turn = 4, anchor = 40)
        val open = segment("open", phase = NarrativePhase.STARTING, turn = 4, anchor = null)
        val all = listOf(late, open, early)

        assertEquals(
            listOf("early"),
            NarrativeFlow.segments(anchorSeq = 10, nextAnchorSeq = 40, inSegments = all).map { it.segmentId },
        )
        assertEquals(
            listOf("late", "open"),
            NarrativeFlow.segments(anchorSeq = 40, nextAnchorSeq = null, inSegments = all).map { it.segmentId },
        )
        assertTrue(NarrativeFlow.segments(anchorSeq = null, nextAnchorSeq = null, inSegments = all).isEmpty())

        val ordered = NarrativeState(sessionId = "s", segments = all).orderedSegments
        assertEquals(listOf("early", "late", "open"), ordered.map { it.segmentId })
    }

    @Test
    fun `union lets fresh win by segment id and keeps first-seen order`() {
        val a = segment("a", NarrativePhase.COMPLETED, anchor = 1, focus = "old-a")
        val b = segment("b", NarrativePhase.COMPLETED, anchor = 2)
        val aFresh = segment("a", NarrativePhase.COMPLETED, anchor = 1, focus = "new-a")
        val c = segment("c", NarrativePhase.RUNNING, anchor = 3)

        assertNull(NarrativeFlow.union(null, null))
        assertEquals(
            listOf("a", "b"),
            NarrativeFlow.union(listOf(a, b), null)?.map { it.segmentId },
        )
        assertEquals("old-a", NarrativeFlow.union(listOf(a, b), null)?.first()?.focus)
        val union = assertNotNull(NarrativeFlow.union(listOf(a, b), listOf(aFresh, c)))
        assertEquals(listOf("a", "b", "c"), union.map { it.segmentId })
        assertEquals("new-a", union[0].focus)
        assertEquals(emptyList(), NarrativeFlow.union(null, emptyList()))
    }

    @Test
    fun `markLinkInterrupted marks live segments and leaves settled ones alone`() {
        val live = segment("live", NarrativePhase.RUNNING, anchor = 1, focus = "working")
        val waiting = segment("waiting", NarrativePhase.WAITING_USER, anchor = 2)
        val done = segment("done", NarrativePhase.COMPLETED, anchor = 3, focus = "finished")
        val state = NarrativeState(sessionId = "s", segments = listOf(live, waiting, done))
        val next = NarrativeReducer.markLinkInterrupted(state, focus = "连接已断开")
        assertEquals(NarrativePhase.INTERRUPTED, next.segments[0].phase)
        assertEquals("连接已断开", next.segments[0].focus)
        assertEquals(NarrativePhase.INTERRUPTED, next.segments[1].phase)
        assertEquals("连接已断开", next.segments[1].focus)
        assertEquals(NarrativePhase.COMPLETED, next.segments[2].phase)
        assertEquals("finished", next.segments[2].focus)

        val store = NarrativeStore(state)
        store.markLinkInterrupted("")
        assertEquals("working", store.state.segments[0].focus)
    }

    @Test
    fun `a truncated narrative answer is a prefix of the longer history, and equal or unrelated text is not`() {
        val history = "截至 **22:53 CST**：完整425字回复..."
        assertTrue(NarrativeFlow.isTruncatedPrefix("截至 **22:53", history))
        assertTrue(NarrativeFlow.isTruncatedPrefix("  截至 **22:53\n", history))
        assertFalse(NarrativeFlow.isTruncatedPrefix(history, history))
        assertFalse(NarrativeFlow.isTruncatedPrefix("完全不同的回复", history))
        assertFalse(NarrativeFlow.isTruncatedPrefix("   ", history))
        assertFalse(NarrativeFlow.isTruncatedPrefix("截至 **22:53", " \n"))
    }

    @Test
    fun `assistant visibility keeps earlier stages and pairs a live answer only with its matching message`() {
        val first = segment("seg-0", NarrativePhase.COMPLETED, turn = 1, anchor = 100)
        val running = segment("seg-1", NarrativePhase.RUNNING, turn = 1, anchor = 160)
        val noAnswer = NarrativeFlow.assistantContentVisibility(
            entries = listOf(
                NarrativeFlow.AssistantContentEntry.User,
                NarrativeFlow.AssistantContentEntry.Segment(first, answerText = null),
                NarrativeFlow.AssistantContentEntry.Message("assistant-1", 150, "阶段一已完成"),
                NarrativeFlow.AssistantContentEntry.Segment(running, answerText = null),
            ),
        )
        assertTrue(noAnswer.hiddenMessageIds.isEmpty())
        assertTrue(noAnswer.hiddenAnswerSegmentIds.isEmpty())

        val streaming = NarrativeFlow.assistantContentVisibility(
            entries = listOf(
                NarrativeFlow.AssistantContentEntry.User,
                NarrativeFlow.AssistantContentEntry.Segment(first, answerText = null),
                NarrativeFlow.AssistantContentEntry.Message("assistant-1", 150, "阶段一已完成"),
                NarrativeFlow.AssistantContentEntry.Segment(running, answerText = "正在整理最终回复"),
                NarrativeFlow.AssistantContentEntry.Message("assistant-2", 200, "正在整理最终回复"),
            ),
        )
        assertEquals(setOf("assistant-2"), streaming.hiddenMessageIds)
        assertTrue(streaming.hiddenAnswerSegmentIds.isEmpty())
    }

    @Test
    fun `assistant visibility matches one exact message in a run or all messages matching the joined answer`() {
        val segment = segment("seg", NarrativePhase.COMPLETED, turn = 1, anchor = 100)
        val exactSecond = NarrativeFlow.assistantContentVisibility(
            entries = listOf(
                NarrativeFlow.AssistantContentEntry.User,
                NarrativeFlow.AssistantContentEntry.Segment(segment, "第二条完整答复"),
                NarrativeFlow.AssistantContentEntry.Message("assistant-1", 120, "阶段汇报"),
                NarrativeFlow.AssistantContentEntry.Message("assistant-2", 130, "第二条完整答复"),
            ),
        )
        assertEquals(setOf("assistant-2"), exactSecond.hiddenMessageIds)
        assertTrue(exactSecond.hiddenAnswerSegmentIds.isEmpty())

        val joined = NarrativeFlow.assistantContentVisibility(
            entries = listOf(
                NarrativeFlow.AssistantContentEntry.User,
                NarrativeFlow.AssistantContentEntry.Segment(segment, "第一段正文\n第二段正文"),
                NarrativeFlow.AssistantContentEntry.Message("assistant-3", 120, "第一段正文"),
                NarrativeFlow.AssistantContentEntry.Message("assistant-4", 130, "第二段正文"),
            ),
        )
        assertEquals(setOf("assistant-3", "assistant-4"), joined.hiddenMessageIds)
        assertTrue(joined.hiddenAnswerSegmentIds.isEmpty())
    }

    @Test
    fun `assistant visibility hides an opening answer repeated below its tool`() {
        val visibility = NarrativeFlow.assistantContentVisibility(
            entries = listOf(
                NarrativeFlow.AssistantContentEntry.User,
                NarrativeFlow.AssistantContentEntry.Message("assistant-0", 110, "  先看一下。  "),
                NarrativeFlow.AssistantContentEntry.Segment(
                    segment("seg-0", NarrativePhase.RUNNING, turn = 1, anchor = 120),
                    answerText = "先看一下。",
                ),
                NarrativeFlow.AssistantContentEntry.Message("assistant-1", 180, "接下来处理。"),
            ),
        )

        assertTrue(visibility.hiddenMessageIds.isEmpty())
        assertEquals(setOf("seg-0"), visibility.hiddenAnswerSegmentIds)
    }

    @Test
    fun `an old unanchored segment does not claim turn 45, and a live local pending row does`() {
        val turnStarted = 1_700_000_000_000L
        val turn6 = TurnNarrativeSegment(
            segmentId = "turn-6-seg-2",
            turn = 6,
            anchorSeq = null,
            phase = NarrativePhase.INTERRUPTED,
            focus = "已先处理 2 项",
            startedAt = turnStarted - 3 * 3_600_000L,
        )
        val turn8 = TurnNarrativeSegment(
            segmentId = "turn-8-seg-1",
            turn = 8,
            anchorSeq = null,
            phase = NarrativePhase.INTERRUPTED,
            focus = "已先处理 56 项",
            startedAt = turnStarted - 10 * 3_600_000L,
        )
        val pending = TurnNarrativeSegment(
            segmentId = "local-pending-0000001700000005000",
            phase = NarrativePhase.STARTING,
            focus = "Understanding your request…",
            startedAt = turnStarted + 5,
        )
        val ancientUntagged = TurnNarrativeSegment(
            segmentId = "turn-old-seg-0",
            phase = NarrativePhase.INTERRUPTED,
            focus = "已先处理 56 项",
            startedAt = turnStarted - 10 * 3_600_000L,
        )
        assertFalse(NarrativeFlow.claimsUnanchored(turn6, forTurn = 45, turnStartedAtMillis = turnStarted))
        assertFalse(NarrativeFlow.claimsUnanchored(turn8, forTurn = 45, turnStartedAtMillis = turnStarted))
        assertTrue(NarrativeFlow.claimsUnanchored(pending, forTurn = 45, turnStartedAtMillis = turnStarted))
        assertFalse(NarrativeFlow.claimsUnanchored(ancientUntagged, forTurn = 45, turnStartedAtMillis = turnStarted))
    }

    @Test
    fun `a zombie running segment does not keep the session live after turn 45 has ended`() {
        val ended = 1_700_000_000_000L
        val latest = ConversationTurn(
            turn = 45,
            prompts = emptyList(),
            steps = emptyList(),
            startedAtMillis = ended - 30_000,
            endedAtMillis = ended,
            endedReason = "completed",
            startSeq = 900,
            endSeq = 950,
        )
        val zombie = TurnNarrativeSegment(
            segmentId = "turn-9-seg-0",
            turn = 9,
            anchorSeq = 100,
            phase = NarrativePhase.RUNNING,
            focus = "仍在跑",
            startedAt = ended - 10 * 3_600_000L,
        )
        val completed = TurnNarrativeSegment(
            segmentId = "turn-45-seg-0",
            turn = 45,
            anchorSeq = 900,
            phase = NarrativePhase.COMPLETED,
            focus = "已完成",
            summary = "完成",
            startedAt = ended - 20_000,
            endedAt = ended,
        )
        val sessionId = "ses_d67391b83ffddal2IkO4E8AvG9"
        val stale = NarrativeState(sessionId = sessionId, segments = listOf(zombie, completed))
        assertFalse(NarrativeFlow.isSessionLive(stale, latestTurn = latest, sessionRunning = false))

        val running = TurnNarrativeSegment(
            segmentId = "turn-45-seg-0",
            turn = 45,
            anchorSeq = 900,
            phase = NarrativePhase.RUNNING,
            focus = "正在写回复",
            startedAt = ended - 5_000,
        )
        val liveTurn = NarrativeState(sessionId = sessionId, segments = listOf(zombie, running))
        assertTrue(NarrativeFlow.isSessionLive(liveTurn, latestTurn = latest, sessionRunning = false))

        val pending = TurnNarrativeSegment(
            segmentId = "local-pending-0000001700000002000",
            phase = NarrativePhase.STARTING,
            focus = "Understanding your request…",
            startedAt = ended + 2,
        )
        val justSent = NarrativeState(sessionId = sessionId, segments = listOf(zombie, completed, pending))
        assertTrue(NarrativeFlow.isSessionLive(justSent, latestTurn = latest, sessionRunning = false))
        assertTrue(NarrativeFlow.isSessionLive(stale, latestTurn = latest, sessionRunning = true))
        // Without a finished turn to contradict it, a live row is still read as live.
        assertTrue(NarrativeFlow.isSessionLive(stale, latestTurn = null, sessionRunning = null))
    }

    @Test
    fun `models and nested narrative fields round-trip through kotlinx serialization`() {
        val delegated = DelegationTarget(
            delegationId = "d1",
            route = "remote",
            targetHostId = null,
            targetHostName = "这台手机",
            targetEngine = "opencode",
            targetSessionId = "child",
        )
        val provenance = DelegationProvenance(
            delegationId = "d1",
            route = "remote",
            callerHostId = "h",
            callerHostName = "phone",
            callerEngine = "dsh",
            callerSessionId = "parent",
        )
        val grandchild = row("grandchild", NarrativeActionStatus.DONE, 3, 4)
        val child = row("child", NarrativeActionStatus.DONE, 2, 3, delegation = delegated)
            .copy(children = listOf(grandchild))
        val action = row(
            "grouped",
            NarrativeActionStatus.FAILED,
            1,
            4,
            kind = NarrativeActionKind.GROUP,
        ).copy(
            filePath = "src/App.kt",
            addedLines = 12,
            deletedLines = 3,
            children = listOf(child),
        )
        val segment = TurnNarrativeSegment(
            segmentId = "seg",
            turn = 3,
            anchorSeq = 1_798_016_797_914_000_001,
            phase = NarrativePhase.WAITING_APPROVAL,
            focus = "等待批准",
            summary = "完成",
            startedAt = 10,
            endedAt = 20,
            thinking = NarrativeThinking(active = false, startedAt = 11, elapsedMs = 5),
            items = listOf(action),
        )
        val snapshot = SessionNarrativeSnapshot(
            sessionId = "s",
            revision = 7,
            segments = listOf(segment),
            activeAnswer = NarrativeAnswerEvent("s", "seg", 3, "text", full = false, final = false),
            provenance = provenance,
        )
        val text = WIRE_JSON.encodeToString(snapshot)
        val back = WIRE_JSON.decodeFromString<SessionNarrativeSnapshot>(text)
        assertEquals(snapshot, back)
        val raw = json(text)
        val encodedSegment = raw["segments"].arrayValue()!!.single()
        assertEquals("1798016797914000001", encodedSegment["anchorSeq"].toString())
        val encodedAction = encodedSegment["items"].arrayValue()!!.single()
        val encodedChild = encodedAction["children"].arrayValue()!!.single()
        assertEquals("remote", encodedChild["delegation"]["route"].stringValue())
        assertEquals(
            "grandchild",
            encodedChild["children"].arrayValue()!!.single()["id"].stringValue(),
        )

        val state = NarrativeState(
            sessionId = "s",
            revision = 7,
            segments = listOf(segment),
            answers = mapOf("seg" to NarrativeAnswerState("seg", 3, "text", final = false)),
            provenance = provenance,
        )
        assertEquals(state, WIRE_JSON.decodeFromString<NarrativeState>(WIRE_JSON.encodeToString(state)))
    }

    @Test
    fun `session messages decodes narratives and provenance from real JSON`() {
        val page = decodeJson<SessionMessagesResult>(
            """
            {"sessionId":"s","asOfSeq":1798025100803000001,"hasMore":false,"records":[],
             "narratives":[{"segmentId":"seg","phase":"completed","focus":"已完成",
               "startedAt":1,"anchorSeq":1798016797914000001,
               "items":[{"id":"a","kind":"write","status":"done","presentText":"p","pastText":"q",
                 "filePath":"src/App.kt","children":[
                   {"id":"b","kind":"edit","status":"done","presentText":"p2","pastText":"q2"}]}]}],
             "provenance":{"delegationId":"d1","route":"local","callerHostId":"h",
               "callerHostName":"phone","callerEngine":"local","callerSessionId":"parent"}}
            """.trimIndent(),
        )
        assertEquals(1_798_025_100_803_000_001L, page.asOfSeq)
        val segment = assertNotNull(page.narratives?.single())
        assertEquals(1_798_016_797_914_000_001L, segment.anchorSeq)
        assertEquals("src/App.kt", segment.items.single().filePath)
        assertEquals("b", segment.items.single().children.single().id)
        assertEquals("parent", page.provenance?.callerSessionId)
        assertNull(page.provenance?.callerTitle)
    }

    private fun row(
        id: String,
        status: NarrativeActionStatus,
        started: Long,
        ended: Long?,
        target: String = "AppModel.swift",
        kind: NarrativeActionKind = NarrativeActionKind.READ,
        delegation: DelegationTarget? = null,
    ): NarrativeAction = NarrativeAction(
        id = id,
        kind = kind,
        status = status,
        presentText = "正在分析 $target",
        pastText = "已分析 $target",
        target = target,
        fileExt = "swift",
        startedAt = started,
        endedAt = ended,
        delegation = delegation,
    )

    private fun segment(
        id: String,
        phase: NarrativePhase,
        turn: Int? = null,
        anchor: Long?,
        focus: String = "正在查阅源代码",
        items: List<NarrativeAction> = emptyList(),
    ): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = id,
        turn = turn,
        anchorSeq = anchor,
        phase = phase,
        focus = focus,
        startedAt = 1,
        items = items,
    )
}
