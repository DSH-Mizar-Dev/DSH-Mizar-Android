package me.shirazu.dshmizar.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.shirazu.dshmizar.FilePreviewFailure
import me.shirazu.dshmizar.FilePreviewKind
import me.shirazu.dshmizar.FilePreviewUiState
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.MizarConnection
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.PreviewHistoryItem
import me.shirazu.mizar.kit.PreviewTarget
import me.shirazu.mizar.kit.RemoteDelegationPortal
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionBackgroundTasksFrame
import me.shirazu.mizar.kit.SessionFilesAggregator
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.SessionWorkspaceGitDetailResult
import me.shirazu.mizar.kit.SessionWorkspaceGitDiffResult
import me.shirazu.mizar.kit.WorkspaceGitDetail
import java.io.File

/**
 * Pure state helpers for the P1 integration surface: the session files page,
 * preview history, the gated Git detail/diff reader, background-task merging and
 * Remote delegation hops.
 *
 * They live outside [me.shirazu.dshmizar.AppViewModel] so the JVM suite can pin
 * scope, gating and merge rules without Android components.
 */

internal object SessionAttachmentPreview {

    /**
     * The preview history rows that belong to one open session on one computer.
     * History is persisted per session id, and rows from another host or session
     * must never show up under a different conversation.
     */
    fun scopedPreviewHistory(
        items: List<PreviewHistoryItem>,
        sessionId: String?,
        hostId: String?,
    ): List<PreviewHistoryItem> {
        if (sessionId == null) return emptyList()
        return items.filter { item ->
            item.target.sessionId == sessionId &&
                (hostId == null || item.target.hostId == hostId)
        }
    }

    /** Fold the open session's turns, narrative and scoped preview history. */
    fun aggregateSessionFiles(
        turns: List<ConversationTurn>,
        narrative: NarrativeState?,
        history: List<PreviewHistoryItem>,
        sessionId: String?,
        hostId: String?,
        cachedIds: Set<String>,
        workspaceRoot: String?,
        gitPaths: Collection<String>,
    ): SessionFilesSnapshot = SessionFilesAggregator.aggregate(
        turns = turns,
        narrative = narrative,
        previewHistory = scopedPreviewHistory(history, sessionId, hostId),
        cachedIds = cachedIds,
        workspaceRoot = workspaceRoot,
        gitPaths = gitPaths,
    )

    /**
     * The target key for one preview row, or `null` when the host/session scope is
     * incomplete and the file cannot be cached safely.
     */
    fun previewTargetFor(hostId: String?, sessionId: String?, path: String): PreviewTarget? {
        if (hostId.isNullOrEmpty() || sessionId.isNullOrEmpty() || path.isBlank()) return null
        return PreviewTarget(
            sessionId = sessionId,
            hostId = hostId,
            file = DeliveredFile(path = path),
        )
    }

    /**
     * The preview-history rows whose persistent bytes are on this phone.
     *
     * Scoped to the open session and computer before [isCached] is consulted, so a
     * cache hit for the same path on another host or session can never light up
     * this session's offline badge.
     */
    fun cachedPreviewCacheIds(
        history: List<PreviewHistoryItem>,
        sessionId: String?,
        hostId: String?,
        isCached: (PreviewTarget) -> Boolean,
    ): Set<String> = scopedPreviewHistory(history, sessionId, hostId)
        .map { item -> item.target }
        .filter(isCached)
        .map { target -> target.id }
        .toSet()

    /**
     * Whether a downloaded preview should be written to the persistent cache.
     *
     * Text, Markdown, images, PDF and DOCX are all kept; unknown formats have no
     * renderer to exercise offline and are not stored.
     */
    fun shouldPersistPreview(kind: FilePreviewKind): Boolean = kind != FilePreviewKind.OTHER

    /**
     * Whether a failed online preview should fall back to cached bytes.
     *
     * A missing/network/read/cache-directory failure falls back for a supported
     * kind; an explicit host "too large" answer, a parse failure or an unsupported
     * file does not, so the operator is not shown stale content as if the current
     * request had succeeded. A `null` failure represents a thrown connection/read
     * error before any host answer arrived.
     */
    fun shouldFallbackToCache(kind: FilePreviewKind, failure: FilePreviewFailure?): Boolean {
        if (!shouldPersistPreview(kind)) return false
        return when (failure) {
            null, FilePreviewFailure.READ, FilePreviewFailure.CACHE -> true
            FilePreviewFailure.TOO_LARGE,
            FilePreviewFailure.PDF,
            FilePreviewFailure.DOCX,
            FilePreviewFailure.SHARE,
            -> false
        }
    }

