package me.shirazu.dshmizar.snapshot

import me.shirazu.dshmizar.Phase
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.domain.ConversationNoticeLine
import me.shirazu.dshmizar.domain.ConversationNoticeStyle
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.NarrativeThinking
import me.shirazu.mizar.kit.PreviewHistoryItem
import me.shirazu.mizar.kit.PreviewTarget
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionBackgroundTaskStatus
import me.shirazu.mizar.kit.SessionFilesAggregator
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.SessionGoal
import me.shirazu.mizar.kit.SessionGoalPlanFrame
import me.shirazu.mizar.kit.SessionPlan
import me.shirazu.mizar.kit.SessionPlanStep
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.WorkspaceGitDetail
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.WorkspaceGitFileStatus
import me.shirazu.mizar.kit.WorkspaceGitStatus
import me.shirazu.dshmizar.ui.conversation.SessionStatusCardKind
import me.shirazu.dshmizar.ui.conversation.SessionStatusDockState
import me.shirazu.dshmizar.ui.conversation.SessionStatusInteractions
import me.shirazu.dshmizar.ui.conversation.SessionStatusPresentation
import me.shirazu.dshmizar.ui.conversation.WorkspaceGitCardState

/**
 * Fixtures for the 2026-12 parity surfaces: narrative conversation, session
 * files, top status cards and the source preview code block.
 *
 * Every timestamp is an absolute epoch millisecond relative to [FIXED_NOW]; no
 * fixture reads the wall clock or a random source. `now` is passed explicitly
 * to the production composables that accept it.
 */
internal object ParitySnapshotFixtures {

    const val FIXED_NOW: Long = 1_800_000_000_000L

    const val SESSION_ID = "session-1"
    const val HOST_ID = "host-1"
    const val WORKSPACE_ROOT = "/work/api"

    // ── 1. narrative conversation ────────────────────────────────────────────

