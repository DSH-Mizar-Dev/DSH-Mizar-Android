package me.shirazu.dshmizar.domain

import kotlinx.serialization.json.JsonElement
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.SessionRecord
import me.shirazu.mizar.kit.WIRE_JSON
import me.shirazu.mizar.kit.arrayValue
import me.shirazu.mizar.kit.get
import me.shirazu.mizar.kit.stringValue

/** Which of the four allowed rule styles a notice line wears. */
enum class ConversationNoticeStyle {
    COMPACTING,
    COMPACTED,
    MODEL,
    EFFORT,
}

/**
 * One folded notice separator drawn between conversation rows.
 *
 * The text is formatted by the UI from [style] and the payload, so the domain keeps
 * the host's stable wire facts and the screen owns the app's language.
 */
data class ConversationNoticeLine(
    val id: String,
    val style: ConversationNoticeStyle,
    val model: String? = null,
    val effort: String? = null,
    val seq: Long? = null,
    val atMillis: Long? = null,
)

/** One notice record before folding, kept so pages can be merged by identity. */
internal data class RawNotice(
    val id: String,
    val text: String,
    val seq: Long?,
    val atMillis: Long?,
)

/** Where folded notices were placed relative to the turn list. */
internal data class NoticePlacement(
    val leading: List<ConversationNoticeLine>,
    val byTurn: Map<String, List<ConversationNoticeLine>>,
    val trailing: List<ConversationNoticeLine>,
)

/**
 * Classify, fold and place the host's `notice` records.
 *
 * Ported from iOS `MizarKit/ConversationNotice.swift` and
 * `DSH-Mizar/Views/Conversation/ConversationNoticeFold.swift`. The Android kit
 * projection does not draw notices yet, so this app-domain projection reads the
 * raw records (the same `SessionRecord` shape the kit uses) and keeps only the
 * four rules the stream is allowed to draw.
 */
internal object ConversationNotices {

    const val WINDOW_MS: Long = 5_000L

    sealed interface Kind {
        data object Compacting : Kind
        data object CompactionCancelled : Kind
        data object Compacted : Kind
        data class ModelChanged(val model: String) : Kind
        data class EffortChanged(val effort: String) : Kind
        data class ModelAndEffortChanged(val model: String, val effort: String) : Kind
        data object Other : Kind
    }

    private data class Selection(val index: Int, val kind: Kind, val at: Long?)

    fun kindOf(text: String): Kind {
        val trimmed = text.trim()
        val lower = trimmed.lowercase()
        tagged(trimmed, lower)?.let { return it }
        compaction(lower)?.let { return it }
        selection(trimmed, lower)?.let { return it }
        return Kind.Other
    }

    /** Drop a leading `provider/` segment and the quotes around a model id. */
    fun cleanModelName(raw: String): String {
        var text = raw.trim().trim('"', '\'', '`').trim()
        while (text.endsWith(".") || text.endsWith(",")) {
            text = text.dropLast(1).trim()
        }
        val slash = text.indexOf('/')
        if (slash >= 0) {
            val rest = text.substring(slash + 1).trim()
            if (rest.isNotEmpty()) return rest
        }
        return text
    }

    /** Canonical effort token. Unknown levels pass through trimmed. */
    fun normalizedEffort(raw: String): String {
        var text = raw.trim().trim('"', '\'', '`')
        val lower = text.lowercase()
        val setIndex = lower.indexOf("set to ")
        text = when {
            setIndex >= 0 -> text.substring(setIndex + "set to ".length)
            lower.startsWith("to ") -> text.substring(3)
            lower.startsWith(":") -> text.substring(1)
            else -> text
        }
        text = text.trim().trim('"', '\'', '`')
        while (text.endsWith(".") || text.endsWith(",")) {
            text = text.dropLast(1)
        }
        text = text.trim()
        return when (text.lowercase()) {
            "none", "off" -> "off"
            "minimal", "min" -> "minimal"
            "low" -> "low"
            "medium", "med" -> "medium"
            "high" -> "high"
            "xhigh", "x-high", "max" -> "max"
            else -> text
        }
    }

