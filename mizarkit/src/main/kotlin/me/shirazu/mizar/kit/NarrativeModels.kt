package me.shirazu.mizar.kit

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * The `narrative.v1` and `delegation.portal.v1` wire models.
 *
 * Ported from iOS `NarrativeModels.swift`. One shape covers the live push, the
 * reconnect snapshot, the history page and the on-disk cache. Field names match the
 * contract verbatim, and every decoder is tolerant in the same places as iOS:
 * unknown phases/kinds/statuses degrade, an absent `archived` is false, and an
 * answer's desktop `text`/`full` spellings are accepted.
 */

/** The phone's interface language as the handshake reports it. */
object MizarClientLocale {
    /** `"zh"` when the language code starts with `zh`, otherwise `"en"`. */
    fun wireCode(languageTag: String?): String {
        val code = languageTag?.trim().orEmpty()
        return if (code.startsWith("zh", ignoreCase = true)) "zh" else "en"
    }
}

/** Where a narrative segment is in its life. */
@Serializable(with = NarrativePhaseSerializer::class)
enum class NarrativePhase(val wire: String) {
    STARTING("starting"),
    RUNNING("running"),
    WAITING_APPROVAL("waiting_approval"),
    WAITING_USER("waiting_user"),
    COMPLETED("completed"),
    INTERRUPTED("interrupted"),
    STALLED("stalled"),
    ;

    /** Whether the header should still shimmer. */
    val isLive: Boolean
        get() = this == STARTING || this == RUNNING || this == WAITING_APPROVAL || this == WAITING_USER

    companion object {
        /** An unknown or missing phase degrades to [RUNNING], matching iOS. */
        fun fromWire(raw: String?): NarrativePhase = entries.firstOrNull { it.wire == raw } ?: RUNNING
    }
}

/** What one micro-action is. */
@Serializable(with = NarrativeActionKindSerializer::class)
enum class NarrativeActionKind(val wire: String) {
    READ("read"),
    WRITE("write"),
    EDIT("edit"),
    SEARCH("search"),
    COMMAND("command"),
    BROWSER("browser"),
    REMOTE("remote"),
    SUBAGENT("subagent"),
    TOOL("tool"),
    GROUP("group"),
    ;

    companion object {
        /** An unknown or missing kind degrades to [TOOL], matching iOS. */
        fun fromWire(raw: String?): NarrativeActionKind = entries.firstOrNull { it.wire == raw } ?: TOOL
    }
}

/** Whether a micro-action is still going, and how it ended. */
@Serializable(with = NarrativeActionStatusSerializer::class)
enum class NarrativeActionStatus(val wire: String) {
    RUNNING("running"),
    DONE("done"),
    FAILED("failed"),
    REJECTED("rejected"),
    INTERRUPTED("interrupted"),
    ;

    /** Whether this row has settled and should leave the active cluster. */
    val isSettled: Boolean get() = this != RUNNING

    companion object {
        /** An unknown or missing status degrades to [DONE], matching iOS. */
        fun fromWire(raw: String?): NarrativeActionStatus = entries.firstOrNull { it.wire == raw } ?: DONE
    }
}

/** A quiet thinking gap at the bottom of the action list. */
@Serializable(with = NarrativeThinkingSerializer::class)
data class NarrativeThinking(
    val active: Boolean,
    val startedAt: Long? = null,
    val elapsedMs: Long? = null,
)

/** Where an AGI Mizar Remote delegation went, as seen from the caller. */
@Serializable(with = DelegationTargetSerializer::class)
data class DelegationTarget(
    val delegationId: String,
    val route: String,
    /** Absent when the delegation stays on this phone. */
    val targetHostId: String?,
    val targetHostName: String,
    val targetEngine: String,
    val targetSessionId: String,
    val archived: Boolean = false,
)

/** Where a delegated sub-agent session came from. */
@Serializable(with = DelegationProvenanceSerializer::class)
data class DelegationProvenance(
    val delegationId: String,
    val route: String,
    val callerHostId: String,
    val callerHostName: String,
    val callerEngine: String,
    val callerSessionId: String,
    val callerTitle: String? = null,
    val promptPreview: String? = null,
)

