package me.shirazu.mizar.kit

import kotlinx.serialization.json.JsonElement

/**
 * Dance B and the lightweight same-target merge.
 *
 * Ported from iOS `NarrativeReducer.swift`. Pure functions: the caller owns the
 * event stream and the state, and these rules only decide order and grouping.
 */
object NarrativeFlow {
    /** Short actions that finish inside this window keep their original order. */
    const val BATCH_WINDOW_MS: Long = 150

    /**
     * Split settled rows from the ones still running.
     *
     * Settled rows stay above, in completion order. A burst of short actions that
     * finish together keeps the order they appeared in, so the list does not jump.
     * Running rows stay at the bottom, oldest start first.
     */
    fun partition(items: List<NarrativeAction>): NarrativeFlowPartition {
        val indexed = items.mapIndexed { index, action -> IndexedAction(index, action) }
        val settled = indexed.filter { it.action.status != NarrativeActionStatus.RUNNING }
        val active = indexed.filter { it.action.status == NarrativeActionStatus.RUNNING }
        val completed = stableSettle(settled).map { it.action }
        val cluster = active
            .sortedWith { lhs, rhs ->
                val left = lhs.action.startedAt ?: Long.MAX_VALUE
                val right = rhs.action.startedAt ?: Long.MAX_VALUE
                if (left != right) left.compareTo(right) else lhs.index.compareTo(rhs.index)
            }
            .map { it.action }
        return NarrativeFlowPartition(completedFlow = completed, activeCluster = cluster)
    }

    /**
     * Fold repeated trivial work on one target into a single `group`.
     *
     * Server-built groups, remote rows and sub-agent rows are left alone. Two
     * inputs produce the same groups: the first child's index is where the group
     * sits, and children keep their original order.
     */
    fun coalesce(items: List<NarrativeAction>): List<NarrativeAction> {
        val buckets = LinkedHashMap<String, MutableList<Int>>()
        for ((index, item) in items.withIndex()) {
            if (item.kind == NarrativeActionKind.GROUP) continue
            if (item.delegation != null) continue
            if (item.kind == NarrativeActionKind.REMOTE || item.kind == NarrativeActionKind.SUBAGENT) continue
            if (item.kind !in TRIVIAL_KINDS) continue
            val target = item.target?.trim().orEmpty()
            if (target.isEmpty()) continue
            buckets.getOrPut(target) { mutableListOf() }.add(index)
        }
        val consumed = HashSet<Int>()
        val groups = HashMap<Int, NarrativeAction>()
        for ((target, indices) in buckets) {
            if (indices.size < 2) continue
            val children = indices.map { items[it] }
            groups[indices.first()] = makeGroup(target = target, children = children)
            consumed.addAll(indices)
        }
        val result = ArrayList<NarrativeAction>(items.size)
        for ((index, item) in items.withIndex()) {
            val group = groups[index]
            if (group != null) {
                result += group
            } else if (index !in consumed) {
                result += item
            }
        }
        return result
    }

    /** Group, then partition. The order the drawer draws. */
    fun present(items: List<NarrativeAction>): NarrativeFlowPartition = partition(coalesce(items))

    /** One item the turn layout can place without knowing how it is drawn. */
    data class NarrativeTurnLayoutItem(
        val id: String,
        val seq: Long?,
        val role: Role,
    ) {
        enum class Role { USER, ASSISTANT, OTHER }
    }

    /** Reading order of one turn: user bubbles, the process row under each, then the answer. */
    data class NarrativeTurnLayout(
        val rows: List<Row>,
        /** Every segment that belongs to this turn, including one not yet given its own row. */
        val ownedSegmentIds: Set<String>,
    ) {
        sealed interface Row {
            data class Item(val id: String) : Row
            data class Narrative(val id: String, val segmentIds: List<String>) : Row
        }
    }

    sealed interface AssistantContentEntry {
        data object User : AssistantContentEntry
        data class Message(val id: String, val seq: Long?, val text: String) : AssistantContentEntry
        data class Segment(val segment: TurnNarrativeSegment, val answerText: String?) : AssistantContentEntry
    }

