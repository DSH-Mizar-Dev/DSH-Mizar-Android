package me.shirazu.dshmizar.domain

import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativeEvent
import me.shirazu.mizar.kit.NarrativeFlow
import me.shirazu.mizar.kit.NarrativeReducer
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.SessionNarrativeSnapshot
import me.shirazu.mizar.kit.TurnNarrativeSegment

/** One turn's resolved narrative layout, ready for the screen to draw. */
internal data class NarrativeTurnPlan(
    val layout: NarrativeFlow.NarrativeTurnLayout,
    val rows: List<Row>,
    val ownedSegmentIds: Set<String>,
    val ownedSegments: List<TurnNarrativeSegment>,
    /** The answers left visible after truncated-prefix retirement. */
    val shownAnswers: Map<String, NarrativeAnswerState>,
) {
    fun isActive(waiting: Boolean, turnIsRunning: Boolean): Boolean =
        waiting || turnIsRunning || ownedSegments.any { it.isLive }

    sealed interface Row {
        data class Item(val item: ConversationItem, val assistant: Boolean = false) : Row
        data class Notice(val line: ConversationNoticeLine) : Row
        data class Segments(
            val id: String,
            val segments: List<TurnNarrativeSegment>,
            val answers: Map<String, NarrativeAnswerState>,
        ) : Row
    }
}

/** Segments no turn claimed, split by where they belong in the list. */
internal data class NarrativeOrphans(
    val leading: List<TurnNarrativeSegment>,
    val tail: List<TurnNarrativeSegment>,
)

/**
 * Pure mapping from a page's history and the session narrative onto drawable rows.
 *
 * These rules are ported from iOS `TurnSection.swift` / `ConversationView.swift`
 * so the Android screen places a segment under the same user bubble and lets the
 * persisted answer win when a narrative answer is only a truncated prefix.
 */
internal object NarrativeMapping {

    /** Whether the session has enough narrative to render the narrative path. */
    fun hasDisplayableNarrative(state: NarrativeState?): Boolean =
        state != null &&
            (state.segments.isNotEmpty() || state.answers.values.any { it.text.isNotBlank() })

    /** Whether an old host/cache page left this session on the state-frame path. */
    fun usesLegacyStream(state: NarrativeState?): Boolean = !hasDisplayableNarrative(state)

    fun layoutItems(items: List<ConversationItem>): List<NarrativeFlow.NarrativeTurnLayoutItem> =
        items.map { item ->
            NarrativeFlow.NarrativeTurnLayoutItem(
                id = item.id,
                seq = item.seq,
                role = when {
                    item is ConversationItem.Message && item.role == ConversationItem.Role.USER ->
                        NarrativeFlow.NarrativeTurnLayoutItem.Role.USER

                    item is ConversationItem.Message && item.role == ConversationItem.Role.ASSISTANT ->
                        NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT

                    else -> NarrativeFlow.NarrativeTurnLayoutItem.Role.OTHER
                },
            )
        }

    fun layoutFor(
        turn: ConversationTurn,
        narrative: NarrativeState?,
        nextAnchorSeq: Long?,
        claimsUnanchoredTail: Boolean,
        notices: List<ConversationNoticeLine> = emptyList(),
    ): NarrativeFlow.NarrativeTurnLayout {
        val sortedItems = turn.items.sortedWith(ConversationItem.PRECEDES)
        val entries = buildList {
            for (item in sortedItems) {
                add(
                    LayoutEntry(
                        id = item.id,
                        seq = item.seq,
                        atMillis = item.atMillis,
                        role = roleOf(item),
                        item = item,
                        notice = null,
                    ),
                )
            }
            for (line in notices) {
                add(
                    LayoutEntry(
                        id = noticeLayoutId(line.id),
                        seq = line.seq,
                        atMillis = line.atMillis,
                        role = NarrativeFlow.NarrativeTurnLayoutItem.Role.OTHER,
                        item = null,
                        notice = line,
                    ),
                )
            }
        }.sortedWith { left, right -> compareEntries(left, right) }

        return NarrativeFlow.layoutTurn(
            turnNumber = turn.turn,
            orderSeq = turn.orderSeq,
            items = entries.map { entry ->
                NarrativeFlow.NarrativeTurnLayoutItem(id = entry.id, seq = entry.seq, role = entry.role)
            },
            segments = narrative?.segments.orEmpty(),
            nextAnchorSeq = nextAnchorSeq,
            claimsUnanchoredTail = claimsUnanchoredTail,
            turnStartedAtMillis = turn.startedAtMillis,
            isNoticeOnly = false,
        )
    }

