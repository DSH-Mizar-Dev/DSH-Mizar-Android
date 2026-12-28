package me.shirazu.dshmizar.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.FilePreviewUiState
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.ui.conversation.SessionFilesPanel
import me.shirazu.dshmizar.ui.conversation.SessionInfoPane
import me.shirazu.dshmizar.ui.conversation.SubagentList
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.SegmentedControl
import me.shirazu.mizar.kit.SessionFilesAggregator
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.WorkspaceGitStatus

/**
 * The pages of the right-hand plane.
 *
 * The visible switcher is `Turns / Files / Session Info`, matching iOS's
 * `SessionSidePlane`. [SUBAGENTS] stays as a compatibility value and legacy
 * entry point while sub-agents move to the top status dock; it is not one of the
 * switcher's pages and still renders [SubagentList] when opened directly.
 */
enum class SidePage { TURNS, FILES, SESSION_INFO, SUBAGENTS }

/** The pages the switcher offers, in display order. */
internal val SidePlaneSwitcherPages: List<SidePage> = listOf(
    SidePage.TURNS,
    SidePage.FILES,
    SidePage.SESSION_INFO,
)

/**
 * The right-hand plane: one switcher, three pages.
 *
 * @param page - which page is showing.
 * @param onPage - called when the operator picks another.
 * @param state - everything the pages read.
 * @param preview - retained for the shell's shared call site. File previews now open
 *   in their own modal sheet and do not occupy a side-plane page.
 * @param now - the clock the turn index measures durations against.
 * @param onScreen - which turns the conversation is currently showing.
 * @param onPick - called when a turn is picked from the index.
 * @param sessionFiles - the aggregated files page snapshot; when null the panel
 *   folds the session's turns, narrative and workspace Git paths itself.
 * @param gitEntries - working-tree entries used for the per-row diff shortcut.
 * @param workspaceGit - working-tree summary for the files page header.
 * @param previewUnlocked - when false the files page explains the lock and rows
 *   still open the preview sheet's locked explanation.
 * @param onOpenFile - open a file preview for `(path, name)`.
 * @param onOpenDiff - open the workspace Git diff for a path.
 * @param onRemovePreview - drop one preview history entry.
 * @param onClearHistory - clear the session's preview history footprint.
 */
@Composable
fun SidePlane(
    page: SidePage,
    onPage: (SidePage) -> Unit,
    state: UiState,
    preview: FilePreviewUiState,
    now: Long,
    onScreen: Set<Int>,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    sessionFiles: SessionFilesSnapshot? = null,
    gitEntries: List<WorkspaceGitFileEntry> = emptyList(),
    workspaceGit: WorkspaceGitStatus? = null,
    previewUnlocked: Boolean = state.advancedFeaturesUnlocked,
    onOpenFile: (path: String, name: String) -> Unit = { _, _ -> },
    onOpenDiff: (path: String) -> Unit = {},
    onRemovePreview: (id: String) -> Unit = {},
    onClearHistory: () -> Unit = {},
    onLoadGitDetail: () -> Unit = {},
) {
    LaunchedEffect(page, state.selectedSessionId) {
        if (page == SidePage.FILES) onLoadGitDetail()
    }
    val selectedSessionRoot = state.sessions
        .firstOrNull { it.sessionId == state.selectedSessionId }
        ?.cwd
    val resolvedSnapshot = sessionFiles ?: remember(
        state.turns,
        state.narrative,
        selectedSessionRoot,
        gitEntries,
    ) {
        SessionFilesAggregator.aggregate(
            turns = state.turns,
            narrative = state.narrative,
            previewHistory = emptyList(),
            cachedIds = emptySet(),
            workspaceRoot = selectedSessionRoot,
            gitPaths = gitEntries.map { it.path },
        )
    }
    val pageLabels = listOf(
        stringResource(R.string.side_page_turns),
        stringResource(R.string.side_page_files),
        stringResource(R.string.side_page_session_info),
    )
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MizarColors.SidebarBackground)
            // Without this the switcher sits under the status bar, where the top
            // half of every segment is a system gesture rather than a button.
            .statusBarsPadding(),
    ) {
        // The house control, not Material's segmented buttons: this is the same
        // three-way choice the theme picker and the sign-in/create toggle make, and
        // it carries the travelling highlight the rest of the app uses for one.
        SegmentedControl(
            options = pageLabels,
            selected = SidePlaneSwitcherPages.indexOf(page),
            onSelect = { index -> onPage(SidePlaneSwitcherPages[index]) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
        )

        when (page) {
            SidePage.TURNS -> TurnIndex(
                state = state,
                now = now,
                onScreen = onScreen,
                onPick = onPick,
            )

            SidePage.FILES -> SessionFilesPanel(
                snapshot = resolvedSnapshot,
                gitEntries = gitEntries,
                workspaceGit = workspaceGit,
                workspaceRoot = selectedSessionRoot,
                previewUnlocked = previewUnlocked,
                onOpenFile = onOpenFile,
                onOpenDiff = onOpenDiff,
                onRemovePreview = onRemovePreview,
                onClearHistory = onClearHistory,
            )

            SidePage.SESSION_INFO -> SessionInfoPane(state)

            SidePage.SUBAGENTS -> {
                val children = state.sessions.filter {
                    it.isSubagent && it.parentSessionId == state.selectedSessionId
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    SubagentList(state = state, children = children)
                }
            }
        }
    }
}