    data class AssistantContentVisibility(
        val hiddenMessageIds: Set<String>,
        val hiddenAnswerSegmentIds: Set<String>,
    )

    /** Suppress only the history item replaced by a segment answer, never all history for a turn. */
    fun assistantContentVisibility(
        entries: List<AssistantContentEntry>,
        defendedTruncatedSegmentIds: Set<String> = emptySet(),
    ): AssistantContentVisibility {
        val hiddenMessageIds = mutableSetOf<String>()
        val hiddenAnswerSegmentIds = mutableSetOf<String>()

        for ((index, entry) in entries.withIndex()) {
            if (entry !is AssistantContentEntry.Segment) continue
            val answerText = entry.answerText ?: continue
            val answerTrimmed = answerText.trim()
            if (answerTrimmed.isEmpty()) continue

            val anchorSeq = entry.segment.anchorSeq
            if (anchorSeq != null && entries.take(index).any { preceding ->
                    preceding is AssistantContentEntry.Message &&
                        preceding.seq != null &&
                        preceding.seq < anchorSeq &&
                        preceding.text.trim() == answerTrimmed
                }
            ) {
                hiddenAnswerSegmentIds += entry.segment.segmentId
                continue
            }

            val followingMessages = mutableListOf<AssistantContentEntry.Message>()
            for (following in entries.drop(index + 1)) {
                when (following) {
                    AssistantContentEntry.User,
                    is AssistantContentEntry.Segment,
                    -> break

                    is AssistantContentEntry.Message -> followingMessages += following
                }
            }
            if (followingMessages.isEmpty()) continue

            if (followingMessages.size == 1) {
                val message = followingMessages.single()
                if (entry.segment.segmentId in defendedTruncatedSegmentIds &&
                    isTruncatedPrefix(answerText, message.text)
                ) {
                    hiddenAnswerSegmentIds += entry.segment.segmentId
                } else {
                    hiddenMessageIds += message.id
                }
                continue
            }

            val joined = followingMessages.joinToString("\n") { it.text }.trim()
            if (answerTrimmed == joined) {
                if (entry.segment.segmentId in defendedTruncatedSegmentIds &&
                    isTruncatedPrefix(answerText, joined)
                ) {
                    hiddenAnswerSegmentIds += entry.segment.segmentId
                } else {
                    hiddenMessageIds += followingMessages.map { it.id }
                }
            } else {
                val match = followingMessages.firstOrNull { it.text.trim() == answerTrimmed }
                    ?: followingMessages.firstOrNull { isTruncatedPrefix(answerText, it.text) }
                    ?: continue
                if (entry.segment.segmentId in defendedTruncatedSegmentIds &&
                    isTruncatedPrefix(answerText, match.text)
                ) {
                    hiddenAnswerSegmentIds += entry.segment.segmentId
                } else {
                    hiddenMessageIds += match.id
                }
            }
        }

        return AssistantContentVisibility(
            hiddenMessageIds = hiddenMessageIds,
            hiddenAnswerSegmentIds = hiddenAnswerSegmentIds,
        )
    }

