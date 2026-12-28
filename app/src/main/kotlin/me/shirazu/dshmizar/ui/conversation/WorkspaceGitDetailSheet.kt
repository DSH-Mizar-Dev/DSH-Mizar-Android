package me.shirazu.dshmizar.ui.conversation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.LocalMizarDark
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.Corner
import me.shirazu.mizar.kit.UnifiedDiffParser
import me.shirazu.mizar.kit.WorkspaceGitDetail
import me.shirazu.mizar.kit.WorkspaceGitFileDiff
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.WorkspaceGitFileStatus
import me.shirazu.mizar.kit.WorkspaceGitStatus

/**
 * The Git detail card and the native unified-diff reader behind the top status
 * surface.
 *
 * The host answers `session.workspaceGitDetail` and `session.workspaceGitDiff`.
 * That capability is gated by `workspaceGitDetailUnlocked`: when it is locked the
 * card never pretends it loaded a working tree, and instead explains the gate and
 * offers [onUpgrade] / [onRetry]. Every callback is owner-driven: the view never
 * fetches, so an unlocked connection is the caller's check to make before asking.
 */

/** Everything the Git card needs to draw, grouped so a state holder can hand it over in one value. */
internal data class WorkspaceGitCardState(
    val unlocked: Boolean = true,
    val detail: WorkspaceGitDetail? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val diff: WorkspaceGitFileDiff? = null,
    val diffLoading: Boolean = false,
    val diffError: String? = null,
)

internal enum class GitDetailAvailability {
    LOCKED,
    LOADING,
    ERROR,
    EMPTY,
    READY,
}

/** The compact figures the dock capsule and the Git card header both show. */
internal data class GitCapsuleSummary(
    val files: Int,
    val additions: Int,
    val deletions: Int,
    val branch: String?,
    val detached: Boolean,
    val shortHead: String?,
) {
    val dirty: Boolean get() = files > 0
}

/** The Git detail header after defaults and clamping. */
internal data class GitDetailSummary(
    val branch: String?,
    val detached: Boolean,
    val shortHead: String?,
    val files: Int,
    val additions: Int,
    val deletions: Int,
    val addShare: Float?,
    val truncated: Boolean,
)

internal object GitDetailProjection {

    /** First seven characters of the host's HEAD commit, when it sent one. */
    fun shortCommit(head: String?): String? =
        head?.trim()?.takeIf { it.isNotEmpty() }?.take(7)

    /** Added lines' share of the net change, or null when nothing was added or removed. */
    fun addShare(additions: Int, deletions: Int): Float? {
        val add = additions.coerceAtLeast(0)
        val delete = deletions.coerceAtLeast(0)
        val total = add + delete
        if (total <= 0) return null
        return add.toFloat() / total.toFloat()
    }

    /**
     * The summary capsule: the detailed answer wins when there is one, and the
     * polled `session.workspaceGit` figures fill in before the detail arrives.
     */
    fun capsule(status: WorkspaceGitStatus?, detail: WorkspaceGitDetail?): GitCapsuleSummary? {
        if (detail != null) {
            return GitCapsuleSummary(
                files = detail.files.coerceAtLeast(0),
                additions = detail.additions.coerceAtLeast(0),
                deletions = detail.deletions.coerceAtLeast(0),
                branch = detail.branch?.trim()?.takeIf { it.isNotEmpty() },
                detached = detail.detached,
                shortHead = shortCommit(detail.head),
            )
        }
        if (status != null) {
            return GitCapsuleSummary(
                files = status.files.coerceAtLeast(0),
                additions = status.additions.coerceAtLeast(0),
                deletions = status.deletions.coerceAtLeast(0),
                branch = null,
                detached = false,
                shortHead = null,
            )
        }
        return null
    }

    fun summary(detail: WorkspaceGitDetail?): GitDetailSummary? {
        if (detail == null) return null
        return GitDetailSummary(
            branch = detail.branch?.trim()?.takeIf { it.isNotEmpty() },
            detached = detail.detached,
            shortHead = shortCommit(detail.head),
            files = detail.files.coerceAtLeast(0),
            additions = detail.additions.coerceAtLeast(0),
            deletions = detail.deletions.coerceAtLeast(0),
            addShare = addShare(detail.additions, detail.deletions),
            truncated = detail.truncated,
        )
    }

