package me.shirazu.dshmizar.domain

import me.shirazu.dshmizar.ComposerInputUiState
import me.shirazu.dshmizar.Phase
import me.shirazu.dshmizar.UiState
import me.shirazu.mizar.kit.SessionIndex
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.SessionGrouping
import me.shirazu.mizar.kit.WorkspaceRow

/**
 * Owns the single task ticket behind a full-screen Agent switch.
 *
 * Ported from iOS `App/AgentSwitchCoordinator.swift`. Only one switch may run at a
 * time: a second tap while the first is still in flight is refused, and a stale
 * ticket that finishes late cannot clear a newer one.
 */
class AgentSwitchCoordinator {

    /** One switch in flight: its monotonic id and the destination it is opening. */
    data class Ticket(val id: Long, val target: AgentTarget)

    private var nextId: Long = 0

    /** The switch currently in flight, if any. */
    var active: Ticket? = null
        private set

    /** Starts one switch unless another is still running. */
    fun begin(target: AgentTarget): Ticket? {
        if (active != null) return null
        nextId += 1
        val ticket = Ticket(nextId, target)
        active = ticket
        return ticket
    }

    /** Whether [ticket] still owns the switch; a superseded ticket is ignored. */
    fun isCurrent(ticket: Ticket): Boolean = active == ticket

    /** Clears [ticket] when it still owns the switch; false when it was superseded. */
    fun finish(ticket: Ticket): Boolean {
        if (!isCurrent(ticket)) return false
        active = null
        return true
    }
}

/**
 * Pure decisions used by the Agent switch path.
 *
 * Ported from iOS `App/AgentSwitchCoordinator.swift`'s `AgentSwitchPolicy`, with
 * the failure/recovery rules the full-screen switch relies on:
 *
 *  - A GUI/CLI surface switch reuses the socket and credential; a different engine
 *    redials, minting a fresh engine-scoped token for an account-hosted computer.
 *  - A computer that reports the target agent offline opens its cached directory
 *    instead of pretending the switch succeeded online.
 *  - A failed switch puts the original host, engine, surface, phase and cached
 *    directory back first, then retries the original connection at most once.
 *  - A reported engine scope must match the selected engine; an old host that omits
 *    the field keeps the compatibility path, proven by the connection tag.
 */
object AgentSwitchPolicy {

    /** How a picker choice reaches the target engine. */
    enum class Route {
        /** A live computer can report an offline agent with local history. */
        CACHED_DIRECTORY,

        /** An account desktop must mint a new engine-scoped credential. */
        ACCOUNT_RECONNECT,

        /** A stored pairing may redial, or open its exact cached directory. */
        STORED_RECONNECT,

        /** Both surfaces share one socket and one credential. */
        SAME_ENGINE_SURFACE,

        /** A row that is not open only remembers the choice. */
        STORED_PREFERENCE,
    }

    /** What a connection's reported scope says about the selected engine. */
    enum class Confirmation {
        MATCHES,
        LEGACY_WITHOUT_SCOPE,
        MISMATCH,
    }

    /** Everything a failed switch has to put back, captured when the ticket starts. */
    data class Origin(
        val hostId: String?,
        val target: AgentTarget,
        val phase: Phase,
        val wasConnected: Boolean,
    )

    /** What [recovery] asks the caller to restore after a failed switch. */
    data class Recovery(
        /** The original destination, with any invented surface stripped. */
        val target: AgentTarget,
        /** Put the original host record and its cached directory back in charge. */
        val restoreHost: Boolean,
        /** The phase to put the screen back into. */
        val phase: Phase,
        /** Re-read the original host's cached session index. */
        val loadCachedDirectory: Boolean,
        /** Make the single bounded reconnect of the original connection. */
        val retryOriginalConnection: Boolean,
    )

    /** The one bounded reconnect of the original connection after a failed switch. */
    const val RECOVERY_ATTEMPTS: Int = 1

    /**
     * Whether this pairing is an account-owned computer rather than a stored or
     * self-hosted one. Account desktops get engine-scoped tokens from the relay.
     */
    fun isAccountPairing(
        isSelfHosted: Boolean,
        deviceId: String,
        hostId: String,
        usesAccountRelay: Boolean,
    ): Boolean = !isSelfHosted && deviceId == hostId && usesAccountRelay