    /**
     * Interleave each prompt interval's process rows and conversation items by
     * sequence, keeping each process row under the user bubble it belongs to.
     *
     * Turn numbers win over log positions. A segment whose turn differs is not this
     * turn's, even when a rounded `orderSeq` puts its anchor inside this turn's
     * window. A segment whose turn matches stays here even when the cached
     * `orderSeq` or user `seq` was rounded upward past the anchor. Segments that
     * still have no turn number keep the seq window, and the first user bubble's
     * lower bound is the lesser of the turn start and that bubble's seq so a
     * TurnStart anchor is not left over.
     *
     * Anything that belongs and was not placed under a bubble is absorbed into
     * the final user interval.
     */
    fun layoutTurn(
        turnNumber: Int?,
        orderSeq: Long?,
        items: List<NarrativeTurnLayoutItem>,
        segments: List<TurnNarrativeSegment>,
        nextAnchorSeq: Long?,
        claimsUnanchoredTail: Boolean = false,
        turnStartedAtMillis: Long? = null,
        isNoticeOnly: Boolean = false,
    ): NarrativeTurnLayout {
        val userIndexes = items.indices.filter { items[it].role == NarrativeTurnLayoutItem.Role.USER }
        val owned = segments.filter { segment ->
            owns(
                segment = segment,
                turnNumber = turnNumber,
                orderSeq = orderSeq,
                items = items,
                userIndexes = userIndexes,
                nextAnchorSeq = nextAnchorSeq,
                claimsUnanchoredTail = claimsUnanchoredTail,
                turnStartedAtMillis = turnStartedAtMillis,
            )
        }
        val placed = HashSet<String>()
        val rows = mutableListOf<NarrativeTurnLayout.Row>()

        fun appendNarrative(matched: List<TurnNarrativeSegment>, userId: String, groupIndex: Int): Int {
            val fresh = matched
                .filter { placed.add(it.segmentId) }
                .sortedWith(TurnNarrativeSegment.READING_ORDER)
            if (fresh.isEmpty()) return groupIndex
            val id = if (groupIndex == 0) {
                "narrative-$userId"
            } else {
                "narrative-$userId-${fresh.first().segmentId}"
            }
            rows += NarrativeTurnLayout.Row.Narrative(id = id, segmentIds = fresh.map { it.segmentId })
            return groupIndex + 1
        }

        if (userIndexes.isEmpty()) {
            if (!isNoticeOnly) {
                val fresh = owned.filter { placed.add(it.segmentId) }.sortedWith(TurnNarrativeSegment.READING_ORDER)
                if (fresh.isNotEmpty()) {
                    rows += NarrativeTurnLayout.Row.Narrative(
                        id = "narrative-leading",
                        segmentIds = fresh.map { it.segmentId },
                    )
                }
            }
            rows += items.map { NarrativeTurnLayout.Row.Item(it.id) }
            return NarrativeTurnLayout(rows = rows, ownedSegmentIds = owned.map { it.segmentId }.toSet())
        }

        val firstUserIndex = userIndexes.first()
        rows += items.take(firstUserIndex).map { NarrativeTurnLayout.Row.Item(it.id) }

        for ((userPosition, userIndex) in userIndexes.withIndex()) {
            val user = items[userIndex]
            val intervalEnd = userIndexes.getOrNull(userPosition + 1) ?: items.size
            val isFirst = userPosition == 0
            val isLast = userPosition == userIndexes.lastIndex
            rows += NarrativeTurnLayout.Row.Item(user.id)

            val intervalSegments = segments.filter { segment ->
                matchesUser(
                    segment = segment,
                    item = user,
                    isFirst = isFirst,
                    isLast = isLast,
                    nextBoundary = nextUserBoundary(
                        after = userIndex,
                        inItems = items,
                        nextAnchorSeq = nextAnchorSeq,
                    ),
                    turnNumber = turnNumber,
                    orderSeq = orderSeq,
                    claimsUnanchoredTail = claimsUnanchoredTail,
                    turnStartedAtMillis = turnStartedAtMillis,
                )
            }.toMutableList()
            if (isLast) {
                intervalSegments += owned.filter { candidate ->
                    intervalSegments.none { it.segmentId == candidate.segmentId }
                }
            }

            val intervalItems = items.subList(userIndex + 1, intervalEnd)
            val unanchoredAtStart = intervalSegments
                .filter { it.anchorSeq == null && !(it.isLive && intervalItems.isNotEmpty()) }
                .sortedWith(TurnNarrativeSegment.READING_ORDER)
            val unanchoredAtEnd = intervalSegments
                .filter { it.anchorSeq == null && it.isLive && intervalItems.isNotEmpty() }
                .sortedWith(TurnNarrativeSegment.READING_ORDER)

            val ordered = mutableListOf<TurnTimelineEntry>()
            ordered += unanchoredAtStart.mapIndexed { index, segment ->
                TurnTimelineEntry(seq = null, order = index, content = TurnTimelineContent.Segment(segment))
            }
            ordered += intervalItems.withIndex()
                .filter { it.value.seq == null }
                .map { (index, item) ->
                    TurnTimelineEntry(seq = null, order = index + 1, content = TurnTimelineContent.Item(item.id))
                }
            val sequenced = intervalItems.withIndex().mapNotNull { (index, item) ->
                item.seq?.let { seq ->
                    TurnTimelineEntry(seq = seq, order = index, content = TurnTimelineContent.Item(item.id))
                }
            }.toMutableList()
            sequenced += intervalSegments.mapNotNull { segment ->
                segment.anchorSeq?.let { anchor ->
                    TurnTimelineEntry(seq = anchor, order = 0, content = TurnTimelineContent.Segment(segment))
                }
            }
            ordered += sequenced.sortedWith(::compareTimelineEntries)
            ordered += unanchoredAtEnd.map { segment ->
                TurnTimelineEntry(seq = null, order = Int.MAX_VALUE, content = TurnTimelineContent.Segment(segment))
            }

            var pendingSegments = mutableListOf<TurnNarrativeSegment>()
            var narrativeGroupCount = 0
            fun flushSegments() {
                narrativeGroupCount = appendNarrative(pendingSegments, user.id, narrativeGroupCount)
                pendingSegments = mutableListOf()
            }
            for (entry in ordered) {
                when (val content = entry.content) {
                    is TurnTimelineContent.Segment -> pendingSegments += content.segment
                    is TurnTimelineContent.Item -> {
                        flushSegments()
                        rows += NarrativeTurnLayout.Row.Item(content.id)
                    }
                }
            }
            flushSegments()
        }

        return NarrativeTurnLayout(rows = rows, ownedSegmentIds = owned.map { it.segmentId }.toSet())
    }