    /**
     * Which body the card draws. A locked gate always wins: a stale detail or a
     * spinner from an earlier connection must never make a locked card look loaded.
     */
    fun availability(
        unlocked: Boolean,
        loading: Boolean,
        error: String?,
        detail: WorkspaceGitDetail?,
    ): GitDetailAvailability = when {
        !unlocked -> GitDetailAvailability.LOCKED
        detail != null -> GitDetailAvailability.READY
        loading -> GitDetailAvailability.LOADING
        error != null -> GitDetailAvailability.ERROR
        else -> GitDetailAvailability.EMPTY
    }

    /** Git's porcelain-style one-letter mark for a changed file. */
    fun statusLetter(status: WorkspaceGitFileStatus): String = when (status) {
        WorkspaceGitFileStatus.MODIFIED -> "M"
        WorkspaceGitFileStatus.ADDED -> "A"
        WorkspaceGitFileStatus.DELETED -> "D"
        WorkspaceGitFileStatus.RENAMED -> "R"
        WorkspaceGitFileStatus.COPIED -> "C"
        WorkspaceGitFileStatus.UNTRACKED -> "U"
    }
}

/** One parsed diff row ready for display. */
internal data class DiffDisplayRow(
    val id: Int,
    val kind: UnifiedDiffParser.LineKind,
    val oldNumber: String?,
    val newNumber: String?,
    val text: String,
    val marker: String,
)

internal enum class DiffNotice {
    BINARY,
    TRUNCATED,
    EMPTY,
}

internal object DiffDisplayProjection {

    /**
     * Rows for [UnifiedDiffParser], with display-only line numbers and a visible
     * change marker. Binary files have no text rows; the card shows a notice.
     */
    fun rows(diff: WorkspaceGitFileDiff?): List<DiffDisplayRow> {
        if (diff == null || diff.isBinary) return emptyList()
        return UnifiedDiffParser.parse(diff.patch).map { line ->
            DiffDisplayRow(
                id = line.id,
                kind = line.kind,
                oldNumber = line.oldLine?.toString(),
                newNumber = line.newLine?.toString(),
                text = line.text,
                marker = when (line.kind) {
                    UnifiedDiffParser.LineKind.ADDITION -> "+"
                    UnifiedDiffParser.LineKind.DELETION -> "-"
                    UnifiedDiffParser.LineKind.CONTEXT -> " "
                    UnifiedDiffParser.LineKind.HUNK_HEADER,
                    UnifiedDiffParser.LineKind.FILE_HEADER,
                    UnifiedDiffParser.LineKind.META,
                    -> ""
                },
            )
        }
    }

    fun notices(diff: WorkspaceGitFileDiff?): List<DiffNotice> {
        if (diff == null) return emptyList()
        return buildList {
            if (diff.isBinary) add(DiffNotice.BINARY)
            if (diff.truncated) add(DiffNotice.TRUNCATED)
            if (!diff.isBinary && diff.patch.isBlank()) add(DiffNotice.EMPTY)
        }
    }
}

@Composable
internal fun diffAddedColor(): Color =
    if (LocalMizarDark.current) Color(0xFF5BC98F) else Color(0xFF1F8A5B)

@Composable
internal fun diffDeletedColor(): Color =
    if (LocalMizarDark.current) Color(0xFFF07378) else Color(0xFFD93036)

/**
 * The Git detail card: branch, short commit, added/deleted split, the changed-file
 * list and, after tapping a row, the unified diff for that file.
 *
 * [onLoadDiff] is the request for a file's patch; tapping the same file opens the
 * diff view and reports the path. The diff view's back arrow returns to the file
 * list without collapsing the whole card, and its refresh re-requests that path.
 */
@Composable
internal fun WorkspaceGitDetailCard(
    detail: WorkspaceGitDetail?,
    diff: WorkspaceGitFileDiff?,
    unlocked: Boolean,
    loading: Boolean = false,
    error: String? = null,
    diffLoading: Boolean = false,
    diffError: String? = null,
    onLoadDiff: (String) -> Unit = {},
    onRefresh: () -> Unit = {},
    onRetry: () -> Unit = onRefresh,
    onUpgrade: () -> Unit = {},
    onCollapse: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val availability = GitDetailProjection.availability(unlocked, loading, error, detail)
    StatusCardSurface(modifier = modifier) {
        when (availability) {
            GitDetailAvailability.LOCKED -> LockedGitBody(
                onUpgrade = onUpgrade,
                onRetry = onRetry,
                onCollapse = onCollapse,
            )

            GitDetailAvailability.LOADING -> LoadingGitBody(onCollapse = onCollapse)

            GitDetailAvailability.ERROR -> ErrorGitBody(
                message = error?.takeIf { it.isNotBlank() } ?: stringResource(R.string.status_git_error),
                onRetry = onRetry,
                onCollapse = onCollapse,
            )

            GitDetailAvailability.EMPTY -> EmptyGitBody(
                onRetry = onRetry,
                onCollapse = onCollapse,
            )

            GitDetailAvailability.READY -> GitReadyBody(
                detail = detail ?: return@StatusCardSurface,
                diff = diff,
                loading = loading,
                error = error,
                diffLoading = diffLoading,
                diffError = diffError,
                onLoadDiff = onLoadDiff,
                onRefresh = onRefresh,
                onCollapse = onCollapse,
            )
        }
    }
}

