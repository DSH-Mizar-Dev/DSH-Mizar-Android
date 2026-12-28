package me.shirazu.dshmizar.ui.conversation

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.Format
import me.shirazu.dshmizar.ui.design.Corner
import me.shirazu.dshmizar.ui.design.Motion
import me.shirazu.mizar.kit.PreviewKind
import me.shirazu.mizar.kit.SessionFilesAggregator
import me.shirazu.mizar.kit.SessionFilesFilter
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.SessionOutputFile
import me.shirazu.mizar.kit.SessionPreviewRecord
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.WorkspaceGitStatus
import kotlin.math.roundToInt

/** What changed a delivered file beyond its delivery. */
internal enum class SessionOutputChange { CREATED, MODIFIED }

/** Why an output row may not lead straight to a preview. */
internal enum class SessionOutputIssue { PATH_UNKNOWN, UNSUPPORTED }

/**
 * One output row reduced for drawing: merged delivery + change facts, the
 * subtitle fragments, and the action paths. Pure so the mapping can be tested
 * without Compose.
 */
internal data class SessionOutputRow(
    val id: String,
    val fileName: String,
    val path: String,
    val previewPath: String?,
    val badge: String,
    val kind: PreviewKind,
    val delivered: Boolean,
    val deliveredAndChanged: Boolean,
    val modified: Boolean,
    val created: Boolean,
    val detail: String?,
    val directory: String?,
    val lineDelta: String?,
    val change: SessionOutputChange?,
    val turn: Int?,
    val openable: Boolean,
    val issue: SessionOutputIssue?,
    /** The workspace Git entry this preview path matches, when one exists. */
    val diffPath: String?,
)

internal fun sessionOutputRows(
    snapshot: SessionFilesSnapshot,
    gitEntries: List<WorkspaceGitFileEntry> = emptyList(),
    workspaceRoot: String? = null,
    filter: SessionFilesFilter = SessionFilesFilter.ALL,
): List<SessionOutputRow> = snapshot.filteredOutputs(filter).map { file ->
    sessionOutputRow(file, gitEntries, workspaceRoot)
}

internal fun sessionOutputRow(
    file: SessionOutputFile,
    gitEntries: List<WorkspaceGitFileEntry> = emptyList(),
    workspaceRoot: String? = null,
): SessionOutputRow {
    val declared = file.previewPath?.trim()?.takeIf { it.isNotEmpty() }
    val diffEntry = if (declared != null && gitEntries.isNotEmpty()) {
        SessionFilesAggregator.matchGitPath(declared, gitEntries, workspaceRoot)
    } else {
        null
    }
    val change = when {
        file.hasLineDelta -> null
        file.isCreated -> SessionOutputChange.CREATED
        file.isModified -> SessionOutputChange.MODIFIED
        else -> null
    }
    val issue = when {
        declared == null -> SessionOutputIssue.PATH_UNKNOWN
        !file.kind.isPreviewable -> SessionOutputIssue.UNSUPPORTED
        else -> null
    }
    return SessionOutputRow(
        id = file.id,
        fileName = file.fileName,
        path = declared ?: file.path,
        previewPath = declared,
        badge = file.kind.badge,
        kind = file.kind,
        delivered = file.isDelivered,
        deliveredAndChanged = file.isDelivered && (file.isModified || file.isCreated),
        modified = file.isModified,
        created = file.isCreated,
        detail = file.detail?.trim()?.takeIf { it.isNotEmpty() },
        directory = file.directory?.trim()?.takeIf { it.isNotEmpty() },
        lineDelta = file.lineDeltaText,
        change = change,
        turn = file.latestTurn,
        openable = declared != null,
        issue = issue,
        diffPath = diffEntry?.path?.takeIf { it.isNotBlank() },
    )
}

/** Which sections the chosen filter shows. */
internal fun sessionFilesShowsOutputs(filter: SessionFilesFilter): Boolean =
    filter != SessionFilesFilter.PREVIEW_HISTORY

