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

    /**
     * Place each process row under the user bubble it belongs to, and never after
     * the answer.
     *
     * Turn numbers win over log positions. A segment whose turn differs is not this
     * turn's, even when a rounded `orderSeq` puts its anchor inside this turn's
     * window. A segment whose turn matches stays here even when the cached
     * `orderSeq` or user `seq` was rounded upward past the anchor. Segments that
     * still have no turn number keep the seq window, and the first user bubble's
     * lower bound is the lesser of the turn start and that bubble's seq so a
     * TurnStart anchor is not left over.
     *
     * Anything that belongs and was not placed under a bubble is inserted at the
     * last user bubble's process slot, which is before that bubble's answer.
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

        fun take(matched: List<TurnNarrativeSegment>, id: String) {
            val fresh = matched
                .filter { placed.add(it.segmentId) }
                .sortedWith(TurnNarrativeSegment.READING_ORDER)
            if (fresh.isEmpty()) return
            rows += NarrativeTurnLayout.Row.Narrative(id = id, segmentIds = fresh.map { it.segmentId })
        }

        if (userIndexes.isEmpty() && !isNoticeOnly) {
            take(owned, "narrative-leading")
        }

        var lastUserSlot: Int? = null
        var lastUserId: String? = null
        for (index in items.indices) {
            val item = items[index]
            when (item.role) {
                NarrativeTurnLayoutItem.Role.USER -> {
                    rows += NarrativeTurnLayout.Row.Item(item.id)
                    val isFirst = index == userIndexes.firstOrNull()
                    val isLast = index == userIndexes.lastOrNull()
                    val matched = segments.filter { segment ->
                        matchesUser(
                            segment = segment,
                            item = item,
                            isFirst = isFirst,
                            isLast = isLast,
                            nextBoundary = nextUserBoundary(
                                after = index,
                                inItems = items,
                                nextAnchorSeq = nextAnchorSeq,
                            ),
                            turnNumber = turnNumber,
                            orderSeq = orderSeq,
                            claimsUnanchoredTail = claimsUnanchoredTail,
                            turnStartedAtMillis = turnStartedAtMillis,
                        )
                    }
                    take(matched, "narrative-${item.id}")
                    lastUserSlot = rows.size
                    lastUserId = item.id
                }

                NarrativeTurnLayoutItem.Role.ASSISTANT,
                NarrativeTurnLayoutItem.Role.OTHER,
                -> rows += NarrativeTurnLayout.Row.Item(item.id)
            }
        }

        val slot = lastUserSlot
        val userId = lastUserId
        if (slot != null && userId != null) {
            val leftovers = owned
                .filter { it.segmentId !in placed }
                .sortedWith(TurnNarrativeSegment.READING_ORDER)
            if (leftovers.isNotEmpty()) {
                val ids = leftovers.map { it.segmentId }
                if (slot > 0) {
                    val previous = rows[slot - 1]
                    if (previous is NarrativeTurnLayout.Row.Narrative && previous.id == "narrative-$userId") {
                        val existing = previous.segmentIds + ids
                        val ordered = existing
                            .mapNotNull { segmentId -> segments.firstOrNull { it.segmentId == segmentId } }
                            .sortedWith(TurnNarrativeSegment.READING_ORDER)
                            .map { it.segmentId }
                        rows[slot - 1] = NarrativeTurnLayout.Row.Narrative(previous.id, ordered)
                    } else {
                        rows.add(slot, NarrativeTurnLayout.Row.Narrative("narrative-$userId", ids))
                    }
                } else {
                    rows.add(slot, NarrativeTurnLayout.Row.Narrative("narrative-$userId", ids))
                }
            }
        }

        return NarrativeTurnLayout(rows = rows, ownedSegmentIds = owned.map { it.segmentId }.toSet())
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