    /**
     * The preview bytes currently held in the request-scoped cache directory.
     *
     * Kept for compatibility with callers that only know the open preview; the
     * session files snapshot now uses [cachedPreviewCacheIds] against the
     * persistent preview cache instead.
     */
    fun activePreviewCacheIds(preview: FilePreviewUiState): Set<String> {
        if (!preview.open || preview.loading || preview.failure != null) return emptySet()
        val sessionId = preview.sessionId ?: return emptySet()
        val hostId = preview.hostId ?: return emptySet()
        val path = preview.path.trim()
        if (path.isEmpty()) return emptySet()
        val source = preview.sourceFile ?: return emptySet()
        if (!source.isFile) return emptySet()
        return setOf(PreviewTarget(sessionId, hostId, DeliveredFile(path)).id)
    }

    fun previewTarget(sessionId: String, hostId: String, path: String): PreviewTarget =
        PreviewTarget(sessionId = sessionId, hostId = hostId, file = DeliveredFile(path))

    /**
     * The Git path to diff for an open preview, when the preview names a working
     * tree entry and the connection is unlocked. Matching uses the aggregator's
     * normalization so workspace-absolute and repository-relative paths agree.
     */
    fun previewDiffPath(
        previewPath: String,
        detail: WorkspaceGitDetail?,
        unlocked: Boolean,
        workspaceRoot: String?,
    ): String? {
        if (!unlocked || previewPath.isBlank()) return null
        val entries = detail?.entries.orEmpty()
        if (entries.isEmpty()) return null
        return SessionFilesAggregator.matchGitPath(previewPath, entries, workspaceRoot)?.path
    }
}

/**
 * Per-session background-task cache.
 *
 * A frame for a session is merged over the previous value through
 * [SessionBackgroundTask.merge], so a settled task never walks back to running
 * when a later poll carries a stale list. A null frame is an older host without
 * `session.backgroundTasks`; it hides the card rather than surfacing an error.
 */
internal class SessionBackgroundTaskCache {
    private val bySession = HashMap<String, List<SessionBackgroundTask>>()

    fun tasksFor(sessionId: String?): List<SessionBackgroundTask> =
        if (sessionId == null) emptyList() else bySession[sessionId].orEmpty()

    fun apply(sessionId: String, frame: SessionBackgroundTasksFrame?): List<SessionBackgroundTask> {
        if (frame == null) {
            bySession.remove(sessionId)
            return emptyList()
        }
        if (frame.sessionId.isNotBlank() && frame.sessionId != sessionId) {
            return tasksFor(sessionId)
        }
        val merged = SessionBackgroundTask.merge(bySession[sessionId].orEmpty(), frame.tasks)
        bySession[sessionId] = merged
        return merged
    }

    fun clear() {
        bySession.clear()
    }
}

/** One changed file's snapshot pull, behind an interface so the gate is testable. */
internal interface SessionGitLink {
    suspend fun workspaceGitDetail(sessionId: String): SessionWorkspaceGitDetailResult?

    suspend fun workspaceGitDiff(sessionId: String, path: String): SessionWorkspaceGitDiffResult?
}

internal class SocketSessionGitLink(private val socket: MizarConnection) : SessionGitLink {
    override suspend fun workspaceGitDetail(sessionId: String): SessionWorkspaceGitDetailResult? =
        socket.workspaceGitDetail(sessionId)

    override suspend fun workspaceGitDiff(sessionId: String, path: String): SessionWorkspaceGitDiffResult? =
        socket.workspaceGitDiff(sessionId, path)
}

/**
 * The detailed working-tree list and per-file diff for the open session.
 *
 * The entitlement gate is checked before [link] is ever touched: a locked link
 * produces zero requests and clears any detail/diff left from an earlier unlocked
 * connection. A late response is fenced by session id and connection generation.
 */