/** One micro-action, or a deterministic group of them. */
@Serializable(with = NarrativeActionSerializer::class)
data class NarrativeAction(
    val id: String,
    val kind: NarrativeActionKind,
    val status: NarrativeActionStatus,
    val presentText: String,
    val pastText: String,
    val target: String? = null,
    /** Workspace path for a file action, when the host sent one. */
    val filePath: String? = null,
    val fileExt: String? = null,
    val lineRange: String? = null,
    val addedLines: Int? = null,
    val deletedLines: Int? = null,
    val startedAt: Long? = null,
    val endedAt: Long? = null,
    val longRunning: Boolean = false,
    val delegation: DelegationTarget? = null,
    val children: List<NarrativeAction> = emptyList(),
) {
    /** Whether this row has settled and should leave the active cluster. */
    val isSettled: Boolean get() = status.isSettled
}

/** One process row and the actions that belong under it. */
@Serializable(with = TurnNarrativeSegmentSerializer::class)
data class TurnNarrativeSegment(
    val segmentId: String,
    /** Absent for an engine that does not number turns. */
    val turn: Int? = null,
    /** Absent on the segment that was just opened, before its prompt has a log position. */
    val anchorSeq: Long? = null,
    val phase: NarrativePhase,
    val focus: String,
    val summary: String? = null,
    val startedAt: Long,
    val endedAt: Long? = null,
    val thinking: NarrativeThinking? = null,
    val items: List<NarrativeAction> = emptyList(),
) {
    val id: String get() = segmentId

    /** Whether the header should still shimmer. */
    val isLive: Boolean get() = phase.isLive

    companion object {
        /** Reading order: a known anchor first, an unanchored segment after it, then id. */
        fun readingOrder(lhs: TurnNarrativeSegment, rhs: TurnNarrativeSegment): Boolean {
            val left = lhs.anchorSeq
            val right = rhs.anchorSeq
            return when {
                left != null && right != null && left != right -> left < right
                left != null && right == null -> true
                left == null && right != null -> false
                else -> lhs.segmentId < rhs.segmentId
            }
        }

        val READING_ORDER: Comparator<TurnNarrativeSegment> =
            Comparator { lhs, rhs -> if (readingOrder(lhs, rhs)) -1 else if (readingOrder(rhs, lhs)) 1 else 0 }
    }
}

/**
 * The formal answer growing under one segment.
 *
 * `full` is the wire flag: `true` means `delta` replaces the answer, `false` means
 * `delta` is appended. A host that still sends the whole text in a string `full` is
 * read as one replacement so the phone does not drop the frame.
 */
@Serializable(with = NarrativeAnswerEventSerializer::class)
data class NarrativeAnswerEvent(
    val sessionId: String,
    val segmentId: String,
    val turn: Int? = null,
    val delta: String,
    val full: Boolean,
    val final: Boolean,
)

/** A live `"narrative.update"` push. */
@Serializable(with = NarrativeUpdateEventSerializer::class)
data class NarrativeUpdateEvent(
    val sessionId: String,
    val revision: Int,
    val segment: TurnNarrativeSegment,
    val provenance: DelegationProvenance? = null,
)

/** The `"session.narrative"` snapshot. */
@Serializable(with = SessionNarrativeSnapshotSerializer::class)
data class SessionNarrativeSnapshot(
    val sessionId: String,
    val revision: Int = 0,
    val segments: List<TurnNarrativeSegment> = emptyList(),
    val activeAnswer: NarrativeAnswerEvent? = null,
    val provenance: DelegationProvenance? = null,
)

/** The answer text accumulated for one segment. */
@Serializable(with = NarrativeAnswerStateSerializer::class)
data class NarrativeAnswerState(
    val segmentId: String,
    val turn: Int? = null,
    val text: String,
    val final: Boolean,
)

/** Everything the phone knows about one session's narrative. */
@Serializable(with = NarrativeStateSerializer::class)
data class NarrativeState(
    val sessionId: String,
    val revision: Int = 0,
    val segments: List<TurnNarrativeSegment> = emptyList(),
    val answers: Map<String, NarrativeAnswerState> = emptyMap(),
    val provenance: DelegationProvenance? = null,
) {
    /**
     * Segments ordered for a stable reading: known anchor, then id.
     *
     * A segment that has not been anchored yet sorts after every anchored one, so a
     * just-sent row does not jump above the history it follows.
     */
    val orderedSegments: List<TurnNarrativeSegment>
        get() = segments.sortedWith(TurnNarrativeSegment.READING_ORDER)
}