    fun planTurn(
        turn: ConversationTurn,
        narrative: NarrativeState?,
        nextAnchorSeq: Long?,
        claimsUnanchoredTail: Boolean,
        notices: List<ConversationNoticeLine> = emptyList(),
    ): NarrativeTurnPlan {
        val layout = layoutFor(turn, narrative, nextAnchorSeq, claimsUnanchoredTail, notices)
        val sortedItems = turn.items.sortedWith(ConversationItem.PRECEDES)
        val entries = buildList {
            for (item in sortedItems) {
                add(
                    LayoutEntry(
                        id = item.id,
                        seq = item.seq,
                        atMillis = item.atMillis,
                        role = roleOf(item),
                        item = item,
                        notice = null,
                    ),
                )
            }
            for (line in notices) {
                add(
                    LayoutEntry(
                        id = noticeLayoutId(line.id),
                        seq = line.seq,
                        atMillis = line.atMillis,
                        role = NarrativeFlow.NarrativeTurnLayoutItem.Role.OTHER,
                        item = null,
                        notice = line,
                    ),
                )
            }
        }
        val entriesById = entries.associateBy { it.id }
        val segmentsById = narrative?.segments?.associateBy { it.segmentId }.orEmpty()
        val ownedSegments = layout.ownedSegmentIds
            .mapNotNull { segmentsById[it] }
            .sortedWith(TurnNarrativeSegment.READING_ORDER)

        val assistantContentEntries = buildList {
            for (row in layout.rows) {
                when (row) {
                    is NarrativeFlow.NarrativeTurnLayout.Row.Item -> {
                        val item = entriesById[row.id]?.item ?: continue
                        when {
                            item is ConversationItem.Message && item.role == ConversationItem.Role.USER ->
                                add(NarrativeFlow.AssistantContentEntry.User)

                            item is ConversationItem.Message && item.role == ConversationItem.Role.ASSISTANT ->
                                add(NarrativeFlow.AssistantContentEntry.Message(item.id, item.seq, item.text))
                        }
                    }

                    is NarrativeFlow.NarrativeTurnLayout.Row.Narrative -> {
                        for (segmentId in row.segmentIds) {
                            val segment = segmentsById[segmentId] ?: continue
                            add(
                                NarrativeFlow.AssistantContentEntry.Segment(
                                    segment = segment,
                                    answerText = narrative?.answers?.get(segmentId)?.text,
                                ),
                            )
                        }
                    }
                }
            }
        }

        val defendedTruncatedSegmentIds = ownedSegments
            .filter { turn.endSeq != null && !turn.isRunning && !it.isLive }
            .map { it.segmentId }
            .toSet()
        val visibility = NarrativeFlow.assistantContentVisibility(
            entries = assistantContentEntries,
            defendedTruncatedSegmentIds = defendedTruncatedSegmentIds,
        )
        val shownAnswers = narrative?.answers.orEmpty()
            .filterKeys { it !in visibility.hiddenAnswerSegmentIds }

        val rows = mutableListOf<NarrativeTurnPlan.Row>()
        for (row in layout.rows) {
            when (row) {
                is NarrativeFlow.NarrativeTurnLayout.Row.Item -> {
                    val entry = entriesById[row.id] ?: continue
                    val notice = entry.notice
                    if (notice != null) {
                        rows += NarrativeTurnPlan.Row.Notice(notice)
                        continue
                    }
                    val item = entry.item ?: continue
                    val assistant = item is ConversationItem.Message &&
                        item.role == ConversationItem.Role.ASSISTANT
                    if (assistant) {
                        if (item.id !in visibility.hiddenMessageIds) {
                            rows += NarrativeTurnPlan.Row.Item(item, assistant = true)
                        }
                    } else {
                        rows += NarrativeTurnPlan.Row.Item(item, assistant = false)
                    }
                }

                is NarrativeFlow.NarrativeTurnLayout.Row.Narrative -> {
                    val segments = row.segmentIds.mapNotNull { segmentsById[it] }
                    if (segments.isNotEmpty()) {
                        rows += NarrativeTurnPlan.Row.Segments(
                            id = row.id,
                            segments = segments,
                            answers = shownAnswers,
                        )
                    }
                }
            }
        }
        return NarrativeTurnPlan(
            layout = layout,
            rows = rows,
            ownedSegmentIds = layout.ownedSegmentIds,
            ownedSegments = ownedSegments,
            shownAnswers = shownAnswers,
        )
    }