@Composable
private fun LockedGitBody(
    onUpgrade: () -> Unit,
    onRetry: () -> Unit,
    onCollapse: (() -> Unit)?,
) {
    StatusCardHeader(
        title = stringResource(R.string.status_git_title),
        onCollapse = onCollapse,
    )
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.status_git_locked_title),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            stringResource(R.string.status_git_locked_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = onUpgrade,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.status_git_upgrade))
            }
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier.weight(1f),
            ) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun LoadingGitBody(onCollapse: (() -> Unit)?) {
    StatusCardHeader(
        title = stringResource(R.string.status_git_title),
        onCollapse = onCollapse,
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            stringResource(R.string.status_git_loading),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorGitBody(
    message: String,
    onRetry: () -> Unit,
    onCollapse: (() -> Unit)?,
) {
    StatusCardHeader(
        title = stringResource(R.string.status_git_title),
        onCollapse = onCollapse,
    )
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onRetry) {
            Text(stringResource(R.string.retry))
        }
    }
}

@Composable
private fun EmptyGitBody(
    onRetry: () -> Unit,
    onCollapse: (() -> Unit)?,
) {
    StatusCardHeader(
        title = stringResource(R.string.status_git_title),
        onCollapse = onCollapse,
    )
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.status_git_no_detail),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onRetry) {
            Text(stringResource(R.string.retry))
        }
    }
}

@Composable
private fun GitReadyBody(
    detail: WorkspaceGitDetail,
    diff: WorkspaceGitFileDiff?,
    loading: Boolean,
    error: String?,
    diffLoading: Boolean,
    diffError: String?,
    onLoadDiff: (String) -> Unit,
    onRefresh: () -> Unit,
    onCollapse: (() -> Unit)?,
) {
    val summary = GitDetailProjection.summary(detail) ?: return
    var selectedPath by remember { mutableStateOf<String?>(null) }
    val maxBodyHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.34f).coerceIn(160.dp, 320.dp)

    val activePath = selectedPath
    if (activePath != null) {
        val shownDiff = diff?.takeIf { it.path == activePath || it.path.isEmpty() }
        UnifiedDiffViewer(
            path = activePath,
            diff = shownDiff,
            loading = diffLoading || (shownDiff == null && diffError == null),
            error = diffError,
            onRefresh = { onLoadDiff(activePath) },
            onBack = { selectedPath = null },
            maxHeight = maxBodyHeight,
        )
        return
    }

    GitReadyHeader(
        summary = summary,
        loading = loading,
        onRefresh = onRefresh,
        onCollapse = onCollapse,
    )
    summary.addShare?.let { share ->
        GitRatioBar(share = share)
    }
    error?.takeIf { it.isNotBlank() }?.let { message ->
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MizarColors.Failure,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        )
    }
    if (summary.truncated) {
        Text(
            stringResource(R.string.status_git_truncated_list),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        )
    }
    if (detail.entries.isEmpty()) {
        Text(
            stringResource(
                if (summary.files == 0) R.string.status_git_empty else R.string.status_git_no_detail,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 14.dp),
        )
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxBodyHeight),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            items(detail.entries) { entry ->
                GitFileRow(
                    entry = entry,
                    onClick = {
                        selectedPath = entry.path
                        onLoadDiff(entry.path)
                    },
                )
            }
        }
    }
}