/** One inbound narrative fact. */
sealed interface NarrativeEvent {
    val sessionId: String

    data class Update(val update: NarrativeUpdateEvent) : NarrativeEvent {
        override val sessionId: String get() = update.sessionId
    }

    data class Answer(val answer: NarrativeAnswerEvent) : NarrativeEvent {
        override val sessionId: String get() = answer.sessionId
    }

    data class Snapshot(val snapshot: SessionNarrativeSnapshot) : NarrativeEvent {
        override val sessionId: String get() = snapshot.sessionId
    }
}

/** Completed rows above, still-running rows pinned at the bottom. */
data class NarrativeFlowPartition(
    val completedFlow: List<NarrativeAction>,
    val activeCluster: List<NarrativeAction>,
) {
    val all: List<NarrativeAction> get() = completedFlow + activeCluster
}

// ── JSON codec ────────────────────────────────────────────────────────────────

/**
 * Pure JSON readers/writers for the narrative wire shapes.
 *
 * [WIRE_JSON] can also decode and encode these models directly — each model has a
 * serializer that delegates here — but exposing the element-level operations keeps
 * the tolerant rules usable from caches and tests without a second encoding trip.
 */
object NarrativeJson {
    fun thinking(element: JsonElement): NarrativeThinking? = decodeThinkingImpl(element)
    fun delegationTarget(element: JsonElement): DelegationTarget? = decodeDelegationTargetImpl(element)
    fun provenance(element: JsonElement): DelegationProvenance? = decodeProvenanceImpl(element)
    fun action(element: JsonElement): NarrativeAction? = decodeActionImpl(element)
    fun segment(element: JsonElement): TurnNarrativeSegment? = decodeSegmentImpl(element)
    fun answer(element: JsonElement): NarrativeAnswerEvent? = decodeAnswerEventImpl(element)
    fun update(element: JsonElement): NarrativeUpdateEvent? = decodeUpdateImpl(element)
    fun snapshot(element: JsonElement): SessionNarrativeSnapshot? = decodeSnapshotImpl(element)
    fun answerState(element: JsonElement): NarrativeAnswerState? = decodeAnswerStateImpl(element)
    fun state(element: JsonElement): NarrativeState? = decodeStateImpl(element)

    fun encodeThinking(value: NarrativeThinking): JsonObject = encodeThinkingImpl(value)
    fun encodeDelegationTarget(value: DelegationTarget): JsonObject = encodeDelegationTargetImpl(value)
    fun encodeProvenance(value: DelegationProvenance): JsonObject = encodeProvenanceImpl(value)
    fun encodeAction(value: NarrativeAction): JsonObject = encodeActionImpl(value)
    fun encodeSegment(value: TurnNarrativeSegment): JsonObject = encodeSegmentImpl(value)
    fun encodeAnswer(value: NarrativeAnswerEvent): JsonObject = encodeAnswerEventImpl(value)
    fun encodeUpdate(value: NarrativeUpdateEvent): JsonObject = encodeUpdateImpl(value)
    fun encodeSnapshot(value: SessionNarrativeSnapshot): JsonObject = encodeSnapshotImpl(value)
    fun encodeAnswerState(value: NarrativeAnswerState): JsonObject = encodeAnswerStateImpl(value)
    fun encodeState(value: NarrativeState): JsonObject = encodeStateImpl(value)
}

private fun JsonElement.asObject(): JsonObject? = this as? JsonObject

private fun JsonObject.text(key: String): String? = this[key].stringValue()
private fun JsonObject.number(key: String): Long? = this[key].longValue()
private fun JsonObject.intNumber(key: String): Int? = this[key].intValue()
private fun JsonObject.flag(key: String): Boolean? = this[key].boolValue()

private fun decodeThinkingImpl(element: JsonElement): NarrativeThinking? {
    val obj = element.asObject() ?: return null
    return NarrativeThinking(
        active = obj.flag("active") ?: false,
        startedAt = obj.number("startedAt"),
        elapsedMs = obj.number("elapsedMs"),
    )
}

private fun encodeThinkingImpl(value: NarrativeThinking): JsonObject = jsonObjectOf(
    "active" to jsonBool(value.active),
    "startedAt" to value.startedAt?.let(::jsonLong),
    "elapsedMs" to value.elapsedMs?.let(::jsonLong),
)