    /**
     * Segments not attached to any turn: leading ones before the first turn go
     * above it; unanchored/live ones and the rest go at the bottom so a just-sent
     * prompt with no history row is never lost.
     */
    fun orphans(
        narrative: NarrativeState?,
        turns: List<ConversationTurn>,
        ownedSegmentIds: Set<String>,
    ): NarrativeOrphans {
        val ordered = narrative?.orderedSegments.orEmpty()
        if (ordered.isEmpty()) return NarrativeOrphans(emptyList(), emptyList())
        val orphaned = ordered.filterNot { it.segmentId in ownedSegmentIds }
        if (orphaned.isEmpty()) return NarrativeOrphans(emptyList(), emptyList())
        val firstOrder = turns.firstOrNull()?.orderSeq ?: return NarrativeOrphans(emptyList(), orphaned)
        val (leading, tail) = orphaned.partition { segment ->
            val anchor = segment.anchorSeq ?: return@partition false
            anchor < firstOrder
        }
        return NarrativeOrphans(leading = leading, tail = tail)
    }

    /**
     * Merge a `session.narrative` snapshot into memory.
     *
     * A stale revision or a snapshot for another session is dropped by the
     * reducer. Segments the snapshot does not carry (for example a cached finished
     * row or a local pending row) survive the union; the snapshot's copy wins on a
     * colliding id.
     */
    fun mergeSnapshot(state: NarrativeState, snapshot: SessionNarrativeSnapshot): NarrativeState {
        if (snapshot.sessionId != state.sessionId) return state
        if (snapshot.revision < state.revision) return state
        val reduced = NarrativeReducer.reduce(state, NarrativeEvent.Snapshot(snapshot))
        val merged = NarrativeFlow.union(state.segments, reduced.segments).orEmpty()
            .sortedWith(TurnNarrativeSegment.READING_ORDER)
        return reduced.copy(segments = merged)
    }

    private data class LayoutEntry(
        val id: String,
        val seq: Long?,
        val atMillis: Long?,
        val role: NarrativeFlow.NarrativeTurnLayoutItem.Role,
        val item: ConversationItem?,
        val notice: ConversationNoticeLine?,
    )

    private fun noticeLayoutId(id: String): String = "notice:$id"

    private fun roleOf(item: ConversationItem): NarrativeFlow.NarrativeTurnLayoutItem.Role = when {
        item is ConversationItem.Message && item.role == ConversationItem.Role.USER ->
            NarrativeFlow.NarrativeTurnLayoutItem.Role.USER

        item is ConversationItem.Message && item.role == ConversationItem.Role.ASSISTANT ->
            NarrativeFlow.NarrativeTurnLayoutItem.Role.ASSISTANT

        else -> NarrativeFlow.NarrativeTurnLayoutItem.Role.OTHER
    }

    private fun compareEntries(left: LayoutEntry, right: LayoutEntry): Int {
        val leftSeq = left.seq
        val rightSeq = right.seq
        if (leftSeq != null && rightSeq != null && leftSeq != rightSeq) return leftSeq.compareTo(rightSeq)
        if (leftSeq != null && rightSeq == null) return -1
        if (leftSeq == null && rightSeq != null) return 1
        val leftAt = left.atMillis
        val rightAt = right.atMillis
        if (leftAt != null && rightAt != null && leftAt != rightAt) return leftAt.compareTo(rightAt)
        return 0
    }
}