@Composable
private fun GitReadyHeader(
    summary: GitDetailSummary,
    loading: Boolean,
    onRefresh: () -> Unit,
    onCollapse: (() -> Unit)?,
) {
    val branchLabel = summary.branch
        ?: if (summary.detached) stringResource(R.string.status_git_detached)
        else stringResource(R.string.status_git_label)
    val commitDescription = summary.shortHead?.let { stringResource(R.string.status_git_commit, it) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.AccountTree,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    branchLabel,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.files > 0) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.size(6.dp).background(MizarColors.Waiting, CircleShape))
                }
                summary.shortHead?.let { head ->
                    Spacer(Modifier.width(8.dp))
                    Text(
                        head,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            if (commitDescription != null) contentDescription = commitDescription
                        },
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.host_git_files, summary.files),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "+${summary.additions}",
                    style = MaterialTheme.typography.labelSmall,
                    color = diffAddedColor(),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    "-${summary.deletions}",
                    style = MaterialTheme.typography.labelSmall,
                    color = diffDeletedColor(),
                )
            }
        }
        if (loading) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        } else {
            IconButton(onClick = onRefresh, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.refresh),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onCollapse != null) {
            IconButton(onClick = onCollapse, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.status_collapse),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun GitRatioBar(share: Float) {
    val left = share.coerceIn(0f, 1f)
    val right = 1f - left
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (left > 0f) {
            Box(
                Modifier
                    .weight(left.coerceAtLeast(0.001f))
                    .fillMaxHeight()
                    .background(diffAddedColor()),
            )
        }
        if (right > 0f) {
            Box(
                Modifier
                    .weight(right.coerceAtLeast(0.001f))
                    .fillMaxHeight()
                    .background(diffDeletedColor()),
            )
        }
    }
}