internal class SessionGitCoordinator(
    private val store: StateStore,
    private val scope: CoroutineScope,
    private val epoch: () -> Int,
    private val link: () -> SessionGitLink?,
    private val unlocked: () -> Boolean,
    private val describe: (Throwable) -> String,
) {
    private var detailJob: Job? = null
    private var diffJob: Job? = null
    private var detailAttempted = false
    private var detailUnsupported = false

    /** Drop every value for this connection and forget what was requested. */
    fun clear() {
        detailJob?.cancel()
        detailJob = null
        diffJob?.cancel()
        diffJob = null
        detailAttempted = false
        detailUnsupported = false
        clearState()
    }

    fun sessionChanged() = clear()

    /**
     * The socket is being replaced (reconnect). Values are stale at once, but the
     * requested/unsupported memory survives so [refreshLoaded] can re-read a card
     * the operator had opened once the link is back.
     */
    fun onDisconnected() {
        detailJob?.cancel()
        detailJob = null
        diffJob?.cancel()
        diffJob = null
        clearState()
    }

    private fun clearState() {
        store.update { state ->
            if (!state.hasGitIntegrationState()) return@update state
            state.copy(
                workspaceGitDetail = null,
                workspaceGitDetailLoading = false,
                workspaceGitDetailError = null,
                workspaceGitDiff = null,
                workspaceGitDiffPath = null,
                workspaceGitDiffLoading = false,
                workspaceGitDiffError = null,
                previewDiffOpen = false,
            )
        }
    }

    private fun clearDetailOnly() {
        detailJob?.cancel()
        detailJob = null
        diffJob?.cancel()
        diffJob = null
        detailAttempted = false
        detailUnsupported = false
        clearState()
    }

    fun loadDetail(force: Boolean = false) {
        val state = store.state.value
        val sessionId = state.selectedSessionId ?: return
        if (!unlocked()) {
            // Locked: never call the host. Any tree kept from a previous unlocked
            // link is dropped so the card can only draw its locked explanation.
            clearDetailOnly()
            return
        }
        if (!force && state.workspaceGitDetailLoading) return
        if (!force && (detailAttempted || detailUnsupported)) return
        if (!force && state.workspaceGitDetail != null) return
        val link = link() ?: return
        val requestEpoch = epoch()
        detailAttempted = true
        detailJob?.cancel()
        store.update { current ->
            if (current.selectedSessionId != sessionId) current
            else current.copy(
                workspaceGitDetailLoading = true,
                workspaceGitDetailError = null,
            )
        }
        detailJob = scope.launch {
            val result = try {
                link.workspaceGitDetail(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (stillCurrent(sessionId, requestEpoch)) {
                    store.update { current ->
                        if (current.selectedSessionId != sessionId) current
                        else current.copy(
                            workspaceGitDetailLoading = false,
                            workspaceGitDetailError = describe(error),
                        )
                    }
                }
                return@launch
            }
            if (!stillCurrent(sessionId, requestEpoch)) return@launch
            if (result == null) {
                // An older host answers NOT_IMPLEMENTED; that is not an error and
                // does not draw an empty working tree.
                detailUnsupported = true
                store.update { current ->
                    if (current.selectedSessionId != sessionId) current
                    else current.copy(
                        workspaceGitDetail = null,
                        workspaceGitDetailLoading = false,
                        workspaceGitDetailError = null,
                    )
                }
                return@launch
            }
            if (result.sessionId.isNotBlank() && result.sessionId != sessionId) {
                store.update { current ->
                    if (current.selectedSessionId != sessionId) current
                    else current.copy(workspaceGitDetailLoading = false)
                }
                return@launch
            }
            detailUnsupported = false
            store.update { current ->
                if (current.selectedSessionId != sessionId) current
                else current.copy(
                    workspaceGitDetail = result.detail,
                    workspaceGitDetailLoading = false,
                    workspaceGitDetailError = null,
                )
            }
        }
    }

    fun loadDiff(path: String) {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return
        val state = store.state.value
        val sessionId = state.selectedSessionId ?: return
        if (!unlocked()) {
            // Zero requests when locked; drop any stale diff for this session.
            detailJob?.cancel()
            diffJob?.cancel()
            store.update { current ->
                if (current.selectedSessionId != sessionId) current
                else current.copy(
                    workspaceGitDiff = null,
                    workspaceGitDiffPath = null,
                    workspaceGitDiffLoading = false,
                    workspaceGitDiffError = null,
                )
            }
            return
        }
        val link = link() ?: return
        val requestEpoch = epoch()
        diffJob?.cancel()
        store.update { current ->
            if (current.selectedSessionId != sessionId) current
            else current.copy(
                workspaceGitDiffPath = trimmed,
                workspaceGitDiff = current.workspaceGitDiff?.takeIf {
                    it.path == trimmed || it.path.isEmpty()
                },
                workspaceGitDiffLoading = true,
                workspaceGitDiffError = null,
            )
        }
        diffJob = scope.launch {
            val result = try {
                link.workspaceGitDiff(sessionId, trimmed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (stillCurrentDiff(sessionId, requestEpoch, trimmed)) {
                    store.update { current ->
                        if (current.selectedSessionId != sessionId) current
                        else current.copy(
                            workspaceGitDiffLoading = false,
                            workspaceGitDiffError = describe(error),
                        )
                    }
                }
                return@launch
            }
            if (!stillCurrentDiff(sessionId, requestEpoch, trimmed)) return@launch
            val accepted = result?.takeUnless {
                it.sessionId.isNotBlank() && it.sessionId != sessionId
            }
            store.update { current ->
                if (current.selectedSessionId != sessionId) current
                else current.copy(
                    workspaceGitDiff = accepted?.diff,
                    workspaceGitDiffLoading = false,
                    workspaceGitDiffError = null,
                )
            }
        }
    }

    fun openPreviewDiff(path: String) {
        if (!unlocked()) return
        if (store.state.value.selectedSessionId == null) return
        store.update { it.copy(previewDiffOpen = true) }
        loadDiff(path)
    }

    fun closePreviewDiff() {
        store.update { if (!it.previewDiffOpen) it else it.copy(previewDiffOpen = false) }
    }

    fun retryDiff() {
        val path = store.state.value.workspaceGitDiffPath ?: return
        loadDiff(path)
    }

    /**
     * Re-read what was already requested after a conversation refresh or a settled
     * turn. Never starts a first request for a card the operator has not opened.
     */
    fun refreshLoaded() {
        val state = store.state.value
        if (!unlocked()) return
        if ((detailAttempted || state.workspaceGitDetail != null) && !detailUnsupported) {
            loadDetail(force = true)
        }
        val path = state.workspaceGitDiffPath
        if (path != null && (
                state.workspaceGitDiff != null ||
                    state.workspaceGitDiffLoading ||
                    state.workspaceGitDiffError != null
                )
        ) {
            loadDiff(path)
        }
    }

    private fun stillCurrent(sessionId: String, requestEpoch: Int): Boolean =
        store.state.value.selectedSessionId == sessionId && epoch() == requestEpoch

    private fun stillCurrentDiff(sessionId: String, requestEpoch: Int, path: String): Boolean =
        stillCurrent(sessionId, requestEpoch) && store.state.value.workspaceGitDiffPath == path
}

private fun me.shirazu.dshmizar.UiState.hasGitIntegrationState(): Boolean =
    workspaceGitDetail != null ||
        workspaceGitDetailLoading ||
        workspaceGitDetailError != null ||
        workspaceGitDiff != null ||
        workspaceGitDiffPath != null ||
        workspaceGitDiffLoading ||
        workspaceGitDiffError != null ||
        previewDiffOpen

/** The pending session of a delegation hop that had to switch host or engine first. */
internal data class PendingDelegationSelection(
    val hostId: String?,
    val engine: String,
    val sessionId: String,
    val archived: Boolean,
) {
    fun matches(hostId: String?, engine: String): Boolean =
        (this.hostId.isNullOrBlank() || hostId == null || this.hostId == hostId) &&
            RemoteDelegationPortal.sameEngine(this.engine, engine)

    companion object {
        fun fromProvenance(provenance: me.shirazu.mizar.kit.DelegationProvenance): PendingDelegationSelection =
            PendingDelegationSelection(
                hostId = provenance.callerHostId.trim().ifEmpty { null },
                engine = provenance.callerEngine,
                sessionId = provenance.callerSessionId,
                archived = false,
            )
    }
}

internal object DelegationRouting {

    /** Resolve the wire engine to a picker target, keeping the current surface when possible. */
    fun agentTargetFor(engineWire: String, current: AgentTarget?): AgentTarget? {
        val engine = AgentEngine.fromWire(engineWire) ?: return null
        if (current?.engine == engine) return current
        return AgentTarget.forConnection(engine)
    }

    /** True once a pending hop's host and engine are both active. */
    fun shouldSelectAfterSwitch(
        pending: PendingDelegationSelection?,
        hostId: String?,
        currentEngine: String,
    ): Boolean = pending != null && pending.matches(hostId, currentEngine)

    /** A failed switch clears the pending hop; a successful one keeps it until selected. */
    fun pendingAfterSwitchResult(
        pending: PendingDelegationSelection?,
        succeeded: Boolean,
    ): PendingDelegationSelection? = if (succeeded) pending else null
}

/**
 * The transcript cache file path used by [me.shirazu.dshmizar.store.ConversationCache].
 *
 * Mirrors its sanitising rule so the delegation portal can check "is this session
 * available offline?" without an Android store instance or a round trip.
 */
internal fun cachedTranscriptFile(cacheRoot: File, hostKey: String, sessionId: String): File =
    File(File(cacheRoot, safeCacheComponent(hostKey)), safeCacheComponent(sessionId) + ".json")

private val unsafeCacheChars = Regex("[^A-Za-z0-9._-]")

private fun safeCacheComponent(value: String): String = value.replace(unsafeCacheChars, "_")
