package me.shirazu.dshmizar.ui.conversation

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.shirazu.dshmizar.Phase
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.domain.ConversationNoticeLine
import me.shirazu.dshmizar.domain.ConversationNotices
import me.shirazu.dshmizar.domain.LiveTurnView
import me.shirazu.dshmizar.domain.toUi
import me.shirazu.dshmizar.ui.MizarTheme
import me.shirazu.dshmizar.ui.design.LocalReduceMotion
import me.shirazu.dshmizar.ui.design.LocalSlowTypewriter
import me.shirazu.mizar.kit.Conversation
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativeEvent
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeReducer
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.NarrativeThinking
import me.shirazu.mizar.kit.SessionMessagesResult
import me.shirazu.mizar.kit.SessionNarrativeSnapshot
import me.shirazu.mizar.kit.SessionState
import me.shirazu.mizar.kit.StateFrame
import me.shirazu.mizar.kit.StateFrameFlags
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.TurnStream
import me.shirazu.mizar.kit.WIRE_JSON
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The narrative.v1 conversation surface: process rows and drawers, direct answer
 * text, history reopen, legacy stream suppression and notice separators.
 *
 * Everything is rendered through the real [ConversationList] / [NarrativeSegmentColumn]
 * composables with a plain [UiState]; no view model, socket or network is involved.
 */