    private sealed interface TurnTimelineContent {
        data class Item(val id: String) : TurnTimelineContent
        data class Segment(val segment: TurnNarrativeSegment) : TurnTimelineContent
    }

    private data class TurnTimelineEntry(
        val seq: Long?,
        val order: Int,
        val content: TurnTimelineContent,
    )

    private fun compareTimelineEntries(left: TurnTimelineEntry, right: TurnTimelineEntry): Int {
        val leftSeq = left.seq
        val rightSeq = right.seq
        if (leftSeq != null && rightSeq != null && leftSeq != rightSeq) {
            return leftSeq.compareTo(rightSeq)
        }
        if (leftSeq != null && rightSeq == null) return -1
        if (leftSeq == null && rightSeq != null) return 1
        return when {
            left.content is TurnTimelineContent.Segment && right.content is TurnTimelineContent.Item -> -1
            left.content is TurnTimelineContent.Item && right.content is TurnTimelineContent.Segment -> 1
            left.content is TurnTimelineContent.Segment && right.content is TurnTimelineContent.Segment ->
                TurnNarrativeSegment.READING_ORDER.compare(left.content.segment, right.content.segment)

            else -> left.order.compareTo(right.order)
        }
    }

    /** Segments that belong between this prompt and the next one. */
    fun segments(
        anchorSeq: Long?,
        nextAnchorSeq: Long?,
        inSegments: List<TurnNarrativeSegment>,
    ): List<TurnNarrativeSegment> {
        if (anchorSeq == null) return emptyList()
        return inSegments
            .filter { segment ->
                val segmentAnchor = segment.anchorSeq
                if (segmentAnchor != null) {
                    if (segmentAnchor < anchorSeq) return@filter false
                    if (nextAnchorSeq != null && segmentAnchor >= nextAnchorSeq) return@filter false
                    return@filter true
                }
                // Just sent, and the log has not given it a position yet.
                // It belongs with the open tail, not with a closed range.
                nextAnchorSeq == null
            }
            .sortedWith(TurnNarrativeSegment.READING_ORDER)
    }