internal fun sessionFilesShowsHistory(filter: SessionFilesFilter): Boolean =
    filter == SessionFilesFilter.ALL || filter == SessionFilesFilter.PREVIEW_HISTORY

/** The preview rows the "all" view shows before "view all", or the whole list in its own pill. */
internal fun visiblePreviewHistory(
    snapshot: SessionFilesSnapshot,
    filter: SessionFilesFilter,
    limit: Int = SessionFilesSnapshot.PREVIEW_HISTORY_PREVIEW_LIMIT,
): List<SessionPreviewRecord> = when (filter) {
    SessionFilesFilter.PREVIEW_HISTORY -> snapshot.previewHistory
    SessionFilesFilter.ALL -> snapshot.recentPreviewHistory(limit)
    SessionFilesFilter.DELIVERED, SessionFilesFilter.MODIFIED -> emptyList()
}

internal fun hasMorePreviewHistory(
    snapshot: SessionFilesSnapshot,
    filter: SessionFilesFilter,
    limit: Int = SessionFilesSnapshot.PREVIEW_HISTORY_PREVIEW_LIMIT,
): Boolean = filter == SessionFilesFilter.ALL && snapshot.previewHistory.size > limit.coerceAtLeast(0)

internal fun sessionFilesEmpty(snapshot: SessionFilesSnapshot, filter: SessionFilesFilter): Boolean = when (filter) {
    SessionFilesFilter.ALL -> snapshot.outputs.isEmpty() && snapshot.previewHistory.isEmpty()
    SessionFilesFilter.DELIVERED -> snapshot.deliveredOutputs.isEmpty()
    SessionFilesFilter.MODIFIED -> snapshot.modifiedOutputs.isEmpty()
    SessionFilesFilter.PREVIEW_HISTORY -> snapshot.previewHistory.isEmpty()
}

internal fun sessionFilesEmptyMessageRes(filter: SessionFilesFilter): Int = when (filter) {
    SessionFilesFilter.ALL -> R.string.session_files_empty_all
    SessionFilesFilter.DELIVERED -> R.string.session_files_empty_delivered
    SessionFilesFilter.MODIFIED -> R.string.session_files_empty_modified
    SessionFilesFilter.PREVIEW_HISTORY -> R.string.session_files_empty_history
}

internal fun sessionFilesFilterLabelRes(filter: SessionFilesFilter): Int = when (filter) {
    SessionFilesFilter.ALL -> R.string.session_files_filter_all
    SessionFilesFilter.DELIVERED -> R.string.session_files_filter_delivered
    SessionFilesFilter.MODIFIED -> R.string.session_files_filter_modified
    SessionFilesFilter.PREVIEW_HISTORY -> R.string.session_files_filter_history
}

internal fun sessionFilesFilterTag(filter: SessionFilesFilter): String = when (filter) {
    SessionFilesFilter.ALL -> "session.files.filter.all"
    SessionFilesFilter.DELIVERED -> "session.files.filter.delivered"
    SessionFilesFilter.MODIFIED -> "session.files.filter.modified"
    SessionFilesFilter.PREVIEW_HISTORY -> "session.files.filter.history"
}

/** The directory part of a preview history path, when it has one. */
internal fun previewRecordDirectory(record: SessionPreviewRecord): String? {
    val path = record.item.target.path.trimEnd('/', '\\')
    val slash = path.lastIndexOfAny(charArrayOf('/', '\\'))
    if (slash <= 0) return null
    val directory = path.substring(0, slash)
    return directory.takeIf { it.isNotEmpty() && it != "." }
}