@RunWith(AndroidJUnit4::class)
class NarrativeConversationUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun action(
        id: String,
        kind: NarrativeActionKind,
        status: NarrativeActionStatus,
        present: String = "",
        past: String = "",
        target: String? = null,
        startedAt: Long? = null,
        endedAt: Long? = null,
        longRunning: Boolean = false,
        children: List<NarrativeAction> = emptyList(),
    ): NarrativeAction = NarrativeAction(
        id = id,
        kind = kind,
        status = status,
        presentText = present,
        pastText = past,
        target = target,
        startedAt = startedAt,
        endedAt = endedAt,
        longRunning = longRunning,
        children = children,
    )

    private fun segment(
        id: String,
        turn: Int? = 1,
        anchorSeq: Long? = 10L,
        phase: NarrativePhase = NarrativePhase.COMPLETED,
        focus: String = "正在检查",
        summary: String? = "已检查",
        startedAt: Long = 1_000L,
        endedAt: Long? = 2_000L,
        thinking: NarrativeThinking? = null,
        items: List<NarrativeAction> = emptyList(),
    ): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = id,
        turn = turn,
        anchorSeq = anchorSeq,
        phase = phase,
        focus = focus,
        summary = summary,
        startedAt = startedAt,
        endedAt = endedAt,
        thinking = thinking,
        items = items,
    )

    private fun uiState(
        turns: List<ConversationTurn> = emptyList(),
        conversation: List<ConversationItem> = turns.flatMap { it.items },
        narrative: NarrativeState? = null,
        notices: List<ConversationNoticeLine> = emptyList(),
    ): UiState = UiState(
        phase = Phase.READY,
        selectedSessionId = "session-narrative",
        turns = turns,
        conversation = conversation,
        narrative = narrative,
        notices = notices,
        exhausted = true,
    )

    private fun renderConversation(
        state: UiState,
        liveTurn: LiveTurnView? = null,
        slowTypewriter: Boolean = false,
    ) {
        rule.setContent {
            MizarTheme {
                CompositionLocalProvider(
                    LocalSlowTypewriter provides slowTypewriter,
                    LocalReduceMotion provides true,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        ConversationList(
                            state = state,
                            listState = rememberLazyListState(),
                            now = 4_000L,
                            onLoadOlder = {},
                            onCopy = {},
                            onRetry = {},
                            liveTurn = liveTurn,
                            narrative = state.narrative,
                            provenance = state.provenance,
                            notices = state.notices,
                        )
                    }
                }
            }
        }
    }

    private fun runningLiveView(): LiveTurnView {
        val stream = TurnStream()
        stream.apply(StateFrame(SessionState.THINKING, interval = 1))
        stream.apply(
            StateFrame(
                state = SessionState.STREAM_FINAL,
                interval = 2,
                flags = StateFrameFlags.SNAPSHOT or StateFrameFlags.APPEND,
                text = "旧状态通道答案",
            ),
        )
        return stream.snapshot().toUi(
            sessionId = "session-narrative",
            startedAtMillis = 1_000L,
            running = true,
            typing = false,
        )
    }

    private fun noticeRecord(seq: Long, at: Long, text: String): JsonElement =
        buildJsonObject {
            put("type", "notice")
            put("seq", seq)
            put("time", at)
            put("data", buildJsonObject { put("text", text) })
        }

    @Test
    fun processRowShowsRunningFocusAndSettledSummaryWithDuration() {
        val running = segment(
            id = "seg-running",
            turn = null,
            anchorSeq = null,
            phase = NarrativePhase.RUNNING,
            focus = "正在检查配对码归一化逻辑",
            summary = null,
            startedAt = 1_000L,
            endedAt = null,
        )
        val settled = segment(
            id = "seg-settled",
            turn = 1,
            anchorSeq = 10L,
            phase = NarrativePhase.COMPLETED,
            focus = "准备修复",
            summary = "已修复配对码归一化",
            startedAt = 1_000L,
            endedAt = 5_000L,
        )
        rule.setContent {
            MizarTheme {
                CompositionLocalProvider(LocalReduceMotion provides true) {
                    Box(Modifier.fillMaxSize().padding(16.dp)) {
                        NarrativeSegmentColumn(
                            segments = listOf(running, settled),
                            answers = emptyMap(),
                            now = 4_000L,
                        )
                    }
                }
            }
        }

        rule.onNodeWithTag("narrative.process.seg-running").assertIsDisplayed()
        rule.onNodeWithText("正在检查配对码归一化逻辑").assertIsDisplayed()
        rule.onNodeWithTag("narrative.process.seg-settled").assertIsDisplayed()
        rule.onNodeWithText("已修复配对码归一化").assertIsDisplayed()
        // A settled row reads its summary, not the running focus.
        rule.onAllNodesWithText("准备修复").assertCountEquals(0)
        // 4000 - 1000 = 3 s for the running row; 5000 - 1000 = 4 s for the settled one.
        rule.onNodeWithText("· ${text(R.string.conv_seconds, 3)}").assertIsDisplayed()
        rule.onNodeWithText("· ${text(R.string.conv_seconds, 4)}").assertIsDisplayed()
    }

    @Test
    fun expandedDrawerShowsCompletedAboveActiveGroupChildrenAndWarnings() {
        val done = action(
            id = "act-done",
            kind = NarrativeActionKind.READ,
            status = NarrativeActionStatus.DONE,
            present = "正在分析 PairingUri.kt L18-64",
            past = "已分析 PairingUri.kt L18-64",
            target = "PairingUri.kt",
            startedAt = 1_200L,
            endedAt = 2_000L,
        )
        val running = action(
            id = "act-run",
            kind = NarrativeActionKind.SEARCH,
            status = NarrativeActionStatus.RUNNING,
            present = "正在检索配对相关代码",
            past = "已检索配对相关代码",
            target = "PairingCode.kt",
            startedAt = 3_500L,
        )
        val group = action(
            id = "group-read",
            kind = NarrativeActionKind.GROUP,
            status = NarrativeActionStatus.DONE,
            present = "正在多处查阅配对相关代码（2 处）",
            past = "已查阅配对相关代码（2 处）",
            target = "PairingUri.kt",
            startedAt = 2_100L,
            endedAt = 2_500L,
            children = listOf(
                action(
                    id = "group-child-1",
                    kind = NarrativeActionKind.SEARCH,
                    status = NarrativeActionStatus.DONE,
                    present = "正在检索配对码比较逻辑",
                    past = "已检索配对码比较逻辑",
                    target = "PairingUri.kt",
                    startedAt = 2_100L,
                    endedAt = 2_200L,
                ),
                action(
                    id = "group-child-2",
                    kind = NarrativeActionKind.READ,
                    status = NarrativeActionStatus.FAILED,
                    present = "正在读取旧版 PairingCode.kt",
                    past = "读取旧版 PairingCode.kt 未通过",
                    target = "PairingCode.kt",
                    startedAt = 2_250L,
                    endedAt = 2_500L,
                ),
            ),
        )
        val rejected = action(
            id = "act-rejected",
            kind = NarrativeActionKind.COMMAND,
            status = NarrativeActionStatus.REJECTED,
            present = "正在请求推送修复分支",
            past = "已拒绝推送修复分支",
            target = "git push",
            startedAt = 2_600L,
            endedAt = 2_700L,
        )
        val drawerSegment = segment(
            id = "seg-drawer",
            turn = 1,
            anchorSeq = 10L,
            phase = NarrativePhase.COMPLETED,
            summary = "已检查配对相关代码",
            startedAt = 1_000L,
            endedAt = 4_000L,
            thinking = NarrativeThinking(active = false, startedAt = 1_000L, elapsedMs = 4_000L),
            // Deliberately list the running row first: the drawer must partition settled
            // rows above the active cluster regardless of the host's item order.
            items = listOf(running, done, group, rejected),
        )
        rule.setContent {
            MizarTheme {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    NarrativeSegmentColumn(
                        segments = listOf(drawerSegment),
                        answers = emptyMap(),
                        now = 4_000L,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        rule.onNodeWithTag("narrative.drawer.seg-drawer").assertDoesNotExist()
        rule.onNodeWithTag("narrative.process.seg-drawer").performClick()
        rule.onNodeWithTag("narrative.drawer.seg-drawer").assertIsDisplayed()

        rule.onNodeWithTag("narrative.action.act-done").assertIsDisplayed()
        rule.onNodeWithTag("narrative.action.act-run").assertIsDisplayed()
        val doneTop = rule.onNodeWithTag("narrative.action.act-done")
            .fetchSemanticsNode().boundsInRoot.top
        val runningTop = rule.onNodeWithTag("narrative.action.act-run")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("settled items must sort above the active cluster", doneTop < runningTop)
        rule.onNodeWithText("已分析 PairingUri.kt L18-64").assertExists()
        rule.onNodeWithText("正在检索配对相关代码").assertExists()

        // A collapsed group hides its children until the row is tapped.
        rule.onNodeWithTag("narrative.action.group-read").assertExists()
        rule.onAllNodesWithTag("narrative.action.group-child-1").assertCountEquals(0)
        rule.onAllNodesWithTag("narrative.action.group-child-2").assertCountEquals(0)
        rule.onNodeWithTag("narrative.action.group-read").performClick()
        rule.onNodeWithTag("narrative.action.group-child-1").assertExists()
        rule.onNodeWithTag("narrative.action.group-child-2").assertExists()
        rule.onNodeWithText("已检索配对码比较逻辑").assertExists()

        // Failed and rejected rows keep their warning copy in the drawer.
        rule.onNodeWithText("读取旧版 PairingCode.kt 未通过").assertExists()
        rule.onNodeWithText("已拒绝推送修复分支").assertExists()
        rule.onNodeWithTag("narrative.thinking").assertExists()
        rule.onNodeWithText(
            text(R.string.narrative_thinking_elapsed, text(R.string.conv_seconds, 4)),
        ).assertExists()
    }

    @Test
    fun narrativeAnswerStreamsAndFinalizesWithoutTypewriter() {
        val partial = "已定位到大小写归一化缺陷，"
        val full = "已定位到大小写归一化缺陷，并补充了回归测试。"
        val runningSegment = segment(
            id = "seg-answer",
            turn = 1,
            anchorSeq = 10L,
            phase = NarrativePhase.RUNNING,
            focus = "正在定位缺陷",
            summary = null,
            startedAt = 1_000L,
            endedAt = null,
        )
        val initial = uiState(
            narrative = NarrativeState(
                sessionId = "session-narrative",
                segments = listOf(runningSegment),
                answers = mapOf(
                    "seg-answer" to NarrativeAnswerState("seg-answer", 1, partial, final = false),
                ),
            ),
        )
        val ui = mutableStateOf(initial)
        rule.setContent {
            MizarTheme {
                CompositionLocalProvider(
                    LocalSlowTypewriter provides true,
                    LocalReduceMotion provides false,
                ) {
                    Box(Modifier.fillMaxSize().padding(16.dp)) {
                        val current = ui.value
                        ConversationList(
                            state = current,
                            listState = rememberLazyListState(),
                            now = 4_000L,
                            onLoadOlder = {},
                            onCopy = {},
                            onRetry = {},
                            narrative = current.narrative,
                            notices = current.notices,
                        )
                    }
                }
            }
        }

        // Slow typewriter is enabled in this composition, yet the narrative answer is
        // on screen whole at once -- it does not go through TypewriterStreamText.
        rule.onNodeWithTag("narrative.answer.seg-answer").assertIsDisplayed()
        rule.onNodeWithText(partial).assertIsDisplayed()

        rule.runOnIdle {
            val settled = runningSegment.copy(
                phase = NarrativePhase.COMPLETED,
                focus = "已修复大小写归一化",
                summary = "已修复大小写归一化",
                endedAt = 4_000L,
            )
            ui.value = initial.copy(
                narrative = NarrativeState(
                    sessionId = "session-narrative",
                    segments = listOf(settled),
                    answers = mapOf(
                        "seg-answer" to NarrativeAnswerState("seg-answer", 1, full, final = true),
                    ),
                ),
            )
        }

        rule.onNodeWithText(full).assertIsDisplayed()
        rule.onAllNodesWithText(partial).assertCountEquals(0)
        rule.onNodeWithTag("narrative.answer.seg-answer").assertIsDisplayed()
        rule.onNodeWithText("已修复大小写归一化").assertIsDisplayed()
    }

    @Test
    fun historyReopenFromFixtureShowsNarrativeSegmentAndAnswerWithoutLiveEvents() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val root = WIRE_JSON.parseToJsonElement(
            assets.open("mock-host/narrative-fixtures.json").bufferedReader(Charsets.UTF_8).use { it.readText() },
        ) as JsonObject
        val snapshot = WIRE_JSON.decodeFromJsonElement(
            SessionNarrativeSnapshot.serializer(),
            root.getValue("snapshot"),
        )
        val narrative = NarrativeReducer.reduce(
            NarrativeState(sessionId = snapshot.sessionId),
            NarrativeEvent.Snapshot(snapshot),
        )
        val messages = WIRE_JSON.decodeFromJsonElement(
            SessionMessagesResult.serializer(),
            root.getValue("messages"),
        )
        val state = uiState(
            turns = Conversation.turns(messages),
            conversation = Conversation.items(messages),
            narrative = narrative,
            notices = ConversationNotices.fold(ConversationNotices.extract(messages.records)),
        )
        renderConversation(state)

        // No live event was ever fed: this is the persisted reopen path.
        rule.onNodeWithText("修复配对码大小写归一化并补充回归测试").assertIsDisplayed()
        rule.onNodeWithTag("narrative.process.turn-1-seg-0").assertIsDisplayed()
        rule.onNodeWithText("已修复 `PairingUri.parse` 的大小写归一化并补充回归测试").assertIsDisplayed()
        // The snapshot carries no narrative answer, so the persisted assistant message
        // is the answer shown under the process row.
        rule.onNodeWithText("已定位到", substring = true).assertIsDisplayed()
        rule.onNodeWithTag("narrative.process.turn-1-seg-0").performClick()
        rule.onNodeWithTag("narrative.drawer.turn-1-seg-0").assertExists()
        // The two trivial PairingUri.kt actions coalesce into one deterministic group;
        // the server-built group and the remote row remain as their own rows.
        rule.onNodeWithTag("narrative.action.group:act-read-1+act-edit-1").assertExists()
        rule.onNodeWithTag("narrative.action.group-read-1").assertExists()
        rule.onNodeWithTag("narrative.action.act-remote-1").assertExists()
        rule.onAllNodesWithTag("narrative.action.group-read-1-child-1").assertCountEquals(0)
        rule.onNodeWithTag("narrative.action.group-read-1").performClick()
        rule.onNodeWithTag("narrative.action.group-read-1-child-1").assertExists()
        rule.onNodeWithTag("narrative.action.group-read-1-child-2").assertExists()
    }

    @Test
    fun narrativeActiveSuppressesLegacyLiveConversationStream() {
        val narrativeSegment = segment(
            id = "seg-live-suppressed",
            turn = 1,
            anchorSeq = 10L,
            phase = NarrativePhase.COMPLETED,
            summary = "已用叙事路径汇总",
            startedAt = 1_000L,
            endedAt = 4_000L,
        )
        val state = uiState(
            narrative = NarrativeState(
                sessionId = "session-narrative",
                segments = listOf(narrativeSegment),
                answers = mapOf(
                    "seg-live-suppressed" to NarrativeAnswerState(
                        "seg-live-suppressed",
                        1,
                        "叙事正文答案",
                        final = true,
                    ),
                ),
            ),
        )
        renderConversation(state, liveTurn = runningLiveView())

        rule.onNodeWithTag("narrative.process.seg-live-suppressed").assertIsDisplayed()
        rule.onNodeWithTag("narrative.answer.seg-live-suppressed").assertIsDisplayed()
        rule.onNodeWithText("叙事正文答案").assertIsDisplayed()
        rule.onAllNodesWithTag("conv.stream.clock").assertCountEquals(0)
        rule.onAllNodesWithTag("conv.stream.status").assertCountEquals(0)
        rule.onAllNodesWithTag("conv.stream.body").assertCountEquals(0)
        rule.onAllNodesWithText("旧状态通道答案").assertCountEquals(0)
    }

    @Test
    fun legacyLiveStreamStillRendersWhenThereIsNoNarrative() {
        val state = uiState(narrative = null)
        renderConversation(state, liveTurn = runningLiveView())

        rule.onNodeWithTag("conv.stream.clock").assertIsDisplayed()
        rule.onNodeWithText("旧状态通道答案").assertIsDisplayed()
        rule.onAllNodesWithTag("narrative.process.seg-live-suppressed").assertCountEquals(0)
        rule.onAllNodesWithTag("narrative.answer.seg-live-suppressed").assertCountEquals(0)
    }

    @Test
    fun newPromptWithoutHistoryTurnStillShowsItsTailSegment() {
        val prompt = ConversationItem.Message(
            id = "seq-local-1",
            role = ConversationItem.Role.USER,
            text = "刚发送的新提示",
            atMillis = 3_000L,
        )
        val live = segment(
            id = "seg-tail",
            turn = null,
            anchorSeq = null,
            phase = NarrativePhase.RUNNING,
            focus = "正在处理刚发送的提示",
            summary = null,
            startedAt = 1_000L,
            endedAt = null,
        )
        val state = uiState(
            turns = emptyList(),
            conversation = listOf(prompt),
            narrative = NarrativeState(
                sessionId = "session-narrative",
                segments = listOf(live),
                answers = mapOf(
                    "seg-tail" to NarrativeAnswerState("seg-tail", null, "部分回答", final = false),
                ),
            ),
        )
        renderConversation(state)

        rule.onNodeWithText("刚发送的新提示").assertIsDisplayed()
        rule.onNodeWithTag("narrative.process.seg-tail").assertIsDisplayed()
        rule.onNodeWithText("正在处理刚发送的提示").assertIsDisplayed()
        rule.onNodeWithTag("narrative.answer.seg-tail").assertIsDisplayed()
        rule.onNodeWithText("部分回答").assertIsDisplayed()
    }

    @Test
    fun leadingAndTailSegmentsRenderAroundHistory() {
        val leading = segment(
            id = "seg-leading",
            turn = 1,
            anchorSeq = 50L,
            phase = NarrativePhase.COMPLETED,
            focus = "早期过程",
            summary = "更早的前置过程",
            startedAt = 500L,
            endedAt = 900L,
        )
        val tail = segment(
            id = "seg-tail-live",
            turn = 3,
            anchorSeq = null,
            phase = NarrativePhase.RUNNING,
            focus = "新提示的处理中",
            summary = null,
            startedAt = 3_000L,
            endedAt = null,
        )
        val history = ConversationTurn(
            turn = 2,
            prompts = listOf(
                ConversationItem.Message(
                    id = "seq-100",
                    role = ConversationItem.Role.USER,
                    text = "第二轮提示",
                    atMillis = 1_000L,
                ),
            ),
            steps = emptyList(),
            startedAtMillis = 1_000L,
            endedAtMillis = null,
            endedReason = null,
            startSeq = 100L,
            endSeq = null,
        )
        val state = uiState(
            turns = listOf(history),
            narrative = NarrativeState(
                sessionId = "session-narrative",
                segments = listOf(leading, tail),
            ),
        )
        renderConversation(state)

        rule.onNodeWithText("第二轮提示").assertIsDisplayed()
        rule.onNodeWithTag("narrative.process.seg-leading").assertIsDisplayed()
        rule.onNodeWithText("更早的前置过程").assertIsDisplayed()
        rule.onNodeWithTag("narrative.process.seg-tail-live").assertIsDisplayed()
        rule.onNodeWithText("新提示的处理中").assertIsDisplayed()
        val leadingTop = rule.onNodeWithTag("narrative.process.seg-leading")
            .fetchSemanticsNode().boundsInRoot.top
        val tailTop = rule.onNodeWithTag("narrative.process.seg-tail-live")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("leading segments sit before the tail segment", leadingTop < tailTop)
    }

    @Test
    fun noticeSeparatorsRenderCompactionModelAndEffortFromProjection() {
        val compactedModelEffort = listOf(
            noticeRecord(1, 1_000, "mizar:compacted"),
            noticeRecord(2, 10_000, "mizar:model:anthropic/claude-sonnet"),
            noticeRecord(3, 20_000, "mizar:effort:high"),
        )
        val compactingRecord = listOf(noticeRecord(4, 30_000, "mizar:compacting"))
        val ui = mutableStateOf(
            uiState(notices = ConversationNotices.fold(ConversationNotices.extract(compactedModelEffort))),
        )
        rule.setContent {
            MizarTheme {
                CompositionLocalProvider(LocalReduceMotion provides false) {
                    Box(Modifier.fillMaxSize()) {
                        val current = ui.value
                        ConversationList(
                            state = current,
                            listState = rememberLazyListState(),
                            now = 4_000L,
                            onLoadOlder = {},
                            onCopy = {},
                            onRetry = {},
                            narrative = current.narrative,
                            notices = current.notices,
                        )
                    }
                }
            }
        }

        val compactedText = text(R.string.notice_compacted)
        val modelText = text(R.string.notice_model_changed, "claude-sonnet")
        val effortText = text(
            R.string.notice_effort_changed,
            text(R.string.narrative_effort_high),
        )
        rule.onAllNodesWithTag("conversation.notice").assertCountEquals(3)
        rule.onNodeWithText(compactedText).assertIsDisplayed()
        rule.onNodeWithText(modelText).assertIsDisplayed()
        rule.onNodeWithText(effortText).assertIsDisplayed()
        rule.onNodeWithContentDescription(compactedText).assertExists()
        rule.onNodeWithContentDescription(modelText).assertExists()
        rule.onNodeWithContentDescription(effortText).assertExists()

        rule.runOnIdle {
            ui.value = uiState(
                notices = ConversationNotices.fold(ConversationNotices.extract(compactingRecord)),
            )
        }
        val compactingText = text(R.string.notice_compacting)
        rule.onAllNodesWithTag("conversation.notice").assertCountEquals(1)
        rule.onNodeWithText(compactingText).assertIsDisplayed()
        rule.onNodeWithContentDescription(compactingText).assertExists()
        rule.onAllNodesWithText(compactedText).assertCountEquals(0)
        rule.onAllNodesWithText(modelText).assertCountEquals(0)
        rule.onAllNodesWithText(effortText).assertCountEquals(0)
    }
}