private fun decodeDelegationTargetImpl(element: JsonElement): DelegationTarget? {
    val obj = element.asObject() ?: return null
    return DelegationTarget(
        delegationId = obj.text("delegationId") ?: return null,
        route = obj.text("route") ?: return null,
        targetHostId = obj.text("targetHostId"),
        targetHostName = obj.text("targetHostName") ?: return null,
        targetEngine = obj.text("targetEngine") ?: return null,
        targetSessionId = obj.text("targetSessionId") ?: return null,
        archived = obj.flag("archived") ?: false,
    )
}

private fun encodeDelegationTargetImpl(value: DelegationTarget): JsonObject = jsonObjectOf(
    "delegationId" to jsonString(value.delegationId),
    "route" to jsonString(value.route),
    "targetHostId" to value.targetHostId?.let(::jsonString),
    "targetHostName" to jsonString(value.targetHostName),
    "targetEngine" to jsonString(value.targetEngine),
    "targetSessionId" to jsonString(value.targetSessionId),
    "archived" to jsonBool(value.archived),
)

private fun decodeProvenanceImpl(element: JsonElement): DelegationProvenance? {
    val obj = element.asObject() ?: return null
    return DelegationProvenance(
        delegationId = obj.text("delegationId") ?: return null,
        route = obj.text("route") ?: return null,
        callerHostId = obj.text("callerHostId") ?: return null,
        callerHostName = obj.text("callerHostName") ?: return null,
        callerEngine = obj.text("callerEngine") ?: return null,
        callerSessionId = obj.text("callerSessionId") ?: return null,
        callerTitle = obj.text("callerTitle"),
        promptPreview = obj.text("promptPreview"),
    )
}

private fun encodeProvenanceImpl(value: DelegationProvenance): JsonObject = jsonObjectOf(
    "delegationId" to jsonString(value.delegationId),
    "route" to jsonString(value.route),
    "callerHostId" to jsonString(value.callerHostId),
    "callerHostName" to jsonString(value.callerHostName),
    "callerEngine" to jsonString(value.callerEngine),
    "callerSessionId" to jsonString(value.callerSessionId),
    "callerTitle" to value.callerTitle?.let(::jsonString),
    "promptPreview" to value.promptPreview?.let(::jsonString),
)

private fun decodeActionImpl(element: JsonElement): NarrativeAction? {
    val obj = element.asObject() ?: return null
    val id = obj.text("id") ?: return null
    val children = (obj["children"] as? JsonArray)
        ?.mapNotNull { decodeActionImpl(it) }
        .orEmpty()
    return NarrativeAction(
        id = id,
        kind = NarrativeActionKind.fromWire(obj.text("kind")),
        status = NarrativeActionStatus.fromWire(obj.text("status")),
        presentText = obj.text("presentText") ?: "",
        pastText = obj.text("pastText") ?: "",
        target = obj.text("target"),
        filePath = obj.text("filePath"),
        fileExt = obj.text("fileExt"),
        lineRange = obj.text("lineRange"),
        addedLines = obj.intNumber("addedLines"),
        deletedLines = obj.intNumber("deletedLines"),
        startedAt = obj.number("startedAt"),
        endedAt = obj.number("endedAt"),
        longRunning = obj.flag("longRunning") ?: false,
        delegation = obj["delegation"]?.let { decodeDelegationTargetImpl(it) },
        children = children,
    )
}

private fun encodeActionImpl(value: NarrativeAction): JsonObject = jsonObjectOf(
    "id" to jsonString(value.id),
    "kind" to jsonString(value.kind.wire),
    "status" to jsonString(value.status.wire),
    "presentText" to jsonString(value.presentText),
    "pastText" to jsonString(value.pastText),
    "target" to value.target?.let(::jsonString),
    "filePath" to value.filePath?.let(::jsonString),
    "fileExt" to value.fileExt?.let(::jsonString),
    "lineRange" to value.lineRange?.let(::jsonString),
    "addedLines" to value.addedLines?.let(::jsonInt),
    "deletedLines" to value.deletedLines?.let(::jsonInt),
    "startedAt" to value.startedAt?.let(::jsonLong),
    "endedAt" to value.endedAt?.let(::jsonLong),
    "longRunning" to jsonBool(value.longRunning),
    "delegation" to value.delegation?.let { encodeDelegationTargetImpl(it) },
    "children" to JsonArray(value.children.map { encodeActionImpl(it) }),
)