@Composable
private fun GitFileRow(entry: WorkspaceGitFileEntry, onClick: () -> Unit) {
    val split = remember(entry.path) { UnifiedDiffParser.splitPath(entry.path) }
    val openLabel = stringResource(R.string.status_git_open_file, entry.path)
    val letter = GitDetailProjection.statusLetter(entry.status)
    val statusTint = when (entry.status) {
        WorkspaceGitFileStatus.ADDED,
        WorkspaceGitFileStatus.UNTRACKED,
        -> diffAddedColor()

        WorkspaceGitFileStatus.DELETED -> diffDeletedColor()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = openLabel }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .background(statusTint.copy(alpha = 0.14f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                letter,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = statusTint,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                split.fileName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            split.directory?.let { directory ->
                Text(
                    directory,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (entry.isBinary) {
            Text(
                stringResource(R.string.status_git_binary),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
        } else {
            if (entry.additions > 0) {
                Text(
                    "+${entry.additions}",
                    style = MaterialTheme.typography.labelSmall,
                    color = diffAddedColor(),
                )
            }
            if (entry.deletions > 0) {
                Spacer(Modifier.width(5.dp))
                Text(
                    "-${entry.deletions}",
                    style = MaterialTheme.typography.labelSmall,
                    color = diffDeletedColor(),
                )
            }
        }
    }
}

/**
 * The native unified-diff reader.
 *
 * Parsing lives in MizarKit's [UnifiedDiffParser]; this draws hunk headers,
 * old/new line numbers, red/green rows and the wrap toggle. [diff] being null
 * while [loading] is true is the in-flight state; binary and truncated flags on
 * [diff] become their own notices rather than an empty table that looks loaded.
 */
@Composable
internal fun UnifiedDiffViewer(
    path: String?,
    diff: WorkspaceGitFileDiff?,
    loading: Boolean = false,
    error: String? = null,
    onRefresh: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    maxHeight: Dp = 320.dp,
    modifier: Modifier = Modifier,
) {
    var wrap by remember { mutableStateOf(true) }
    Column(modifier = modifier.fillMaxWidth()) {
        UnifiedDiffToolbar(
            path = path,
            diff = diff,
            loading = loading,
            wrap = wrap,
            onToggleWrap = { wrap = !wrap },
            onRefresh = onRefresh,
            onBack = onBack,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        )
        when {
            diff == null && loading -> DiffStatusBody(
                message = stringResource(R.string.status_git_diff_loading),
                showSpinner = true,
            )

            diff == null && error != null -> DiffStatusBody(
                message = error.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.status_git_diff_error),
                showSpinner = false,
                onRetry = onRefresh,
            )

            diff == null -> DiffStatusBody(
                message = stringResource(R.string.status_git_diff_empty),
                showSpinner = false,
            )

            else -> {
                val rows = remember(diff) { DiffDisplayProjection.rows(diff) }
                val notices = DiffDisplayProjection.notices(diff)
                Column(Modifier.fillMaxWidth()) {
                    if (error != null && error.isNotBlank()) {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MizarColors.Failure,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                    if (notices.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            notices.forEach { notice ->
                                Text(
                                    diffNoticeText(notice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (rows.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight),
                            contentPadding = PaddingValues(bottom = 8.dp),
                        ) {
                            items(rows, key = { it.id }) { row ->
                                DiffLineRow(row = row, wrap = wrap)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedDiffToolbar(
    path: String?,
    diff: WorkspaceGitFileDiff?,
    loading: Boolean,
    wrap: Boolean,
    onToggleWrap: () -> Unit,
    onRefresh: (() -> Unit)?,
    onBack: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.status_git_diff_back),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val split = remember(path) { UnifiedDiffParser.splitPath(path.orEmpty()) }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = if (onBack == null) 10.dp else 0.dp),
        ) {
            Text(
                split.fileName.ifEmpty { path.orEmpty() },
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = split.directory
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (subtitle != null) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (diff != null && !diff.isBinary) Spacer(Modifier.width(8.dp))
                }
                if (diff != null && !diff.isBinary) {
                    Text(
                        "+${diff.additions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = diffAddedColor(),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "-${diff.deletions}",
                        style = MaterialTheme.typography.labelSmall,
                        color = diffDeletedColor(),
                    )
                }
            }
        }
        if (diff != null && !diff.isBinary) {
            val wrapLabel = stringResource(
                if (wrap) R.string.status_git_diff_wrap else R.string.status_git_diff_nowrap,
            )
            IconButton(onClick = onToggleWrap, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.AutoMirrored.Filled.WrapText,
                    contentDescription = wrapLabel,
                    modifier = Modifier.size(18.dp),
                    tint = if (wrap) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (loading) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            }
        } else if (onRefresh != null) {
            IconButton(onClick = onRefresh, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = stringResource(R.string.refresh),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiffStatusBody(
    message: String,
    showSpinner: Boolean,
    onRetry: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (showSpinner) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onRetry != null) {
            OutlinedButton(onClick = onRetry) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun diffNoticeText(notice: DiffNotice): String = stringResource(
    when (notice) {
        DiffNotice.BINARY -> R.string.status_git_diff_binary
        DiffNotice.TRUNCATED -> R.string.status_git_diff_truncated
        DiffNotice.EMPTY -> R.string.status_git_diff_empty
    },
)

@Composable
private fun DiffLineRow(row: DiffDisplayRow, wrap: Boolean) {
    val added = diffAddedColor()
    val deleted = diffDeletedColor()
    val background = when (row.kind) {
        UnifiedDiffParser.LineKind.ADDITION -> added.copy(alpha = 0.12f)
        UnifiedDiffParser.LineKind.DELETION -> deleted.copy(alpha = 0.11f)
        UnifiedDiffParser.LineKind.HUNK_HEADER -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> Color.Transparent
    }
    val foreground = when (row.kind) {
        UnifiedDiffParser.LineKind.ADDITION -> added
        UnifiedDiffParser.LineKind.DELETION -> deleted
        UnifiedDiffParser.LineKind.HUNK_HEADER -> MaterialTheme.colorScheme.primary
        UnifiedDiffParser.LineKind.CONTEXT -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)

    if (row.kind == UnifiedDiffParser.LineKind.HUNK_HEADER ||
        row.kind == UnifiedDiffParser.LineKind.FILE_HEADER ||
        row.kind == UnifiedDiffParser.LineKind.META
    ) {
        Text(
            row.text,
            style = style.copy(fontWeight = if (row.kind == UnifiedDiffParser.LineKind.HUNK_HEADER) FontWeight.Medium else FontWeight.Normal),
            color = foreground,
            softWrap = wrap,
            maxLines = if (wrap) Int.MAX_VALUE else 1,
            overflow = if (wrap) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().background(background).padding(horizontal = 10.dp, vertical = 3.dp),
        )
        return
    }

    Row(
        modifier = Modifier.fillMaxWidth().background(background),
        verticalAlignment = Alignment.Top,
    ) {
        DiffNumberCell(row.oldNumber)
        DiffNumberCell(row.newNumber)
        Text(
            row.marker,
            style = style.copy(fontWeight = FontWeight.SemiBold),
            color = foreground,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.width(14.dp).padding(top = 3.dp),
        )
        val contentModifier = if (wrap) {
            Modifier.weight(1f).padding(end = 8.dp, top = 3.dp, bottom = 3.dp)
        } else {
            Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState())
                .padding(end = 8.dp, top = 3.dp, bottom = 3.dp)
        }
        Text(
            row.text,
            style = style,
            color = foreground,
            softWrap = wrap,
            maxLines = if (wrap) Int.MAX_VALUE else 1,
            modifier = contentModifier,
        )
    }
}

@Composable
private fun DiffNumberCell(value: String?) {
    Text(
        value.orEmpty(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontFamily = FontFamily.Monospace,
            fontFeatureSettings = "tnum",
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = Modifier
            .width(34.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f))
            .padding(horizontal = 4.dp, vertical = 3.dp),
    )
}