    private fun completedSegment(): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = "seg-complete",
        turn = 1,
        anchorSeq = 10L,
        phase = NarrativePhase.COMPLETED,
        focus = "Reviewed the pairing code path",
        summary = "Fixed pairing code normalisation",
        startedAt = FIXED_NOW - 20_000L,
        endedAt = FIXED_NOW - 8_000L,
        thinking = NarrativeThinking(
            active = false,
            startedAt = FIXED_NOW - 20_000L,
            elapsedMs = 12_000L,
        ),
        items = listOf(
            NarrativeAction(
                id = "act-read",
                kind = NarrativeActionKind.READ,
                status = NarrativeActionStatus.DONE,
                presentText = "Reading PairingUri.kt",
                pastText = "Read PairingUri.kt L18-64",
                target = "PairingUri.kt",
                filePath = "src/main/kotlin/PairingUri.kt",
                startedAt = FIXED_NOW - 19_500L,
                endedAt = FIXED_NOW - 18_000L,
            ),
            NarrativeAction(
                id = "act-edit",
                kind = NarrativeActionKind.EDIT,
                status = NarrativeActionStatus.DONE,
                presentText = "Editing PairingUri.kt",
                pastText = "Edited PairingUri.kt +12 -4",
                target = "PairingUri.kt",
                filePath = "src/main/kotlin/PairingUri.kt",
                addedLines = 12,
                deletedLines = 4,
                startedAt = FIXED_NOW - 17_000L,
                endedAt = FIXED_NOW - 12_000L,
                longRunning = true,
            ),
            NarrativeAction(
                id = "act-rejected",
                kind = NarrativeActionKind.COMMAND,
                status = NarrativeActionStatus.REJECTED,
                presentText = "Requesting the branch push",
                pastText = "Rejected the push to origin/fix/pairing",
                target = "git push",
                startedAt = FIXED_NOW - 11_000L,
                endedAt = FIXED_NOW - 10_000L,
            ),
            NarrativeAction(
                id = "act-group",
                kind = NarrativeActionKind.GROUP,
                status = NarrativeActionStatus.DONE,
                presentText = "Searching the pairing files",
                pastText = "Searched 2 pairing files",
                target = "PairingUri.kt",
                startedAt = FIXED_NOW - 9_000L,
                endedAt = FIXED_NOW - 8_500L,
                children = listOf(
                    NarrativeAction(
                        id = "act-group-search",
                        kind = NarrativeActionKind.SEARCH,
                        status = NarrativeActionStatus.DONE,
                        presentText = "Searching PairingUri.kt",
                        pastText = "Searched PairingUri.kt for lowercase calls",
                        target = "PairingUri.kt",
                        startedAt = FIXED_NOW - 9_000L,
                        endedAt = FIXED_NOW - 8_700L,
                    ),
                    NarrativeAction(
                        id = "act-group-read",
                        kind = NarrativeActionKind.READ,
                        status = NarrativeActionStatus.DONE,
                        presentText = "Reading PairingUriTest.kt",
                        pastText = "Read PairingUriTest.kt",
                        target = "PairingUriTest.kt",
                        startedAt = FIXED_NOW - 8_700L,
                        endedAt = FIXED_NOW - 8_500L,
                    ),
                ),
            ),
        ),
    )

    private fun runningSegment(): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = "seg-running",
        turn = 2,
        anchorSeq = null,
        phase = NarrativePhase.RUNNING,
        focus = "Writing the regression test",
        summary = null,
        startedAt = FIXED_NOW - 5_000L,
        endedAt = null,
        thinking = NarrativeThinking(
            active = true,
            startedAt = FIXED_NOW - 5_000L,
            elapsedMs = null,
        ),
        items = listOf(
            NarrativeAction(
                id = "act-running-search",
                kind = NarrativeActionKind.SEARCH,
                status = NarrativeActionStatus.RUNNING,
                presentText = "Searching PairingUriTest.kt for uppercase cases",
                pastText = "Searched PairingUriTest.kt for uppercase cases",
                target = "PairingUriTest.kt",
                filePath = "src/test/kotlin/PairingUriTest.kt",
                startedAt = FIXED_NOW - 4_000L,
                longRunning = true,
            ),
        ),
    )

    fun narrativeState(): NarrativeState = NarrativeState(
        sessionId = SESSION_ID,
        revision = 3,
        segments = listOf(completedSegment(), runningSegment()),
        answers = mapOf(
            "seg-complete" to NarrativeAnswerState(
                segmentId = "seg-complete",
                turn = 1,
                text = "## Pairing code normalised\n\nThe pairing code is lowercased before " +
                    "comparison, and a regression test now covers uppercase codes.",
                final = true,
            ),
            "seg-running" to NarrativeAnswerState(
                segmentId = "seg-running",
                turn = 2,
                text = "The regression test now covers uppercase codes",
                final = false,
            ),
        ),
    )

    fun narrativeConversationState(): UiState = UiState(
        phase = Phase.READY,
        selectedSessionId = SESSION_ID,
        conversation = listOf(
            ConversationItem.Message(
                id = "msg-1",
                role = ConversationItem.Role.USER,
                text = "Fix the pairing code case handling and add a regression test.",
                atMillis = FIXED_NOW - 21_000L,
            ),
        ),
        turns = emptyList(),
        narrative = narrativeState(),
        notices = listOf(
            ConversationNoticeLine(
                id = "notice-model",
                style = ConversationNoticeStyle.MODEL,
                model = "deepseek-v4.1-pro",
                effort = "high",
                seq = 9L,
                atMillis = FIXED_NOW - 21_000L,
            ),
        ),
        exhausted = true,
        reconnecting = false,
    )

    // ── 2. session files page ───────────────────────────────────────────────

    fun sessionFilesHistory(): List<PreviewHistoryItem> = listOf(
        previewHistoryItem("src/main/kotlin/PairingUri.kt", FIXED_NOW - 3 * 60_000L),
        previewHistoryItem("docs/pairing-report.md", FIXED_NOW - 18 * 60_000L),
        previewHistoryItem("src/test/kotlin/PairingUriTest.kt", FIXED_NOW - 2 * 3_600_000L),
        previewHistoryItem("build/reports/tests/pairing.html", FIXED_NOW - 5 * 3_600_000L),
        previewHistoryItem("README.md", FIXED_NOW - 26 * 3_600_000L),
    )

    private fun previewHistoryItem(path: String, viewedAt: Long): PreviewHistoryItem =
        PreviewHistoryItem(
            target = PreviewTarget(
                sessionId = SESSION_ID,
                hostId = HOST_ID,
                file = DeliveredFile(path = path),
            ),
            viewedAt = viewedAt,
        )

    fun sessionFilesGitEntries(): List<WorkspaceGitFileEntry> = listOf(
        WorkspaceGitFileEntry(
            path = "src/main/kotlin/PairingUri.kt",
            status = WorkspaceGitFileStatus.MODIFIED,
            additions = 12,
            deletions = 4,
        ),
        WorkspaceGitFileEntry(
            path = "src/test/kotlin/PairingUriTest.kt",
            status = WorkspaceGitFileStatus.MODIFIED,
            additions = 24,
            deletions = 2,
        ),
    )

    fun sessionFilesWorkspaceGit(): WorkspaceGitStatus = WorkspaceGitStatus(
        files = 2,
        additions = 36,
        deletions = 6,
    )

    fun sessionFilesSnapshot(): SessionFilesSnapshot {
        val turns = listOf(
            ConversationTurn(
                turn = 4,
                prompts = emptyList(),
                steps = emptyList(),
                startedAtMillis = FIXED_NOW - 90_000L,
                endedAtMillis = FIXED_NOW - 20_000L,
                endedReason = "completed",
                startSeq = 40L,
                endSeq = 44L,
                deliverables = listOf(
                    DeliveredFile(
                        path = "docs/pairing-report.md",
                        description = "Regression report for the pairing fix",
                    ),
                    DeliveredFile(
                        path = "src/main/kotlin/PairingUri.kt",
                        description = "Normalises the pairing code before comparison",
                    ),
                ),
            ),
        )
        val narrative = NarrativeState(
            sessionId = SESSION_ID,
            revision = 4,
            segments = listOf(
                TurnNarrativeSegment(
                    segmentId = "seg-files",
                    turn = 4,
                    anchorSeq = 40L,
                    phase = NarrativePhase.COMPLETED,
                    focus = "Updated pairing files",
                    summary = "Updated pairing files",
                    startedAt = FIXED_NOW - 90_000L,
                    endedAt = FIXED_NOW - 20_000L,
                    items = listOf(
                        NarrativeAction(
                            id = "edit-pairing",
                            kind = NarrativeActionKind.EDIT,
                            status = NarrativeActionStatus.DONE,
                            presentText = "Editing PairingUri.kt",
                            pastText = "Edited PairingUri.kt",
                            filePath = "src/main/kotlin/PairingUri.kt",
                            addedLines = 12,
                            deletedLines = 4,
                        ),
                        NarrativeAction(
                            id = "edit-test",
                            kind = NarrativeActionKind.EDIT,
                            status = NarrativeActionStatus.DONE,
                            presentText = "Editing PairingUriTest.kt",
                            pastText = "Edited PairingUriTest.kt",
                            filePath = "src/test/kotlin/PairingUriTest.kt",
                            addedLines = 24,
                            deletedLines = 2,
                        ),
                    ),
                ),
            ),
        )
        val history = sessionFilesHistory()
        return SessionFilesAggregator.aggregate(
            turns = turns,
            narrative = narrative,
            previewHistory = history,
            cachedIds = setOf(history.first().id),
            workspaceRoot = WORKSPACE_ROOT,
            gitPaths = sessionFilesGitEntries().map { it.path },
        )
    }

    // ── 3. top status surface ───────────────────────────────────────────────

    fun statusInteractions(): SessionStatusInteractions =
        SessionStatusInteractions(approvals = 1, questions = 1)

    fun statusGoalPlan(): SessionGoalPlanFrame = SessionGoalPlanFrame(
        sessionId = "session-child",
        goal = SessionGoal(
            id = "goal-1",
            revision = 3,
            objective = "Fix pairing code normalisation and add a regression test",
            phase = "active",
            roundsStarted = 1,
            maxGoalRounds = 3,
            createdAt = (FIXED_NOW - 600_000L).toDouble(),
            updatedAt = (FIXED_NOW - 30_000L).toDouble(),
        ),
        plan = SessionPlan(
            steps = listOf(
                SessionPlanStep(content = "Reproduce the lowercase pairing crash", status = "completed"),
                SessionPlanStep(content = "Normalise the pairing code", status = "completed"),
                SessionPlanStep(content = "Run the regression suite", status = "in_progress"),
                SessionPlanStep(content = "Review the final diff", status = "pending"),
            ),
        ),
    )

    fun statusWorkspaceGit(): WorkspaceGitStatus = WorkspaceGitStatus(
        files = 3,
        additions = 42,
        deletions = 9,
    )

    fun statusGitDetail(): WorkspaceGitDetail = WorkspaceGitDetail(
        branch = "fix/pairing-case",
        head = "9f3c2ab7d1e4f5a6",
        files = 3,
        additions = 42,
        deletions = 9,
        entries = listOf(
            WorkspaceGitFileEntry(
                path = "src/main/kotlin/PairingUri.kt",
                status = WorkspaceGitFileStatus.MODIFIED,
                additions = 18,
                deletions = 4,
            ),
            WorkspaceGitFileEntry(
                path = "src/test/kotlin/PairingUriTest.kt",
                status = WorkspaceGitFileStatus.ADDED,
                additions = 24,
                deletions = 0,
            ),
            WorkspaceGitFileEntry(
                path = "docs/pairing-report.md",
                status = WorkspaceGitFileStatus.DELETED,
                additions = 0,
                deletions = 5,
            ),
        ),
    )

    fun statusGitCard(): WorkspaceGitCardState = WorkspaceGitCardState(
        unlocked = true,
        detail = statusGitDetail(),
    )

    fun statusLocalSubagent(): SessionRow = SessionRow(
        sessionId = "session-subagent",
        updatedAt = (FIXED_NOW - 12_000L).toDouble(),
        running = true,
        blank = false,
        agentAvailable = true,
        cwd = WORKSPACE_ROOT,
        origin = "subagent",
    )

    fun statusTasksWithRunning(): List<SessionBackgroundTask> = listOf(
        SessionBackgroundTask(
            id = "job-1",
            kind = "shell",
            label = "Run instrumentation tests",
            status = SessionBackgroundTaskStatus.RUNNING,
            startedAt = FIXED_NOW - 45_000L,
            detail = "Connected device API 36",
        ),
        SessionBackgroundTask(
            id = "job-2",
            kind = "shell",
            label = "Build release notes",
            status = SessionBackgroundTaskStatus.COMPLETED,
            startedAt = FIXED_NOW - 180_000L,
            finishedAt = FIXED_NOW - 120_000L,
            detail = "cargo build --release",
            exitCode = 0,
        ),
        SessionBackgroundTask(
            id = "job-3",
            kind = "shell",
            label = "Legacy lint",
            status = SessionBackgroundTaskStatus.FAILED,
            startedAt = FIXED_NOW - 300_000L,
            finishedAt = FIXED_NOW - 299_000L,
            detail = "ktlint exited 1",
            exitCode = 1,
        ),
    )

    /**
     * Finished tasks only: `BackgroundTasksCard` starts a one-second wall-clock
     * ticker whenever a task is running, so a snapshot must use settled rows.
     */
    fun statusFinishedTasks(): List<SessionBackgroundTask> =
        statusTasksWithRunning().filterNot { it.isRunning }

    fun statusProvenance(): DelegationProvenance = DelegationProvenance(
        delegationId = "del-1",
        route = "wan",
        callerHostId = HOST_ID,
        callerHostName = "Studio Mac",
        callerEngine = "dsh",
        callerSessionId = "session-parent",
        callerTitle = "Fix the pairing code case handling",
        promptPreview = "Run the full instrumentation suite on the remote Windows host " +
            "and report every failing case.",
    )

    fun statusGitDock(): SessionStatusDockState = SessionStatusDockState(
        sessionId = "session-child",
        presentation = SessionStatusPresentation.Expanded(SessionStatusCardKind.GIT),
    )

    fun statusRemoteDock(): SessionStatusDockState = SessionStatusDockState(
        sessionId = "session-child",
        presentation = SessionStatusPresentation.Expanded(SessionStatusCardKind.REMOTE_DELEGATION),
    )

    // ── 4. source preview ───────────────────────────────────────────────────

    const val SOURCE_PREVIEW_NAME = "PairingUri.kt"
    const val SOURCE_PREVIEW_PATH = "src/main/kotlin/me/shirazu/dshmizar/PairingUri.kt"

    val SOURCE_PREVIEW: String = """
        package me.shirazu.dshmizar.ui.pairing

        // Normalise the pairing code before comparing it with the host.
        @Suppress("UNUSED")
        internal object PairingUri {
            fun normalize(raw: String): String = raw.trim().lowercase()
            fun parse(uri: String): PairingUri? {
                val code = uri.substringAfter("c=", "").normalize()
                val note = "Keep uppercase letters in the raw code for the regression test comparison"
                return if (code.length == 9 && code[4] == '-') PairingUri(code) else null
            }
        }
    """.trimIndent()
}