private fun decodeSegmentImpl(element: JsonElement): TurnNarrativeSegment? {
    val obj = element.asObject() ?: return null
    val segmentId = obj.text("segmentId") ?: return null
    val items = (obj["items"] as? JsonArray)
        ?.mapNotNull { decodeActionImpl(it) }
        .orEmpty()
    return TurnNarrativeSegment(
        segmentId = segmentId,
        turn = obj.intNumber("turn"),
        anchorSeq = obj.number("anchorSeq"),
        phase = NarrativePhase.fromWire(obj.text("phase")),
        focus = obj.text("focus") ?: "",
        summary = obj.text("summary"),
        startedAt = obj.number("startedAt") ?: 0L,
        endedAt = obj.number("endedAt"),
        thinking = obj["thinking"]?.let { decodeThinkingImpl(it) },
        items = items,
    )
}

private fun encodeSegmentImpl(value: TurnNarrativeSegment): JsonObject = jsonObjectOf(
    "segmentId" to jsonString(value.segmentId),
    "turn" to value.turn?.let(::jsonInt),
    "anchorSeq" to value.anchorSeq?.let(::jsonLong),
    "phase" to jsonString(value.phase.wire),
    "focus" to jsonString(value.focus),
    "summary" to value.summary?.let(::jsonString),
    "startedAt" to jsonLong(value.startedAt),
    "endedAt" to value.endedAt?.let(::jsonLong),
    "thinking" to value.thinking?.let { encodeThinkingImpl(it) },
    "items" to JsonArray(value.items.map { encodeActionImpl(it) }),
)

private fun decodeAnswerEventImpl(element: JsonElement): NarrativeAnswerEvent? {
    val obj = element.asObject() ?: return null
    val segmentId = obj.text("segmentId") ?: return null
    val sessionId = obj.text("sessionId") ?: ""
    val turn = obj.intNumber("turn")
    val final = obj.flag("final") ?: false

    val deltaElement = obj["delta"]
    val hasDelta = obj.containsKey("delta") && deltaElement !is JsonNull
    var decodedDelta = ""
    var usedDesktopText = false
    if (hasDelta) {
        decodedDelta = deltaElement.stringValue() ?: ""
    } else {
        val text = obj.text("text")
        if (text != null) {
            decodedDelta = text
            usedDesktopText = true
        }
    }

    var full = false
    var sawFullFlag = false
    val fullElement = obj["full"]
    if (obj.containsKey("full") && fullElement !is JsonNull) {
        sawFullFlag = true
        val bool = fullElement?.boolValue()
        if (bool != null) {
            full = bool
        } else {
            val replacement = fullElement?.stringValue()
            if (replacement != null && replacement.isNotEmpty()) {
                full = true
                decodedDelta = replacement
            } else {
                full = false
            }
        }
    }
    if (usedDesktopText && !sawFullFlag) {
        full = true
    }
    return NarrativeAnswerEvent(
        sessionId = sessionId,
        segmentId = segmentId,
        turn = turn,
        delta = decodedDelta,
        full = full,
        final = final,
    )
}

private fun encodeAnswerEventImpl(value: NarrativeAnswerEvent): JsonObject = jsonObjectOf(
    "sessionId" to jsonString(value.sessionId),
    "segmentId" to jsonString(value.segmentId),
    "turn" to value.turn?.let(::jsonInt),
    "delta" to jsonString(value.delta),
    "full" to jsonBool(value.full),
    "final" to jsonBool(value.final),
)

private fun decodeUpdateImpl(element: JsonElement): NarrativeUpdateEvent? {
    val obj = element.asObject() ?: return null
    val sessionId = obj.text("sessionId") ?: return null
    val segment = obj["segment"]?.let { decodeSegmentImpl(it) } ?: return null
    return NarrativeUpdateEvent(
        sessionId = sessionId,
        revision = obj.intNumber("revision") ?: 0,
        segment = segment,
        provenance = obj["provenance"]?.let { decodeProvenanceImpl(it) },
    )
}

