package me.shirazu.dshmizar.ui.shell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import me.shirazu.dshmizar.FilePreviewUiState
import me.shirazu.dshmizar.UiState
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.WorkspaceGitStatus

/**
 * The right column on a wide screen: the same three pages as the phone's drawer,
 * standing instead of sliding.
 *
 * The switcher itself lives in [SidePlane], shared with the narrow layout, so the
 * two cannot drift into different sets of pages.
 *
 * @param state - everything the pages read.
 * @param preview - retained for the shared shell call site. Previews open in their
 *   own modal sheet, while the standing middle page is the session files page.
 * @param onScreen - which turns the conversation is currently showing.
 * @param onPick - called when a turn is picked from the index.
 * @param onLoadSubagentTitles - called when the legacy subagents page comes to the front.
 * @param sessionFiles - aggregated files snapshot; derived from [state] when null.
 * @param gitEntries - working-tree entries for the diff shortcut.
 * @param workspaceGit - working-tree summary for the files page header.
 * @param previewUnlocked - gate for preview affordances on the files page.
 * @param onOpenFile - open a file preview for `(path, name)`.
 * @param onOpenDiff - open the workspace Git diff for a path.
 * @param onRemovePreview - drop one preview history entry.
 * @param onClearHistory - clear the session's preview history footprint.
 */
@Composable
fun WideSidePlane(
    state: UiState,
    preview: FilePreviewUiState,
    onScreen: Set<Int>,
    onPick: (Int) -> Unit,
    onLoadSubagentTitles: () -> Unit = {},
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
    var page by remember { mutableStateOf(SidePage.TURNS) }
    // Only read the children's names when their legacy page is actually in front,
    // and read them again for a different session.
    LaunchedEffect(page, state.selectedSessionId) {
        if (page == SidePage.SUBAGENTS) onLoadSubagentTitles()
    }
    SidePlane(
        page = page,
        onPage = { page = it },
        state = state,
        preview = preview,
        now = System.currentTimeMillis(),
        onScreen = onScreen,
        onPick = onPick,
        modifier = Modifier.fillMaxSize(),
        sessionFiles = sessionFiles,
        gitEntries = gitEntries,
        workspaceGit = workspaceGit,
        previewUnlocked = previewUnlocked,
        onOpenFile = onOpenFile,
        onOpenDiff = onOpenDiff,
        onRemovePreview = onRemovePreview,
        onClearHistory = onClearHistory,
        onLoadGitDetail = onLoadGitDetail,
    )
}