    /** Pull the raw notice records out of a page's records. */
    fun extract(records: List<JsonElement>): List<RawNotice> = records.mapNotNull { raw ->
        val record = SessionRecord(raw)
        if (record.eventName != "notice") return@mapNotNull null
        val payload = record.payload
        val text = payload["data"]["text"].stringValue() ?: messageText(payload)
        if (text.isNullOrEmpty()) return@mapNotNull null
        val seq = record.seq
        val at = record.timestampMillis
        val baseId = record.recordId
        val id = if (seq != null) baseId else "$baseId-${at ?: raw.toString().hashCode()}"
        RawNotice(id = id, text = text, seq = seq, atMillis = at)
    }

    /** Merge two notice lists by identity, fresh wins, sorted by log position. */
    fun merge(existing: List<RawNotice>, fresh: List<RawNotice>): List<RawNotice> {
        if (fresh.isEmpty()) return existing
        val byId = LinkedHashMap<String, RawNotice>()
        for (notice in existing + fresh) byId[notice.id] = notice
        return byId.values.sortedWith(
            compareBy<RawNotice>(
                { it.seq ?: Long.MAX_VALUE },
                { it.atMillis ?: Long.MAX_VALUE },
                { it.id },
            ),
        )
    }

    /** Fold raw notices into the visible separator lines. */
    fun fold(raw: List<RawNotice>): List<ConversationNoticeLine> {
        val out = mutableListOf<ConversationNoticeLine>()
        var openCompacting: Int? = null
        var lastCompactedAt: Long? = null
        var lastSelection: Selection? = null

        fun clearOpenCompaction() {
            openCompacting?.let { index ->
                if (index in out.indices) out.removeAt(index)
            }
            openCompacting = null
            lastSelection = null
        }

        for (item in raw) {
            val kind = kindOf(item.text)
            when (kind) {
                Kind.Other -> continue
                Kind.CompactionCancelled -> clearOpenCompaction()
                Kind.Compacting -> {
                    if (openCompacting == null) {
                        out += lineFrom(item, kind)
                        openCompacting = out.lastIndex
                    }
                    lastSelection = null
                }

                Kind.Compacted -> {
                    clearOpenCompaction()
                    val last = lastCompactedAt
                    if (last != null && item.atMillis != null) {
                        val delta = item.atMillis - last
                        if (delta in 0..WINDOW_MS) continue
                    }
                    if (item.atMillis != null) lastCompactedAt = item.atMillis
                    out += lineFrom(item, kind)
                }

                is Kind.ModelChanged,
                is Kind.EffortChanged,
                is Kind.ModelAndEffortChanged,
                -> {
                    val previous = lastSelection
                    if (previous != null && item.atMillis != null && previous.at != null) {
                        val delta = item.atMillis - previous.at
                        if (delta in 0..WINDOW_MS && previous.index in out.indices) {
                            val merged = mergeKinds(previous.kind, kind)
                            if (merged != null) {
                                val kept = out[previous.index]
                                out[previous.index] = lineFrom(kept, merged)
                                lastSelection = Selection(previous.index, merged, previous.at)
                                continue
                            }
                        }
                    }
                    out += lineFrom(item, kind)
                    lastSelection = Selection(out.lastIndex, kind, item.atMillis)
                }
            }
        }
        return out
    }

    /** Assign folded notices to the turn whose window contains them. */
    fun place(turns: List<ConversationTurn>, notices: List<ConversationNoticeLine>): NoticePlacement {
        if (notices.isEmpty()) return NoticePlacement(emptyList(), emptyMap(), emptyList())
        if (turns.isEmpty()) return NoticePlacement(notices, emptyMap(), emptyList())
        val byTurn = LinkedHashMap<String, MutableList<ConversationNoticeLine>>()
        val leading = mutableListOf<ConversationNoticeLine>()
        val trailing = mutableListOf<ConversationNoticeLine>()
        for (line in notices) {
            val seq = line.seq
            if (seq != null) {
                var chosen: ConversationTurn? = null
                for (turn in turns) {
                    val start = turn.orderSeq
                    if (start != null && start <= seq) chosen = turn
                }
                if (chosen == null) leading += line
                else byTurn.getOrPut(chosen.id) { mutableListOf() } += line
                continue
            }
            val at = line.atMillis
            if (at != null) {
                var chosen: ConversationTurn? = null
                for (turn in turns) {
                    val start = turn.startedAtMillis
                    if (start != null && start <= at) chosen = turn
                }
                if (chosen == null) leading += line
                else byTurn.getOrPut(chosen.id) { mutableListOf() } += line
                continue
            }
            trailing += line
        }
        return NoticePlacement(leading = leading, byTurn = byTurn, trailing = trailing)
    }