private fun encodeUpdateImpl(value: NarrativeUpdateEvent): JsonObject = jsonObjectOf(
    "sessionId" to jsonString(value.sessionId),
    "revision" to jsonInt(value.revision),
    "segment" to encodeSegmentImpl(value.segment),
    "provenance" to value.provenance?.let { encodeProvenanceImpl(it) },
)

private fun decodeSnapshotImpl(element: JsonElement): SessionNarrativeSnapshot? {
    val obj = element.asObject() ?: return null
    val sessionId = obj.text("sessionId") ?: return null
    val segments = (obj["segments"] as? JsonArray)
        ?.mapNotNull { decodeSegmentImpl(it) }
        .orEmpty()
    var active = obj["activeAnswer"]?.let { decodeAnswerEventImpl(it) }
    if (active != null && active.sessionId.isEmpty()) {
        active = active.copy(sessionId = sessionId)
    }
    return SessionNarrativeSnapshot(
        sessionId = sessionId,
        revision = obj.intNumber("revision") ?: 0,
        segments = segments,
        activeAnswer = active,
        provenance = obj["provenance"]?.let { decodeProvenanceImpl(it) },
    )
}

private fun encodeSnapshotImpl(value: SessionNarrativeSnapshot): JsonObject = jsonObjectOf(
    "sessionId" to jsonString(value.sessionId),
    "revision" to jsonInt(value.revision),
    "segments" to JsonArray(value.segments.map { encodeSegmentImpl(it) }),
    "activeAnswer" to value.activeAnswer?.let { encodeAnswerEventImpl(it) },
    "provenance" to value.provenance?.let { encodeProvenanceImpl(it) },
)

private fun decodeAnswerStateImpl(element: JsonElement): NarrativeAnswerState? {
    val obj = element.asObject() ?: return null
    val segmentId = obj.text("segmentId") ?: return null
    return NarrativeAnswerState(
        segmentId = segmentId,
        turn = obj.intNumber("turn"),
        text = obj.text("text") ?: "",
        final = obj.flag("final") ?: false,
    )
}

private fun encodeAnswerStateImpl(value: NarrativeAnswerState): JsonObject = jsonObjectOf(
    "segmentId" to jsonString(value.segmentId),
    "turn" to value.turn?.let(::jsonInt),
    "text" to jsonString(value.text),
    "final" to jsonBool(value.final),
)

private fun decodeStateImpl(element: JsonElement): NarrativeState? {
    val obj = element.asObject() ?: return null
    val sessionId = obj.text("sessionId") ?: return null
    val segments = (obj["segments"] as? JsonArray)
        ?.mapNotNull { decodeSegmentImpl(it) }
        .orEmpty()
    val answers = LinkedHashMap<String, NarrativeAnswerState>()
    (obj["answers"] as? JsonObject)?.forEach { (key, value) ->
        decodeAnswerStateImpl(value)?.let { answers[key] = it }
    }
    return NarrativeState(
        sessionId = sessionId,
        revision = obj.intNumber("revision") ?: 0,
        segments = segments,
        answers = answers,
        provenance = obj["provenance"]?.let { decodeProvenanceImpl(it) },
    )
}

private fun encodeStateImpl(value: NarrativeState): JsonObject = jsonObjectOf(
    "sessionId" to jsonString(value.sessionId),
    "revision" to jsonInt(value.revision),
    "segments" to JsonArray(value.segments.map { encodeSegmentImpl(it) }),
    "answers" to JsonObject(value.answers.mapValues { encodeAnswerStateImpl(it.value) }),
    "provenance" to value.provenance?.let { encodeProvenanceImpl(it) },
)

// ── kotlinx.serialization plumbing ───────────────────────────────────────────

/** Shared JSON-only serializer bridge for the narrative models. */
abstract class NarrativeElementSerializer<T>(
    private val serialName: String,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(serialName)

    protected abstract fun toJson(value: T): JsonElement
    protected abstract fun fromJson(element: JsonElement): T?

    override fun serialize(encoder: Encoder, value: T) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("$serialName is JSON-only")
        json.encodeJsonElement(toJson(value))
    }

    override fun deserialize(decoder: Decoder): T {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("$serialName is JSON-only")
        return fromJson(json.decodeJsonElement())
            ?: throw SerializationException("malformed $serialName")
    }
}

