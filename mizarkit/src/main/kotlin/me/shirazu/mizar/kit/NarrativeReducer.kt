package me.shirazu.mizar.kit

import me.shirazu.mizar.kit.core.withCore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.coreArray
import me.shirazu.mizar.kit.core.coreBool
import me.shirazu.mizar.kit.core.coreInt
import me.shirazu.mizar.kit.core.coreLong
import me.shirazu.mizar.kit.core.coreString
import me.shirazu.mizar.kit.core.coreStringValue
import me.shirazu.mizar.kit.core.parseCoreArray
import me.shirazu.mizar.kit.core.parseCoreJson
import me.shirazu.mizar.kit.core.parseCoreObject
import uniffi.mizar_ffi.NarrativeTurnRef

/**
 * Dance B and the lightweight same-target merge.
 *
 * The ordering, grouping, layout and visibility algorithms live in
 * `Mizar-Core` (`mizar-narrative`); these functions keep the Kotlin signatures
 * and convert the models to and from the 1.0.4 JSON shapes.
 */
object NarrativeFlow {
    /** Short actions that finish inside this window keep their original order. */
    const val BATCH_WINDOW_MS: Long = 150

    /** Split settled rows from the ones still running. */
    fun partition(items: List<NarrativeAction>): NarrativeFlowPartition {
        val json = withCore { core ->
            core.narrativePartitionJson(actionsJson(items))
        }
        return decodePartition(json)
    }

    /** Fold repeated trivial work on one target into a single `group`. */
    fun coalesce(items: List<NarrativeAction>): List<NarrativeAction> {
        val json = withCore { core ->
            core.narrativeCoalesceJson(actionsJson(items))
        }
        return decodeActions(json)
    }