/**
 * The files page: this session's own outputs, then the operator's preview history.
 *
 * Repository-level Git state belongs on the session status dock; [gitEntries] and
 * [workspaceGit] are used here only to mark an output that currently has an
 * uncommitted change and to offer its diff shortcut.
 *
 * @param snapshot - aggregated session outputs and preview history.
 * @param gitEntries - working-tree entries of this session's repository, if loaded.
 * @param workspaceGit - the repository's summary, when the shell already holds it.
 * @param workspaceRoot - the session cwd, used to normalize paths for Git matching.
 * @param previewUnlocked - when false, a friendly explanation replaces the lock
 *   icon affordance and rows still lead to the preview sheet's own explanation.
 * @param onOpenFile - open a preview for `(path, name)`.
 * @param onOpenDiff - open the workspace Git diff for a path.
 * @param onRemovePreview - drop one preview history entry; cached bytes stay.
 * @param onClearHistory - clear this session's preview history; cached bytes stay.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionFilesPanel(
    snapshot: SessionFilesSnapshot,
    modifier: Modifier = Modifier,
    gitEntries: List<WorkspaceGitFileEntry> = emptyList(),
    workspaceGit: WorkspaceGitStatus? = null,
    workspaceRoot: String? = null,
    previewUnlocked: Boolean = true,
    lockedMessage: String? = null,
    now: Long = System.currentTimeMillis(),
    onOpenFile: (path: String, name: String) -> Unit = { _, _ -> },
    onOpenDiff: (path: String) -> Unit = {},
    onRemovePreview: (id: String) -> Unit = {},
    onClearHistory: () -> Unit = {},
) {
    var filterOrdinal by rememberSaveable { mutableStateOf(SessionFilesFilter.ALL.ordinal) }
    val filter = SessionFilesFilter.entries.getOrElse(filterOrdinal) { SessionFilesFilter.ALL }
    var confirmClear by remember { mutableStateOf(false) }

    val rows = remember(snapshot, gitEntries, workspaceRoot, filter) {
        sessionOutputRows(snapshot, gitEntries, workspaceRoot, filter)
    }
    val history = visiblePreviewHistory(snapshot, filter)
    val showOutputs = sessionFilesShowsOutputs(filter) && rows.isNotEmpty()
    val showHistory = sessionFilesShowsHistory(filter) && history.isNotEmpty()
    val showEmpty = sessionFilesEmpty(snapshot, filter)

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("session.files.page"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SessionFilesFilter.entries.forEach { item ->
                val selected = item == filter
                val count = snapshot.count(item)
                FilterChip(
                    selected = selected,
                    onClick = { filterOrdinal = item.ordinal },
                    shape = CircleShape,
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                stringResource(sessionFilesFilterLabelRes(item)),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            )
                            if (count > 0) {
                                Text(
                                    count.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    modifier = Modifier.testTag(sessionFilesFilterTag(item)),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!previewUnlocked) {
                LockedNotice(lockedMessage)
            }

            if (showOutputs) {
                OutputsCard(
                    rows = rows,
                    workspaceGit = workspaceGit,
                    previewUnlocked = previewUnlocked,
                    onOpenFile = onOpenFile,
                    onOpenDiff = onOpenDiff,
                )
            }

            if (showHistory) {
                HistoryCard(
                    snapshot = snapshot,
                    filter = filter,
                    records = history,
                    now = now,
                    previewUnlocked = previewUnlocked,
                    onOpenFile = onOpenFile,
                    onRemovePreview = onRemovePreview,
                    onViewAll = { filterOrdinal = SessionFilesFilter.PREVIEW_HISTORY.ordinal },
                    onRequestClear = {
                        if (snapshot.previewHistory.size > 1) {
                            confirmClear = true
                        } else {
                            onClearHistory()
                        }
                    },
                )
            }

            if (showEmpty) {
                EmptyState(filter)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.session_files_clear_title)) },
            text = { Text(stringResource(R.string.session_files_clear_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClearHistory()
                    },
                    modifier = Modifier.testTag("session.files.clear.confirm"),
                ) {
                    Text(
                        stringResource(R.string.session_files_clear),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClear = false },
                    modifier = Modifier.testTag("session.files.clear.cancel"),
                ) {
                    Text(stringResource(R.string.session_files_cancel))
                }
            },
        )
    }
}

@Composable
private fun LockedNotice(message: String?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f), Corner.md)
            .padding(14.dp)
            .testTag("session.files.locked"),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.size(20.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                stringResource(R.string.session_files_locked_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                message?.takeIf { it.isNotBlank() } ?: stringResource(R.string.session_files_locked_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun OutputsCard(
    rows: List<SessionOutputRow>,
    workspaceGit: WorkspaceGitStatus?,
    previewUnlocked: Boolean,
    onOpenFile: (path: String, name: String) -> Unit,
    onOpenDiff: (path: String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md)
            .testTag("session.files.outputs"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.session_files_outputs_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            if (workspaceGit != null && workspaceGit.files > 0) {
                Text(
                    stringResource(R.string.session_files_workspace_count, workspaceGit.files),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                        .testTag("session.files.workspace.summary"),
                )
            }
        }
        rows.forEachIndexed { index, row ->
            if (index > 0) InsetDivider()
            OutputRow(row, previewUnlocked, onOpenFile, onOpenDiff)
        }
    }
}

@Composable
private fun OutputRow(
    row: SessionOutputRow,
    previewUnlocked: Boolean,
    onOpenFile: (path: String, name: String) -> Unit,
    onOpenDiff: (path: String) -> Unit,
) {
    val subtitle = buildList {
        row.detail?.let(::add)
        row.directory?.let(::add)
        if (row.lineDelta != null) {
            add(row.lineDelta)
        } else if (row.change != null) {
            add(
                stringResource(
                    when (row.change) {
                        SessionOutputChange.CREATED -> R.string.session_files_created
                        SessionOutputChange.MODIFIED -> R.string.session_files_modified
                    },
                ),
            )
        }
        row.turn?.let { add(stringResource(R.string.session_files_turn, it)) }
    }.joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = row.openable,
                role = Role.Button,
                onClickLabel = row.fileName,
            ) {
                val path = row.previewPath ?: return@clickable
                onOpenFile(path, row.fileName)
            }
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)
            .testTag("session.files.output.${row.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FileBadge(row.badge, row.kind)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    row.fileName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (row.deliveredAndChanged) {
                    TinyPill(stringResource(R.string.session_files_delivered_badge))
                }
                row.issue?.let { issue ->
                    TinyPill(
                        stringResource(
                            when (issue) {
                                SessionOutputIssue.PATH_UNKNOWN -> R.string.session_files_unknown_path
                                SessionOutputIssue.UNSUPPORTED -> R.string.session_files_unavailable_preview
                            },
                        ),
                        modifier = Modifier.testTag("session.files.output.issue.${row.id}"),
                    )
                }
            }
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (previewUnlocked && row.diffPath != null) {
            IconButton(
                onClick = { onOpenDiff(row.diffPath) },
                modifier = Modifier
                    .size(38.dp)
                    .testTag("session.files.output.diff.${row.id}"),
            ) {
                Icon(
                    Icons.Default.Compare,
                    contentDescription = stringResource(R.string.session_files_open_diff),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (row.openable) {
            Icon(
                if (previewUnlocked) Icons.Default.ChevronRight else Icons.Default.Lock,
                contentDescription = null,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HistoryCard(
    snapshot: SessionFilesSnapshot,
    filter: SessionFilesFilter,
    records: List<SessionPreviewRecord>,
    now: Long,
    previewUnlocked: Boolean,
    onOpenFile: (path: String, name: String) -> Unit,
    onRemovePreview: (id: String) -> Unit,
    onViewAll: () -> Unit,
    onRequestClear: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md)
            .testTag("session.files.history"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.session_files_history_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            if (snapshot.previewHistory.isNotEmpty()) {
                TextButton(
                    onClick = onRequestClear,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.testTag("session.files.clear"),
                ) {
                    Text(
                        stringResource(R.string.session_files_clear),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        records.forEachIndexed { index, record ->
            if (index > 0) InsetDivider()
            HistoryRow(
                record = record,
                now = now,
                previewUnlocked = previewUnlocked,
                onOpen = {
                    onOpenFile(record.item.target.path, record.item.target.file.name)
                },
                onDelete = { onRemovePreview(record.id) },
            )
        }
        if (hasMorePreviewHistory(snapshot, filter)) {
            InsetDivider()
            TextButton(
                onClick = onViewAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("session.files.viewAllHistory"),
            ) {
                Text(
                    stringResource(R.string.session_files_view_all, snapshot.previewHistory.size),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun HistoryRow(
    record: SessionPreviewRecord,
    now: Long,
    previewUnlocked: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val target = record.item.target
    val file = target.file
    val revealPx = with(LocalDensity.current) { 64.dp.toPx() }
    val offset = remember(record.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()

    fun settle(open: Boolean) {
        scope.launch {
            offset.animateTo(
                targetValue = if (open) -revealPx else 0f,
                animationSpec = Motion.snappy(),
            )
        }
    }

    val directory = previewRecordDirectory(record)
    val time = record.item.viewedAt
        .takeIf { it > 0 }
        ?.let { Format.relativeTime(it, now) }
    val subtitle = listOfNotNull(directory, time).joinToString(" · ")

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clipToBounds()
            .testTag("session.files.history.${record.id}"),
    ) {
        if (offset.value < -0.5f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(MaterialTheme.colorScheme.errorContainer),
                contentAlignment = Alignment.CenterEnd,
            ) {
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .width(64.dp)
                        .testTag("session.files.history.swipeDelete"),
                ) {
                    Icon(
                        Icons.Default.DeleteOutline,
                        contentDescription = stringResource(R.string.session_files_remove_history),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { translationX = offset.value }
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .pointerInput(record.id, revealPx) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                offset.snapTo((offset.value + dragAmount).coerceIn(-revealPx - 12f, 0f))
                            }
                        },
                        onDragEnd = { settle(offset.value < -revealPx * 0.5f) },
                        onDragCancel = { settle(false) },
                    )
                }
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileBadge(record.item.target.kind.badge, record.item.target.kind)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    file.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (subtitle.isNotEmpty()) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (record.isCachedOffline) {
                        Icon(
                            Icons.Default.CloudDone,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            stringResource(R.string.session_files_cached),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .size(36.dp)
                    .testTag("session.files.history.delete.${record.id}"),
            ) {
                Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = stringResource(R.string.session_files_remove_history),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                if (previewUnlocked) Icons.Default.ChevronRight else Icons.Default.Lock,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyState(filter: SessionFilesFilter) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md)
            .padding(horizontal = 20.dp, vertical = 28.dp)
            .testTag("session.files.empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            Icons.Default.Description,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(sessionFilesEmptyMessageRes(filter)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FileBadge(badge: String, kind: PreviewKind) {
    val container = when (kind) {
        PreviewKind.PDF -> MaterialTheme.colorScheme.errorContainer
        PreviewKind.MARKDOWN, PreviewKind.DOCX -> MaterialTheme.colorScheme.tertiaryContainer
        PreviewKind.IMAGE -> MaterialTheme.colorScheme.secondaryContainer
        PreviewKind.TEXT -> MaterialTheme.colorScheme.primaryContainer
        PreviewKind.OTHER -> MaterialTheme.colorScheme.surfaceVariant
    }
    val ink = when (kind) {
        PreviewKind.PDF -> MaterialTheme.colorScheme.onErrorContainer
        PreviewKind.MARKDOWN, PreviewKind.DOCX -> MaterialTheme.colorScheme.onTertiaryContainer
        PreviewKind.IMAGE -> MaterialTheme.colorScheme.onSecondaryContainer
        PreviewKind.TEXT -> MaterialTheme.colorScheme.onPrimaryContainer
        PreviewKind.OTHER -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .size(width = 38.dp, height = 34.dp)
            .background(container, Corner.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            badge,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            ),
            color = ink,
            maxLines = 1,
        )
    }
}

@Composable
private fun TinyPill(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun InsetDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 64.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
    )
}