    /**
     * Merge two narrative lists. A segment id in `fresh` replaces the cached copy.
     *
     * `null` on both sides stays `null`, so a cache that never had a narrative is
     * not rewritten into an empty array.
     */
    fun union(
        cached: List<TurnNarrativeSegment>?,
        fresh: List<TurnNarrativeSegment>?,
    ): List<TurnNarrativeSegment>? {
        if (cached == null && fresh == null) return null
        val byId = LinkedHashMap<String, TurnNarrativeSegment>()
        val order = ArrayList<String>()
        for (segment in cached.orEmpty() + fresh.orEmpty()) {
            if (byId[segment.segmentId] == null) order += segment.segmentId
            byId[segment.segmentId] = segment
        }
        return order.mapNotNull { byId[it] }
    }

    /** Whether `narrativeText` is a truncated mid-stream prefix of a longer completed `historyText`. */
    fun isTruncatedPrefix(narrativeText: String, historyText: String): Boolean {
        val narrativeTrimmed = narrativeText.trim()
        val historyTrimmed = historyText.trim()
        if (narrativeTrimmed.isEmpty() || historyTrimmed.isEmpty()) return false
        return historyTrimmed.length > narrativeTrimmed.length && historyTrimmed.startsWith(narrativeTrimmed)
    }

    /** Whether an unanchored (`anchorSeq == null`) segment legitimately belongs to the tail turn. */
    fun claimsUnanchored(
        segment: TurnNarrativeSegment,
        forTurn: Int?,
        turnStartedAtMillis: Long? = null,
    ): Boolean {
        if (segment.anchorSeq != null) return false
        val segmentTurn = segment.turn
        if (segmentTurn != null && forTurn != null && segmentTurn != forTurn) return false
        if (segment.isLive) return true
        if (turnStartedAtMillis != null && segment.startedAt > 0) {
            val earliest = turnStartedAtMillis - 120_000L
            if (segment.startedAt < earliest) return false
        }
        return true
    }

    /** Whether the narrative state genuinely represents live in-flight work for the session. */
    fun isSessionLive(
        state: NarrativeState,
        latestTurn: ConversationTurn?,
        sessionRunning: Boolean?,
    ): Boolean {
        val ordered = state.orderedSegments
        val liveSegments = ordered.filter { it.isLive }
        if (liveSegments.isEmpty()) return false
        if (sessionRunning == true) return true
        if (latestTurn != null && latestTurn.endSeq != null && !latestTurn.isRunning) {
            return liveSegments.any { segment ->
                !isSupersededLiveSegment(segment, ordered, latestTurn)
            }
        }
        return true
    }

    /** A live row left behind by an older turn, or already followed by this turn's settled work. */
    fun isSupersededLiveSegment(
        segment: TurnNarrativeSegment,
        ordered: List<TurnNarrativeSegment>,
        latestTurn: ConversationTurn,
    ): Boolean {
        val segmentTurn = segment.turn
        val turn = latestTurn.turn
        if (segmentTurn != null && turn != null && segmentTurn < turn) return true
        val anchor = segment.anchorSeq
        val orderSeq = latestTurn.orderSeq
        if (anchor != null && orderSeq != null && anchor < orderSeq) return true
        if (isFreshLocalPending(segment, afterEndedAtMillis = latestTurn.endedAtMillis)) return false
        val index = ordered.indexOfFirst { it.segmentId == segment.segmentId }
        if (index < 0) return false
        return ordered.drop(index + 1).any { later ->
            if (later.isLive) return@any false
            val laterTurn = later.turn
            val laterAnchor = later.anchorSeq
            val turnCovers = laterTurn != null && turn != null && laterTurn >= turn
            val anchorCovers = laterAnchor != null && orderSeq != null && laterAnchor >= orderSeq
            turnCovers || anchorCovers
        }
    }

    /** An optimistic send that started after the latest turn had already ended. */
    fun isFreshLocalPending(segment: TurnNarrativeSegment, afterEndedAtMillis: Long?): Boolean {
        if (!segment.segmentId.startsWith("local-pending-")) return false
        if (afterEndedAtMillis == null) return false
        return segment.startedAt > afterEndedAtMillis
    }

    private fun sameTurn(segment: TurnNarrativeSegment, turnNumber: Int?): Boolean {
        val segmentTurn = segment.turn ?: return false
        if (turnNumber == null) return false
        return segmentTurn == turnNumber
    }