    /** Group, then partition. The order the drawer draws. */
    fun present(items: List<NarrativeAction>): NarrativeFlowPartition {
        val json = withCore { core ->
            core.narrativePresentJson(actionsJson(items))
        }
        return decodePartition(json)
    }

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
        val encoded = JsonArray(
            entries.mapNotNull { entry ->
                when (entry) {
                    AssistantContentEntry.User -> JsonObject(mapOf("kind" to JsonPrimitive("user")))
                    is AssistantContentEntry.Message -> JsonObject(
                        listOfNotNull(
                            "kind" to JsonPrimitive("message"),
                            "id" to JsonPrimitive(entry.id),
                            "seq" to (entry.seq?.let { JsonPrimitive(it) } ?: JsonNull),
                            "text" to JsonPrimitive(entry.text),
                        ).toMap(),
                    )
                    is AssistantContentEntry.Segment -> JsonObject(
                        listOfNotNull(
                            "kind" to JsonPrimitive("segment"),
                            "segment" to NarrativeJson.encodeSegment(entry.segment),
                            "answerText" to (entry.answerText?.let { JsonPrimitive(it) } ?: JsonNull),
                        ).toMap(),
                    )
                }
            },
        ).toString()
        val defended = JsonArray(defendedTruncatedSegmentIds.sorted().map { JsonPrimitive(it) }).toString()
        val json = withCore { core ->
            core.narrativeAssistantVisibilityJson(encoded, defended)
        }
        val obj = parseCoreObject(json)
            ?: return AssistantContentVisibility(emptySet(), emptySet())
        return AssistantContentVisibility(
            hiddenMessageIds = obj.coreArray("hiddenMessageIds").mapNotNull { it.coreStringValue() }.toSet(),
            hiddenAnswerSegmentIds = obj.coreArray("hiddenAnswerSegmentIds").mapNotNull { it.coreStringValue() }.toSet(),
        )
    }

    /** Interleave each prompt interval's process rows and conversation items by sequence. */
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
        val itemsJson = JsonArray(
            items.map { item ->
                JsonObject(
                    listOfNotNull(
                        "id" to JsonPrimitive(item.id),
                        "seq" to (item.seq?.let { JsonPrimitive(it) } ?: JsonNull),
                        "role" to JsonPrimitive(
                            when (item.role) {
                                NarrativeTurnLayoutItem.Role.USER -> "user"
                                NarrativeTurnLayoutItem.Role.ASSISTANT -> "assistant"
                                NarrativeTurnLayoutItem.Role.OTHER -> "other"
                            },
                        ),
                    ).toMap(),
                )
            },
        ).toString()
        val segmentsJson = segmentsJson(segments)
        val json = withCore { core ->
            core.narrativeLayoutTurnJson(
                itemsJson = itemsJson,
                segmentsJson = segmentsJson,
                turnNumber = turnNumber?.toLong(),
                orderSeq = orderSeq,
                nextAnchorSeq = nextAnchorSeq,
                claimsUnanchoredTail = claimsUnanchoredTail,
                turnStartedAtMs = turnStartedAtMillis,
                isNoticeOnly = isNoticeOnly,
            )
        }
        val obj = parseCoreObject(json) ?: return NarrativeTurnLayout(emptyList(), emptySet())
        val rows = obj.coreArray("rows").mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            when (row.coreString("kind")) {
                "narrative" -> NarrativeTurnLayout.Row.Narrative(
                    id = row.coreString("id") ?: return@mapNotNull null,
                    segmentIds = row.coreArray("segmentIds").mapNotNull { it.coreStringValue() },
                )
                else -> NarrativeTurnLayout.Row.Item(row.coreString("id") ?: return@mapNotNull null)
            }
        }
        val owned = obj.coreArray("ownedSegmentIds").mapNotNull { it.coreStringValue() }.toSet()
        return NarrativeTurnLayout(rows = rows, ownedSegmentIds = owned)
    }

    /** Segments that belong between this prompt and the next one. */
    fun segments(
        anchorSeq: Long?,
        nextAnchorSeq: Long?,
        inSegments: List<TurnNarrativeSegment>,
    ): List<TurnNarrativeSegment> {
        val json = withCore { core ->
            core.narrativeSegmentsJson(anchorSeq, nextAnchorSeq, segmentsJson(inSegments))
        }
        return decodeSegments(json)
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
        val cachedJson = optionalSegmentsJson(cached)
        val freshJson = optionalSegmentsJson(fresh)
        val result = withCore { core -> core.narrativeUnionJson(cachedJson, freshJson) }
        if (result == "null") return null
        val array = parseCoreArray(result)
            ?: throw IllegalStateException("Mizar-Core returned an invalid narrative union")
        return array.mapNotNull { NarrativeJson.segment(it) }
    }

    /** Whether `narrativeText` is a truncated mid-stream prefix of a longer completed `historyText`. */
    fun isTruncatedPrefix(narrativeText: String, historyText: String): Boolean =
        withCore { core -> core.narrativeIsTruncatedPrefix(narrativeText, historyText) }

    /** Whether an unanchored (`anchorSeq == null`) segment legitimately belongs to the tail turn. */
    fun claimsUnanchored(
        segment: TurnNarrativeSegment,
        forTurn: Int?,
        turnStartedAtMillis: Long? = null,
    ): Boolean = withCore { core ->
        core.narrativeClaimsUnanchored(
            segmentJson = NarrativeJson.encodeSegment(segment).toString(),
            turnNumber = forTurn?.toLong(),
            turnStartedAtMs = turnStartedAtMillis,
        )
    }

    /** Whether the narrative state genuinely represents live in-flight work for the session. */
    fun isSessionLive(
        state: NarrativeState,
        latestTurn: ConversationTurn?,
        sessionRunning: Boolean?,
    ): Boolean {
        val stateJson = NarrativeJson.encodeState(state).toString()
        val turn = latestTurn?.let { latest ->
            NarrativeTurnRef(
                turn = latest.turn?.toLong(),
                lastTurn = null,
                endedAtMs = latest.endedAtMillis,
                endInferred = null,
                firstSeq = latest.startSeq,
                endSeq = latest.endSeq,
                itemSeqs = latest.items.mapNotNull { it.seq },
            )
        }
        return runCatching {
            withCore { core ->
                core.narrativeIsSessionLive(stateJson, turn, sessionRunning)
            }
        }.getOrDefault(false)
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

    private fun actionsJson(items: List<NarrativeAction>): String =
        JsonArray(items.map { NarrativeJson.encodeAction(it) }).toString()

    private fun decodeActions(json: String): List<NarrativeAction> =
        parseCoreArray(json)?.mapNotNull { NarrativeJson.action(it) }.orEmpty()

    private fun decodePartition(json: String): NarrativeFlowPartition {
        val obj = parseCoreObject(json)
            ?: return NarrativeFlowPartition(emptyList(), emptyList())
        return NarrativeFlowPartition(
            completedFlow = obj.coreArray("completedFlow").mapNotNull { NarrativeJson.action(it) },
            activeCluster = obj.coreArray("activeCluster").mapNotNull { NarrativeJson.action(it) },
        )
    }

    private fun segmentsJson(segments: List<TurnNarrativeSegment>): String =
        JsonArray(segments.map { NarrativeJson.encodeSegment(it) }).toString()

    private fun optionalSegmentsJson(segments: List<TurnNarrativeSegment>?): String =
        if (segments == null) "null" else segmentsJson(segments)

    private fun decodeSegments(json: String): List<TurnNarrativeSegment> =
        parseCoreArray(json)?.mapNotNull { NarrativeJson.segment(it) }.orEmpty()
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

/** The pure event rules; reduction and decoding run in `Mizar-Core`. */
object NarrativeReducer {
    fun reduce(state: NarrativeState, event: NarrativeEvent): NarrativeState {
        val stateJson = NarrativeJson.encodeState(state).toString()
        val eventJson = encodeEvent(event).toString()
        val reduced = runCatching {
            withCore { core -> core.narrativeReduceJson(stateJson, eventJson) }
        }.getOrNull() ?: return state
        return parseCoreJson(reduced)?.let { NarrativeJson.state(it) } ?: state
    }

    /**
     * Decode one server event, or `null` when the name is not a narrative event or
     * the payload is malformed.
     */
    fun decode(name: String, data: JsonElement?): NarrativeEvent? {
        if (data == null) return null
        val tagged = withCore { core ->
            core.narrativeDecodeEventJson(name, data.toString())
        }
        if (tagged.isEmpty()) return null
        val root = parseCoreObject(tagged) ?: return null
        val payload = root["event"] ?: return null
        return when (root.coreString("kind")) {
            "update" -> NarrativeJson.update(payload)?.let { NarrativeEvent.Update(it) }
            "answer" -> NarrativeJson.answer(payload)?.let { NarrativeEvent.Answer(it) }
            "snapshot" -> NarrativeJson.snapshot(payload)?.let { NarrativeEvent.Snapshot(it) }
            else -> null
        }
    }

    fun markLinkInterrupted(state: NarrativeState, focus: String): NarrativeState {
        val stateJson = NarrativeJson.encodeState(state).toString()
        val next = runCatching {
            withCore { core -> core.narrativeMarkLinkInterruptedJson(stateJson, focus) }
        }.getOrNull() ?: return state
        return parseCoreJson(next)?.let { NarrativeJson.state(it) } ?: state
    }

    private fun encodeEvent(event: NarrativeEvent): JsonObject = when (event) {
        is NarrativeEvent.Update -> JsonObject(
            mapOf(
                "kind" to JsonPrimitive("update"),
                "event" to NarrativeJson.encodeUpdate(event.update),
            ),
        )
        is NarrativeEvent.Answer -> JsonObject(
            mapOf(
                "kind" to JsonPrimitive("answer"),
                "event" to NarrativeJson.encodeAnswer(event.answer),
            ),
        )
        is NarrativeEvent.Snapshot -> JsonObject(
            mapOf(
                "kind" to JsonPrimitive("snapshot"),
                "event" to NarrativeJson.encodeSnapshot(event.snapshot),
            ),
        )
    }
}
