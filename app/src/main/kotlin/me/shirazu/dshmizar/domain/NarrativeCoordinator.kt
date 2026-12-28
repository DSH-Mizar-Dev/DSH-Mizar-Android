package me.shirazu.dshmizar.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import me.shirazu.dshmizar.UiState
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativeEvent
import me.shirazu.mizar.kit.NarrativeFlow
import me.shirazu.mizar.kit.NarrativeReducer
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.SessionMessagesResult
import me.shirazu.mizar.kit.TurnNarrativeSegment

/**
 * Per-session narrative state behind the one open conversation.
 *
 * Keeps the state for every session that receives an event, publishes only the
 * selected session's state to [UiState], and never lets one session's event draw
 * under another session's title. The pure rules stay in the kit's
 * [NarrativeReducer] / [NarrativeFlow]; this object adds only ownership, cache
 * persistence and the "a turn moved, refresh the log" hint.
 */
internal class NarrativeCoordinator(
    private val store: StateStore,
    private val scope: CoroutineScope,
    private val note: (String) -> Unit,
    private val hostKey: () -> String?,
    private val persist: suspend (
        hostKey: String,
        sessionId: String,
        segments: List<TurnNarrativeSegment>,
        provenance: DelegationProvenance?,
    ) -> Unit = { _, _, _, _ -> },
    private val scheduleRefresh: (sessionId: String) -> Unit = {},
) {

    private data class SessionKey(val hostKey: String, val sessionId: String)

    private val states = HashMap<SessionKey, NarrativeState>()
    private val notices = HashMap<SessionKey, List<RawNotice>>()

    private fun keyFor(sessionId: String): SessionKey? {
        val host = hostKey() ?: return null
        return SessionKey(host, sessionId)
    }

    private fun selectedKey(): SessionKey? {
        val current = store.state.value
        val sessionId = current.selectedSessionId ?: return null
        val host = current.host?.storageKey ?: return null
        return SessionKey(host, sessionId)
    }

    /** A session switch hides the previous session's rows at once. */
    fun select(sessionId: String?) {
        store.update {
            it.copy(
                narrative = null,
                provenance = null,
                notices = emptyList(),
            )
        }
    }

    /** Drop every in-memory row; used when the process/host scope is gone. */
    fun reset() {
        states.clear()
        notices.clear()
        store.update {
            it.copy(
                narrative = null,
                provenance = null,
                notices = emptyList(),
            )
        }
    }

    /**
     * Paint the cached rows immediately when a session opens.
     *
     * A newer in-memory row wins on the same id, so opening a session while live
     * events already arrived does not regress to the older cache copy.
     */
    fun prime(
        sessionId: String,
        segments: List<TurnNarrativeSegment>?,
        provenance: DelegationProvenance?,
    ) {
        if (sessionId.isEmpty()) return
        val key = keyFor(sessionId) ?: return
        val existing = states[key]
        if (existing == null && segments == null && provenance == null) return
        val mergedSegments = if (existing == null) {
            segments.orEmpty().sortedWith(TurnNarrativeSegment.READING_ORDER)
        } else {
            NarrativeFlow.union(segments, existing.segments).orEmpty()
                .sortedWith(TurnNarrativeSegment.READING_ORDER)
        }
        val next = (existing ?: NarrativeState(sessionId = sessionId)).copy(
            segments = mergedSegments,
            provenance = existing?.provenance ?: provenance,
        )
        if (next != existing) states[key] = next
        publishIfSelected(key, next)
    }

    /**
     * Merge one `session.messages` page's narrative rows and notices.
     *
     * Older pages keep the newer in-memory copy on a colliding segment; tail pages
     * let the host's fresh copy win, following [NarrativeFlow.union].
     */
    fun onPage(sessionId: String, page: SessionMessagesResult, older: Boolean) {
        if (sessionId.isEmpty()) return
        val key = keyFor(sessionId) ?: return
        val narratives = page.narratives
        val provenance = page.provenance
        val existing = states[key]
        if (narratives != null || provenance != null) {
            val current = existing ?: NarrativeState(sessionId = sessionId)
            val mergedSegments = if (narratives == null) {
                current.segments
            } else {
                val unioned = if (older) {
                    NarrativeFlow.union(narratives, current.segments)
                } else {
                    NarrativeFlow.union(current.segments, narratives)
                }
                unioned.orEmpty().sortedWith(TurnNarrativeSegment.READING_ORDER)
            }
            val next = current.copy(
                segments = mergedSegments,
                provenance = provenance ?: current.provenance,
            )
            if (next != existing) states[key] = next
            publishIfSelected(key, next)
        }

        val freshNotices = ConversationNotices.extract(page.records)
        if (freshNotices.isNotEmpty()) {
            val merged = ConversationNotices.merge(notices[key].orEmpty(), freshNotices)
            if (merged != notices[key]) {
                notices[key] = merged
                publishNoticesIfSelected(key)
            }
        }
    }

    /** Apply one decoded live or snapshot narrative event to its own session. */
    fun onEvent(event: NarrativeEvent) {
        val sessionId = event.sessionId
        if (sessionId.isEmpty()) return
        val key = keyFor(sessionId) ?: return
        val existing = states[key] ?: NarrativeState(sessionId = sessionId)
        val next = when (event) {
            is NarrativeEvent.Update -> NarrativeReducer.reduce(existing, event)
            is NarrativeEvent.Answer -> NarrativeReducer.reduce(existing, event)
            is NarrativeEvent.Snapshot -> NarrativeMapping.mergeSnapshot(existing, event.snapshot)
        }
        if (next == existing) {
            if (event is NarrativeEvent.Update && event.update.revision < existing.revision) {
                note("narrative update dropped: stale revision ${event.update.revision} < ${existing.revision}")
            }
            return
        }
        states[key] = next
        publishIfSelected(key, next)

        val shouldRefresh = when (event) {
            is NarrativeEvent.Update -> {
                val previous = existing.segments.firstOrNull {
                    it.segmentId == event.update.segment.segmentId
                }
                previous == null || (previous.isLive && !event.update.segment.isLive)
            }

            is NarrativeEvent.Answer -> {
                val wasFinal = existing.answers[event.answer.segmentId]?.final == true
                event.answer.final && !wasFinal
            }

            is NarrativeEvent.Snapshot -> false
        }
        if (shouldRefresh) scheduleRefresh(sessionId)
        when (event) {
            is NarrativeEvent.Update, is NarrativeEvent.Snapshot -> persistAsync(key, next)
            is NarrativeEvent.Answer -> Unit
        }
    }

    private fun publishIfSelected(key: SessionKey, state: NarrativeState) {
        val selected = selectedKey()
        if (selected != key) return
        store.update {
            it.copy(
                narrative = state,
                provenance = state.provenance,
            )
        }
    }

    private fun publishNoticesIfSelected(key: SessionKey) {
        val selected = selectedKey()
        if (selected != key) return
        val raw = notices[key].orEmpty()
        val folded = ConversationNotices.fold(raw)
        store.update { it.copy(notices = folded) }
    }

    private fun persistAsync(key: SessionKey, state: NarrativeState) {
        scope.launch {
            runCatching {
                persist(key.hostKey, key.sessionId, state.segments, state.provenance)
            }.onFailure { note("narrative persist failed for ${key.sessionId}: ${it.message}") }
        }
    }
}