    private fun turnMismatch(segment: TurnNarrativeSegment, turnNumber: Int?): Boolean {
        val segmentTurn = segment.turn ?: return false
        if (turnNumber == null) return false
        return segmentTurn != turnNumber
    }

    private fun nextUserBoundary(
        after: Int,
        inItems: List<NarrativeTurnLayoutItem>,
        nextAnchorSeq: Long?,
    ): Long? {
        val rest = (after + 1) until inItems.size
        val next = rest.firstOrNull { inItems[it].role == NarrativeTurnLayoutItem.Role.USER }
        if (next != null) return inItems[next].seq ?: nextAnchorSeq
        return nextAnchorSeq
    }

    private fun matchesUser(
        segment: TurnNarrativeSegment,
        item: NarrativeTurnLayoutItem,
        isFirst: Boolean,
        isLast: Boolean,
        nextBoundary: Long?,
        turnNumber: Int?,
        orderSeq: Long?,
        claimsUnanchoredTail: Boolean,
        turnStartedAtMillis: Long?,
    ): Boolean {
        if (turnMismatch(segment, turnNumber)) return false
        val anchor = segment.anchorSeq
        if (anchor == null) {
            if (!isLast || !claimsUnanchoredTail) return false
            return claimsUnanchored(segment, turnNumber, turnStartedAtMillis)
        }
        if (sameTurn(segment, turnNumber) && isFirst) {
            if (nextBoundary != null && anchor >= nextBoundary) return false
            return true
        }
        val lower: Long? = if (isFirst) {
            listOfNotNull(orderSeq, item.seq).minOrNull()
        } else {
            item.seq ?: orderSeq
        }
        if (lower != null && anchor < lower) return false
        if (nextBoundary != null && anchor >= nextBoundary) return false
        return lower != null
    }

    private fun owns(
        segment: TurnNarrativeSegment,
        turnNumber: Int?,
        orderSeq: Long?,
        items: List<NarrativeTurnLayoutItem>,
        userIndexes: List<Int>,
        nextAnchorSeq: Long?,
        claimsUnanchoredTail: Boolean,
        turnStartedAtMillis: Long?,
    ): Boolean {
        if (turnMismatch(segment, turnNumber)) return false
        val anchor = segment.anchorSeq
        if (anchor == null) {
            if (!claimsUnanchoredTail) return false
            return claimsUnanchored(segment, turnNumber, turnStartedAtMillis)
        }
        if (sameTurn(segment, turnNumber)) return true
        val lower: Long? = if (userIndexes.isEmpty()) {
            orderSeq
        } else {
            listOfNotNull(orderSeq, items[userIndexes.first()].seq).minOrNull()
        }
        if (lower != null && anchor < lower) return false
        if (nextAnchorSeq != null && anchor >= nextAnchorSeq) return false
        return lower != null
    }

    private val TRIVIAL_KINDS: Set<NarrativeActionKind> = setOf(
        NarrativeActionKind.READ,
        NarrativeActionKind.WRITE,
        NarrativeActionKind.EDIT,
        NarrativeActionKind.SEARCH,
        NarrativeActionKind.COMMAND,
        NarrativeActionKind.BROWSER,
        NarrativeActionKind.TOOL,
    )

    private data class IndexedAction(val index: Int, val action: NarrativeAction)

    private fun stableSettle(items: List<IndexedAction>): List<IndexedAction> {
        val byCompletion = items.sortedWith { lhs, rhs ->
            val left = lhs.action.endedAt ?: lhs.action.startedAt ?: 0L
            val right = rhs.action.endedAt ?: rhs.action.startedAt ?: 0L
            if (left != right) left.compareTo(right) else lhs.index.compareTo(rhs.index)
        }
        val batches = mutableListOf<MutableList<IndexedAction>>()
        for (item in byCompletion) {
            val last = batches.lastOrNull()
            if (last != null && belongs(item, last)) {
                last += item
            } else {
                batches += mutableListOf(item)
            }
        }
        return batches.flatMap { batch -> batch.sortedBy { it.index } }
    }