    private fun lineFrom(item: RawNotice, kind: Kind): ConversationNoticeLine = when (kind) {
        Kind.Compacting -> ConversationNoticeLine(
            id = item.id,
            style = ConversationNoticeStyle.COMPACTING,
            seq = item.seq,
            atMillis = item.atMillis,
        )

        Kind.Compacted -> ConversationNoticeLine(
            id = item.id,
            style = ConversationNoticeStyle.COMPACTED,
            seq = item.seq,
            atMillis = item.atMillis,
        )

        is Kind.ModelChanged -> ConversationNoticeLine(
            id = item.id,
            style = ConversationNoticeStyle.MODEL,
            model = kind.model,
            seq = item.seq,
            atMillis = item.atMillis,
        )

        is Kind.EffortChanged -> ConversationNoticeLine(
            id = item.id,
            style = ConversationNoticeStyle.EFFORT,
            effort = kind.effort,
            seq = item.seq,
            atMillis = item.atMillis,
        )

        is Kind.ModelAndEffortChanged -> ConversationNoticeLine(
            id = item.id,
            style = ConversationNoticeStyle.MODEL,
            model = kind.model,
            effort = kind.effort,
            seq = item.seq,
            atMillis = item.atMillis,
        )

        Kind.CompactionCancelled, Kind.Other -> ConversationNoticeLine(
            id = item.id,
            style = ConversationNoticeStyle.COMPACTED,
            seq = item.seq,
            atMillis = item.atMillis,
        )
    }

    private fun lineFrom(kept: ConversationNoticeLine, kind: Kind): ConversationNoticeLine = when (kind) {
        is Kind.ModelChanged -> kept.copy(
            style = ConversationNoticeStyle.MODEL,
            model = kind.model,
            effort = null,
        )

        is Kind.EffortChanged -> kept.copy(
            style = ConversationNoticeStyle.EFFORT,
            model = null,
            effort = kind.effort,
        )

        is Kind.ModelAndEffortChanged -> kept.copy(
            style = ConversationNoticeStyle.MODEL,
            model = kind.model,
            effort = kind.effort,
        )

        else -> kept
    }

    private fun mergeKinds(older: Kind, newer: Kind): Kind? = when {
        older is Kind.ModelChanged && newer is Kind.EffortChanged ->
            Kind.ModelAndEffortChanged(older.model, newer.effort)

        older is Kind.EffortChanged && newer is Kind.ModelChanged ->
            Kind.ModelAndEffortChanged(newer.model, older.effort)

        older is Kind.ModelChanged && newer is Kind.ModelChanged ->
            Kind.ModelChanged(newer.model)

        older is Kind.EffortChanged && newer is Kind.EffortChanged ->
            Kind.EffortChanged(newer.effort)

        older is Kind.ModelAndEffortChanged && newer is Kind.ModelChanged ->
            Kind.ModelAndEffortChanged(newer.model, older.effort)

        older is Kind.ModelAndEffortChanged && newer is Kind.EffortChanged ->
            Kind.ModelAndEffortChanged(older.model, newer.effort)

        newer is Kind.ModelAndEffortChanged -> newer

        else -> null
    }

    private fun tagged(trimmed: String, lower: String): Kind? {
        if (lower.startsWith("mizar:compaction-cancelled")) return Kind.CompactionCancelled
        if (lower.startsWith("mizar:compacting")) return Kind.Compacting
        if (lower.startsWith("mizar:compacted")) return Kind.Compacted
        if (lower.startsWith("mizar:model-effort:")) {
            val payload = trimmed.drop("mizar:model-effort:".length)
            val parts = payload.split('|', limit = 2)
            val model = cleanModelName(parts.firstOrNull().orEmpty())
            if (model.isEmpty()) return Kind.Other
            val effort = normalizedEffort(parts.getOrNull(1).orEmpty())
            return Kind.ModelAndEffortChanged(model, effort)
        }
        if (lower.startsWith("mizar:model:")) {
            val model = cleanModelName(trimmed.drop("mizar:model:".length))
            if (model.isEmpty()) return Kind.Other
            return Kind.ModelChanged(model)
        }
        if (lower.startsWith("mizar:effort:")) {
            val effort = normalizedEffort(trimmed.drop("mizar:effort:".length))
            if (effort.isEmpty()) return Kind.Other
            return Kind.EffortChanged(effort)
        }
        return null
    }