    /**
     * Choose the switch route. The order of checks is the policy: a row that is not
     * the open computer only remembers the choice; a surface change never needs a
     * new socket; an explicitly offline target opens the cached directory even on
     * an account computer; account computers then mint a token before stored
     * pairings redial.
     */
    fun route(
        isOpenHost: Boolean,
        isAccountHost: Boolean,
        isSelfHosted: Boolean,
        currentEngine: AgentEngine?,
        targetEngine: AgentEngine,
        targetAvailable: Boolean? = null,
    ): Route {
        if (!isOpenHost) return Route.STORED_PREFERENCE
        if (currentEngine == targetEngine) return Route.SAME_ENGINE_SURFACE
        if (targetAvailable == false) return Route.CACHED_DIRECTORY
        if (isAccountHost && !isSelfHosted) return Route.ACCOUNT_RECONNECT
        return Route.STORED_RECONNECT
    }

    /**
     * A reported scope must match. An older host that omits the field keeps its
     * compatibility path; the connection tag still proves which read it is.
     */
    fun confirmation(expected: AgentEngine, reported: String?): Confirmation {
        if (reported == null) return Confirmation.LEGACY_WITHOUT_SCOPE
        return if (AgentEngine.fromWire(reported) == expected) {
            Confirmation.MATCHES
        } else {
            Confirmation.MISMATCH
        }
    }

    /** A legacy host without scope is accepted; only a contradictory scope rejects. */
    fun accepts(confirmation: Confirmation): Boolean = confirmation != Confirmation.MISMATCH

    /**
     * Whether a route that would otherwise redial has to open the cached directory
     * because there is no live socket right now.
     *
     * A returning account-engine switch is the exception: the phone deliberately
     * leaves the offline directory to mint a fresh credential for the engine it was
     * already browsing.
     */
    fun shouldUseOfflineDirectory(
        route: Route,
        isConnected: Boolean,
        forceReload: Boolean = false,
        returningToAccountEngine: Boolean = false,
    ): Boolean = !isConnected && !forceReload && !returningToAccountEngine &&
        (route == Route.ACCOUNT_RECONNECT || route == Route.STORED_RECONNECT)

    /** Whether an offline account switch is going back to the engine its record names. */
    fun isReturningToAccountEngine(
        route: Route,
        browsingOfflineAgent: Boolean,
        recordEngine: AgentEngine?,
        targetEngine: AgentEngine,
    ): Boolean = route == Route.ACCOUNT_RECONNECT &&
        browsingOfflineAgent &&
        recordEngine == targetEngine

    /**
     * The phase an offline directory switch leaves the screen in: the cached shell
     * is readable, unless the screen was already failed before the switch.
     */
    fun offlineDirectoryPhase(previousPhase: Phase): Phase =
        if (previousPhase == Phase.FAILED) previousPhase else Phase.READY

    /** The surface to store for a target; an engine without surfaces stores none. */
    fun storedSurface(engine: AgentEngine, surface: AgentSurface?): AgentSurface? =
        if (engine.hasSurfaces) surface else null

    /** [target] with a surface kept only where the engine actually has one. */
    fun normalized(target: AgentTarget): AgentTarget =
        if (target.engine.hasSurfaces) target else target.copy(surface = null)

    /**
     * Whether a session row's `source` belongs to [surface].
     *
     * GUI transcripts carry `<engine>_desktop`; CLI rows have no source. An engine
     * with no surface split, or a null surface, keeps every row.
     */
    fun surfaceMatches(engine: AgentEngine, surface: AgentSurface?, source: String?): Boolean {
        if (!engine.hasSurfaces || surface == null) return true
        val gui = source == "${engine.wireName}_desktop"
        return if (surface == AgentSurface.GUI) gui else !gui
    }

    /**
     * What a failed switch must do: restore the original host/engine/surface/phase
     * and cached directory first, then ask for at most one reconnect of the
     * original connection when it was online before the switch.
     */
    fun recovery(
        origin: Origin,
        scopeChanged: Boolean,
        connectedNow: Boolean,
    ): Recovery {
        val retry = shouldRetryOriginalConnection(
            originalWasConnected = origin.wasConnected,
            connectedNow = connectedNow,
            attemptsUsed = 0,
        )
        return Recovery(
            target = normalized(origin.target),
            restoreHost = scopeChanged,
            phase = origin.phase,
            loadCachedDirectory = scopeChanged || !connectedNow,
            retryOriginalConnection = retry,
        )
    }

    /** The one bounded reconnect of the original connection after a failed switch. */
    fun shouldRetryOriginalConnection(
        originalWasConnected: Boolean,
        connectedNow: Boolean,
        attemptsUsed: Int,
    ): Boolean = originalWasConnected && !connectedNow && attemptsUsed < RECOVERY_ATTEMPTS