    /**
     * A short action joins the open batch when it finishes in the same instant and
     * overlapped the work already in that batch.
     */
    private fun belongs(item: IndexedAction, batch: List<IndexedAction>): Boolean {
        if (item.action.longRunning) return false
        if (batch.any { it.action.longRunning }) return false
        val end = item.action.endedAt ?: return false
        val ends = batch.mapNotNull { it.action.endedAt }
        val earliest = ends.minOrNull() ?: return false
        val latest = ends.maxOrNull() ?: return false
        if (end < earliest) return false
        if (end - earliest > BATCH_WINDOW_MS) return false
        if (end - latest > BATCH_WINDOW_MS) return false
        val start = item.action.startedAt ?: end
        return start <= latest
    }

    private fun makeGroup(target: String, children: List<NarrativeAction>): NarrativeAction {
        val chinese = children.any {
            containsHan(it.presentText) || containsHan(it.pastText)
        }
        val kind = dominantKind(children)
        val count = children.size
        val running = children.any { it.status == NarrativeActionStatus.RUNNING }
        val status = groupStatus(children)
        val verb = verb(kind, chinese = chinese, count = count, target = target)
        val added = children.mapNotNull { it.addedLines }.sum()
        val deleted = children.mapNotNull { it.deletedLines }.sum()
        val started = children.mapNotNull { it.startedAt }.minOrNull()
        val ended = children.mapNotNull { it.endedAt }.maxOrNull()
        return NarrativeAction(
            id = "group:" + children.joinToString("+") { it.id },
            kind = NarrativeActionKind.GROUP,
            status = status,
            presentText = verb.first,
            pastText = verb.second,
            target = target,
            fileExt = children.mapNotNull { it.fileExt }.firstOrNull(),
            lineRange = null,
            addedLines = added.takeIf { it > 0 },
            deletedLines = deleted.takeIf { it > 0 },
            startedAt = started,
            endedAt = if (running) null else ended,
            longRunning = children.any { it.longRunning },
            delegation = null,
            children = children,
        )
    }

    private fun groupStatus(children: List<NarrativeAction>): NarrativeActionStatus {
        if (children.any { it.status == NarrativeActionStatus.RUNNING }) return NarrativeActionStatus.RUNNING
        if (children.any { it.status == NarrativeActionStatus.FAILED }) return NarrativeActionStatus.FAILED
        if (children.any { it.status == NarrativeActionStatus.REJECTED }) return NarrativeActionStatus.REJECTED
        if (children.any { it.status == NarrativeActionStatus.INTERRUPTED }) return NarrativeActionStatus.INTERRUPTED
        return NarrativeActionStatus.DONE
    }

    private fun dominantKind(children: List<NarrativeAction>): NarrativeActionKind {
        val counts = HashMap<NarrativeActionKind, Int>()
        for (child in children) counts[child.kind] = (counts[child.kind] ?: 0) + 1
        // Match Swift's `max`: highest count, and on a tie the lexicographically
        // smaller raw value (its comparator orders larger raw values first).
        return counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<NarrativeActionKind, Int>> { it.value }
                    .thenBy { it.key.wire },
            )
            .firstOrNull()
            ?.key ?: NarrativeActionKind.TOOL
    }

    private fun verb(
        kind: NarrativeActionKind,
        chinese: Boolean,
        count: Int,
        target: String,
    ): Pair<String, String> {
        if (chinese) {
            val (presentVerb, pastVerb) = when (kind) {
                NarrativeActionKind.READ, NarrativeActionKind.SEARCH -> "查阅" to "查阅"
                NarrativeActionKind.WRITE, NarrativeActionKind.EDIT -> "修改" to "修改"
                NarrativeActionKind.COMMAND -> "运行" to "运行"
                NarrativeActionKind.BROWSER -> "查看" to "查看"
                else -> "处理" to "处理"
            }
            return "正在多处$presentVerb $target（$count 处）" to "已$pastVerb $target（$count 处）"
        }
        val (presentVerb, pastVerb) = when (kind) {
            NarrativeActionKind.READ, NarrativeActionKind.SEARCH -> "Reading" to "Read"
            NarrativeActionKind.WRITE, NarrativeActionKind.EDIT -> "Editing" to "Edited"
            NarrativeActionKind.COMMAND -> "Running" to "Ran"
            NarrativeActionKind.BROWSER -> "Opening" to "Opened"
            else -> "Working through" to "Worked through"
        }
        return "$presentVerb $target ($count)" to "$pastVerb $target ($count)"
    }

    private fun containsHan(text: String): Boolean = text.any { it in '\u4E00'..'\u9FFF' }
}