    private fun compaction(lower: String): Kind? {
        if (lower.contains("auto_compact_completed")) return Kind.Compacted
        if (lower.contains("compaction cancelled") ||
            lower.contains("compaction canceled") ||
            lower.contains("compaction failed") ||
            lower.contains("compaction error")
        ) {
            return Kind.CompactionCancelled
        }
        tokenAfter("compaction:", lower)?.let { status ->
            when (status) {
                "failed", "error", "cancelled", "canceled" -> return Kind.CompactionCancelled
                "running", "pending", "started", "in_progress" -> return Kind.Compacting
                "completed", "done", "compaction" -> return Kind.Compacted
            }
        }
        if (lower.startsWith("compacting") || lower.contains(" compacting")) return Kind.Compacting
        if (lower.contains("context compacted")) return Kind.Compacted
        if (lower.contains("compacted") && lower.contains("history items")) return Kind.Compacted
        return null
    }

    private fun selection(trimmed: String, lower: String): Kind? {
        if (lower.startsWith("model:")) {
            val payload = trimmed.drop("model:".length)
            val model = modelPayload(payload)
            if (model.isNotEmpty()) return Kind.ModelChanged(model)
        }
        if (lower.contains("model switched to") || lower.contains("model changed to")) {
            val marker = if (lower.contains("model switched to")) "model switched to" else "model changed to"
            val name = captureAfter(marker, trimmed)
            val model = cleanModelName(name)
            if (model.isNotEmpty()) return Kind.ModelChanged(model)
        }
        if (lower.contains("model-selection") && (lower.contains("switched") || lower.contains("changed"))) {
            lastQuotedOrTrailingToken(trimmed)?.let { token ->
                val model = cleanModelName(token)
                if (model.isNotEmpty()) return Kind.ModelChanged(model)
            }
        }
        if (lower.contains("reasoning effort")) {
            val effort = normalizedEffort(captureAfter("reasoning effort", trimmed))
            if (effort.isNotEmpty()) return Kind.EffortChanged(effort)
        }
        return null
    }

    private fun modelPayload(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            val parsed = runCatching { WIRE_JSON.parseToJsonElement(trimmed) }.getOrNull()
            val modelId = parsed?.get("modelID")?.stringValue()
                ?: parsed?.get("modelId")?.stringValue()
                ?: parsed?.get("model")?.stringValue()
            if (!modelId.isNullOrEmpty()) return cleanModelName(modelId)
        }
        return cleanModelName(trimmed)
    }

    private fun tokenAfter(marker: String, lower: String): String? {
        val index = lower.indexOf(marker)
        if (index < 0) return null
        val rest = lower.substring(index + marker.length).trim()
        return rest.split(' ', ',', '.', ';').firstOrNull { it.isNotEmpty() }
    }

    private fun captureAfter(marker: String, text: String): String {
        val index = text.lowercase().indexOf(marker)
        if (index < 0) return ""
        return text.substring(index + marker.length).trim()
    }

    private fun lastQuotedOrTrailingToken(text: String): String? {
        val end = text.lastIndexOf('"')
        if (end > 0) {
            val start = text.lastIndexOf('"', end - 1)
            if (start >= 0 && start + 1 < end) return text.substring(start + 1, end)
        }
        return text.split(' ').lastOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun messageText(payload: JsonElement): String? {
        val data = payload["data"]
        val parts = data["message"]["content"].arrayValue() ?: data["content"].arrayValue() ?: return null
        val texts = parts.mapNotNull { part ->
            if (part["type"].stringValue() == "text") part["text"].stringValue() else null
        }
        return if (texts.isEmpty()) null else texts.joinToString("\n")
    }
}