    /**
     * The phase left on screen when the single recovery reconnect also fails: the
     * restored cached directory stays readable when there is one, rather than
     * trapping the operator in the failed target or a blank screen.
     */
    fun recoveredOfflinePhase(hasCachedDirectory: Boolean): Phase? =
        if (hasCachedDirectory) Phase.READY else null

    /**
     * Whether a route with this decision opens a socket.
     *
     * A cached directory, a same-engine surface change and a stored preference are
     * local decisions: none of them may dial. The two reconnect routes are the only
     * ones that need a live connection.
     */
    fun dialsNetwork(route: Route): Boolean =
        route == Route.ACCOUNT_RECONNECT || route == Route.STORED_RECONNECT

    /** The cached directory one engine/surface may draw while offline. */
    data class CachedDirectory(
        val sessions: List<SessionRow>,
        val titles: Map<String, String>,
        val workspacePaths: List<String>,
        val workspaces: List<WorkspaceRow>,
        /** Whether this phone actually holds a directory for this target. */
        val hasDirectory: Boolean,
    )

    /**
     * Read one target's cached directory from a stored index.
     *
     * A target-specific index (`targetScoped`) was written by a connection scoped
     * to that exact engine/surface, so its unprefixed legacy rows belong to it. A
     * host-wide fallback index may contain another engine's rows; those are dropped,
     * and unprefixed rows are only trusted for DSH (the legacy connection default).
     * Old-engine rows are never relabelled as the new engine.
     */
    fun cachedDirectory(
        index: SessionIndex?,
        target: AgentTarget,
        targetScoped: Boolean,
    ): CachedDirectory {
        val normalized = normalized(target)
        if (index == null) {
            return CachedDirectory(emptyList(), emptyMap(), emptyList(), emptyList(), hasDirectory = false)
        }
        val rows = index.sessions.filter { row ->
            val named = AgentScoping.namedEngine(row.sessionId)
            when {
                named != null -> named == normalized.engine
                targetScoped -> true
                else -> normalized.engine == AgentEngine.DSH
            }
        }
        val ids = rows.mapTo(HashSet()) { it.sessionId }
        val paths = index.workspacePaths.distinct()
        val workspaces = paths.map { path ->
            WorkspaceRow(
                workspaceId = path,
                path = path,
                title = SessionGrouping.lastComponent(path),
            )
        }
        return CachedDirectory(
            sessions = rows,
            titles = index.titles.filterKeys { it in ids },
            workspacePaths = paths,
            workspaces = workspaces,
            hasDirectory = targetScoped || rows.isNotEmpty(),
        )
    }

    /**
     * Drop every screen fact that belonged to the previous engine or its socket.
     *
     * What survives is the pairing, the account, the server choice and the phone's
     * preferences. The old list, workspace set, open conversation, narrative rows,
     * live turn, pending interactions and catalogs all belong to the old scope and
     * must never be drawn under the newly selected engine.
     */
    fun clearedForEngineChange(state: UiState, target: AgentTarget): UiState {
        val normalized = normalized(target)
        return state.copy(
            welcome = null,
            offlineBrowser = false,
            subagentTitles = emptyMap(),
            subagentLoading = false,
            sessions = emptyList(),
            titles = emptyMap(),
            workspacePaths = emptySet(),
            workspaces = emptyList(),
            groups = emptyList(),
            selectedSessionId = null,
            conversation = emptyList(),
            turns = emptyList(),
            oldestSeq = null,
            hasMore = false,
            exhausted = false,
            stats = null,
            pending = null,
            modelCatalog = null,
            permissionCatalog = null,
            modelChoice = emptyMap(),
            newSessionModel = null,
            problem = null,
            reconnecting = false,
            disconnectReason = null,
            latencyMillis = null,
            connectedAtMillis = null,
            latencyHistory = emptyList(),
            needsPairing = false,
            statsError = null,
            conversationError = null,
            loadingConversation = false,
            busy = false,
            refreshing = false,
            newestSeq = null,
            activity = null,
            activityExpanded = false,
            activityLoading = false,
            activityLoadingOlder = false,
            activityError = null,
            attachments = emptyList(),
            attachmentCapabilities = null,
            attachmentBusy = false,
            composer = ComposerInputUiState(),
            liveTurn = null,
            narrative = null,
            provenance = null,
            notices = emptyList(),
            agentCatalog = state.agentCatalog.copy(current = normalized),
        )
    }
}