/** Applies narrative events onto one session. */
class NarrativeStore(initialState: NarrativeState) {
    constructor(sessionId: String) : this(NarrativeState(sessionId = sessionId))

    var state: NarrativeState = initialState
        private set

    fun apply(event: NarrativeEvent) {
        state = NarrativeReducer.reduce(state, event)
    }

    /** A dropped link keeps the list and says the row is interrupted. */
    fun markLinkInterrupted(focus: String) {
        state = NarrativeReducer.markLinkInterrupted(state, focus)
    }
}

/** The pure event rules. */
object NarrativeReducer {
    fun reduce(state: NarrativeState, event: NarrativeEvent): NarrativeState = when (event) {
        is NarrativeEvent.Update -> applyUpdate(state, event.update)
        is NarrativeEvent.Answer -> applyAnswer(state, event.answer)
        is NarrativeEvent.Snapshot -> applySnapshot(state, event.snapshot)
    }

    /**
     * Decode one server event, or `null` when the name is not a narrative event or
     * the payload is malformed.
     */
    fun decode(name: String, data: JsonElement?): NarrativeEvent? = when (name) {
        "narrative.update" -> data?.let { NarrativeJson.update(it) }?.let { NarrativeEvent.Update(it) }
        "narrative.answer" -> data?.let { NarrativeJson.answer(it) }?.let { NarrativeEvent.Answer(it) }
        else -> null
    }

    fun markLinkInterrupted(state: NarrativeState, focus: String): NarrativeState {
        val next = state.copy(
            segments = state.segments.map { segment ->
                if (!segment.isLive) return@map segment
                segment.copy(
                    phase = NarrativePhase.INTERRUPTED,
                    focus = if (focus.isNotEmpty()) focus else segment.focus,
                )
            },
        )
        return next
    }

    fun applyUpdate(state: NarrativeState, update: NarrativeUpdateEvent): NarrativeState {
        if (update.sessionId != state.sessionId) return state
        if (update.revision < state.revision) return state
        val segments = state.segments.toMutableList()
        val index = segments.indexOfFirst { it.segmentId == update.segment.segmentId }
        if (index >= 0) {
            segments[index] = update.segment
        } else {
            segments += update.segment
        }
        return state.copy(
            revision = update.revision,
            segments = segments.sortedWith(TurnNarrativeSegment.READING_ORDER),
            provenance = update.provenance ?: state.provenance,
        )
    }

    fun applyAnswer(state: NarrativeState, answer: NarrativeAnswerEvent): NarrativeState {
        if (answer.sessionId != state.sessionId) return state
        val current = state.answers[answer.segmentId] ?: NarrativeAnswerState(
            segmentId = answer.segmentId,
            turn = answer.turn,
            text = "",
            final = false,
        )
        val text = if (answer.full) answer.delta else current.text + answer.delta
        val updated = current.copy(
            text = text,
            final = current.final || answer.final,
            turn = answer.turn ?: current.turn,
        )
        return state.copy(answers = state.answers + (answer.segmentId to updated))
    }

    fun applySnapshot(state: NarrativeState, snapshot: SessionNarrativeSnapshot): NarrativeState {
        if (snapshot.sessionId != state.sessionId) return state
        if (snapshot.revision < state.revision) return state
        var next = state.copy(
            revision = snapshot.revision,
            segments = NarrativeState(
                sessionId = snapshot.sessionId,
                segments = snapshot.segments,
            ).orderedSegments,
            provenance = snapshot.provenance ?: state.provenance,
        )
        val active = snapshot.activeAnswer
        if (active != null) {
            next = applyAnswer(next, active)
        }
        return next
    }
}