private class NarrativeEnumSerializer<T>(
    name: String,
    private val wire: (T) -> String,
    private val parse: (String?) -> T,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: T) {
        encoder.encodeString(wire(value))
    }

    override fun deserialize(decoder: Decoder): T = parse(decoder.decodeString())
}

object NarrativePhaseSerializer : KSerializer<NarrativePhase> by NarrativeEnumSerializer(
    "NarrativePhase",
    { it.wire },
    { NarrativePhase.fromWire(it) },
)

object NarrativeActionKindSerializer : KSerializer<NarrativeActionKind> by NarrativeEnumSerializer(
    "NarrativeActionKind",
    { it.wire },
    { NarrativeActionKind.fromWire(it) },
)

object NarrativeActionStatusSerializer : KSerializer<NarrativeActionStatus> by NarrativeEnumSerializer(
    "NarrativeActionStatus",
    { it.wire },
    { NarrativeActionStatus.fromWire(it) },
)

object NarrativeThinkingSerializer : NarrativeElementSerializer<NarrativeThinking>("NarrativeThinking") {
    override fun toJson(value: NarrativeThinking): JsonElement = encodeThinkingImpl(value)
    override fun fromJson(element: JsonElement): NarrativeThinking? = decodeThinkingImpl(element)
}

object DelegationTargetSerializer : NarrativeElementSerializer<DelegationTarget>("DelegationTarget") {
    override fun toJson(value: DelegationTarget): JsonElement = encodeDelegationTargetImpl(value)
    override fun fromJson(element: JsonElement): DelegationTarget? = decodeDelegationTargetImpl(element)
}

object DelegationProvenanceSerializer : NarrativeElementSerializer<DelegationProvenance>("DelegationProvenance") {
    override fun toJson(value: DelegationProvenance): JsonElement = encodeProvenanceImpl(value)
    override fun fromJson(element: JsonElement): DelegationProvenance? = decodeProvenanceImpl(element)
}

object NarrativeActionSerializer : NarrativeElementSerializer<NarrativeAction>("NarrativeAction") {
    override fun toJson(value: NarrativeAction): JsonElement = encodeActionImpl(value)
    override fun fromJson(element: JsonElement): NarrativeAction? = decodeActionImpl(element)
}

object TurnNarrativeSegmentSerializer : NarrativeElementSerializer<TurnNarrativeSegment>("TurnNarrativeSegment") {
    override fun toJson(value: TurnNarrativeSegment): JsonElement = encodeSegmentImpl(value)
    override fun fromJson(element: JsonElement): TurnNarrativeSegment? = decodeSegmentImpl(element)
}

object NarrativeAnswerEventSerializer : NarrativeElementSerializer<NarrativeAnswerEvent>("NarrativeAnswerEvent") {
    override fun toJson(value: NarrativeAnswerEvent): JsonElement = encodeAnswerEventImpl(value)
    override fun fromJson(element: JsonElement): NarrativeAnswerEvent? = decodeAnswerEventImpl(element)
}

object NarrativeUpdateEventSerializer : NarrativeElementSerializer<NarrativeUpdateEvent>("NarrativeUpdateEvent") {
    override fun toJson(value: NarrativeUpdateEvent): JsonElement = encodeUpdateImpl(value)
    override fun fromJson(element: JsonElement): NarrativeUpdateEvent? = decodeUpdateImpl(element)
}

object SessionNarrativeSnapshotSerializer :
    NarrativeElementSerializer<SessionNarrativeSnapshot>("SessionNarrativeSnapshot") {
    override fun toJson(value: SessionNarrativeSnapshot): JsonElement = encodeSnapshotImpl(value)
    override fun fromJson(element: JsonElement): SessionNarrativeSnapshot? = decodeSnapshotImpl(element)
}

object NarrativeAnswerStateSerializer :
    NarrativeElementSerializer<NarrativeAnswerState>("NarrativeAnswerState") {
    override fun toJson(value: NarrativeAnswerState): JsonElement = encodeAnswerStateImpl(value)
    override fun fromJson(element: JsonElement): NarrativeAnswerState? = decodeAnswerStateImpl(element)
}

object NarrativeStateSerializer : NarrativeElementSerializer<NarrativeState>("NarrativeState") {
    override fun toJson(value: NarrativeState): JsonElement = encodeStateImpl(value)
    override fun fromJson(element: JsonElement): NarrativeState? = decodeStateImpl(element)
}
