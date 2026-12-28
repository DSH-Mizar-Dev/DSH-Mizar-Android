package me.shirazu.dshmizar.ui.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.Format
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionBackgroundTaskStatus

/** Counts for the dock capsule and the card header. */
internal data class BackgroundTaskSummary(
    val running: Int,
    val completed: Int,
    val failed: Int,
    val killed: Int,
) {
    val finished: Int get() = completed + failed + killed
    val total: Int get() = running + finished
    val isEmpty: Boolean get() = total == 0
}

/** One task reduced to the values the read-only card draws. */
internal data class BackgroundTaskRow(
    val task: SessionBackgroundTask,
    val title: String,
    val kind: String,
    val durationMillis: Long?,
    val durationRunning: Boolean,
    val status: SessionBackgroundTaskStatus,
    val exitCode: Int?,
    val detail: String?,
)

internal object BackgroundTasksProjection {

    fun summary(tasks: List<SessionBackgroundTask>): BackgroundTaskSummary {
        var running = 0
        var completed = 0
        var failed = 0
        var killed = 0
        for (task in tasks) {
            when (task.status) {
                SessionBackgroundTaskStatus.RUNNING -> running += 1
                SessionBackgroundTaskStatus.COMPLETED -> completed += 1
                SessionBackgroundTaskStatus.FAILED -> failed += 1
                SessionBackgroundTaskStatus.KILLED -> killed += 1
            }
        }
        return BackgroundTaskSummary(
            running = running,
            completed = completed,
            failed = failed,
            killed = killed,
        )
    }

    /** Title fallback: the host's label, then its kind, then the task id. */
    fun title(task: SessionBackgroundTask): String =
        task.label.trim().ifEmpty { task.kind.trim().ifEmpty { task.id } }

    /**
     * Elapsed milliseconds for a running task (up to [nowMillis]) or a settled one
     * (up to `finishedAt`). A settled task without `finishedAt`, or a task with no
     * start time, has no known duration.
     */
    fun durationMillis(task: SessionBackgroundTask, nowMillis: Long): Long? {
        val started = task.startedAt
        if (started <= 0L) return null
        val finished = task.finishedAt
        val end = when {
            finished != null && finished > 0L -> finished
            task.isRunning -> nowMillis
            else -> return null
        }
        return (end - started).coerceAtLeast(0L)
    }

    fun detail(task: SessionBackgroundTask): String? =
        task.detail?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Rows in the host's reading order: running tasks first (newest start first),
     * then finished tasks by end time. The list is normalised through
     * [SessionBackgroundTask.ordered] even though decoded frames already arrive sorted.
     */
    fun rows(tasks: List<SessionBackgroundTask>, nowMillis: Long): List<BackgroundTaskRow> =
        SessionBackgroundTask.ordered(tasks).map { task ->
            BackgroundTaskRow(
                task = task,
                title = title(task),
                kind = task.kind.trim(),
                durationMillis = durationMillis(task, nowMillis),
                durationRunning = task.isRunning,
                status = task.status,
                exitCode = task.exitCode,
                detail = detail(task),
            )
        }
}

/**
 * Read-only background-task monitor.
 *
 * The capsule in the dock shows only static counts. This card mounts a one-second
 * ticker only while at least one task is running and the card is on screen, so a
 * finished list has no timer at all and the capsule row never ticks.
 */
@Composable
internal fun BackgroundTasksCard(
    tasks: List<SessionBackgroundTask>,
    onCollapse: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (tasks.isEmpty()) return

    val summary = remember(tasks) { BackgroundTasksProjection.summary(tasks) }
    val hasRunning = summary.running > 0
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(hasRunning) {
        if (!hasRunning) return@LaunchedEffect
        while (isActive) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val rows = remember(tasks, now) { BackgroundTasksProjection.rows(tasks, now) }
    val maxListHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.30f).coerceIn(140.dp, 260.dp)

    StatusCardSurface(modifier = modifier) {
        StatusCardHeader(
            title = stringResource(R.string.status_background_tasks_title),
            onCollapse = onCollapse,
        ) {
            Row(
                modifier = Modifier.padding(end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (summary.running > 0) {
                    Text(
                        stringResource(R.string.status_background_running, summary.running),
                        style = MaterialTheme.typography.labelSmall,
                        color = MizarColors.Running,
                    )
                }
                if (summary.finished > 0) {
                    Text(
                        stringResource(R.string.status_background_finished, summary.finished),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxListHeight),
            contentPadding = PaddingValues(bottom = 6.dp),
        ) {
            items(rows) { row ->
                BackgroundTaskRowItem(row)
            }
        }
    }
}

@Composable
private fun BackgroundTaskRowItem(row: BackgroundTaskRow) {
    val statusLabel = stringResource(
        when (row.status) {
            SessionBackgroundTaskStatus.RUNNING -> R.string.status_background_status_running
            SessionBackgroundTaskStatus.COMPLETED -> R.string.status_background_status_completed
            SessionBackgroundTaskStatus.FAILED -> R.string.status_background_status_failed
            SessionBackgroundTaskStatus.KILLED -> R.string.status_background_status_killed
        },
    )
    val statusTint = when (row.status) {
        SessionBackgroundTaskStatus.RUNNING -> MizarColors.Running
        SessionBackgroundTaskStatus.COMPLETED -> MizarColors.Running
        SessionBackgroundTaskStatus.FAILED -> MizarColors.Failure
        SessionBackgroundTaskStatus.KILLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier.padding(top = 1.dp).size(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (row.status) {
                SessionBackgroundTaskStatus.RUNNING -> CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.8.dp,
                    color = statusTint,
                )

                SessionBackgroundTaskStatus.COMPLETED -> Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(16.dp),
                )

                SessionBackgroundTaskStatus.FAILED -> Icon(
                    Icons.Default.Warning,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(16.dp),
                )

                SessionBackgroundTaskStatus.KILLED -> Icon(
                    Icons.Default.Cancel,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                row.durationMillis?.let { millis ->
                    Format.duration(millis)?.let { durationText ->
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                if (row.durationRunning) R.string.status_background_running_for
                                else R.string.status_background_took,
                                durationText,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 1.dp)) {
                Text(
                    statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusTint,
                )
                row.exitCode?.let { code ->
                    val label = stringResource(R.string.status_background_exit_code, code)
                    val spoken = stringResource(R.string.status_background_exit_code_spoken, code)
                    Text(
                        " · $label",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { contentDescription = spoken },
                    )
                }
            }
            row.detail?.let { detail ->
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
