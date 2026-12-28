package me.shirazu.dshmizar.ui.conversation

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.domain.ConversationNoticeLine
import me.shirazu.dshmizar.domain.ConversationNoticeStyle
import me.shirazu.dshmizar.domain.ConversationNotices
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.Corner
import me.shirazu.dshmizar.ui.design.Motion
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativeAnswerState
import me.shirazu.mizar.kit.NarrativeFlow
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeThinking
import me.shirazu.mizar.kit.TurnNarrativeSegment

/** The fixed cap of the process drawer, matching the iOS Material-neutral spec. */
private val NarrativeDrawerMaxHeight = 240.dp

/**
 * One turn's process rows and answers, in reading order.
 *
 * The process row stays under its user bubble and above the reply for the whole
 * life of a segment; the formal answer comes from the narrative deltas and is
 * drawn immediately (no fake typewriter).
 */
@Composable
internal fun NarrativeSegmentColumn(
    segments: List<TurnNarrativeSegment>,
    answers: Map<String, NarrativeAnswerState>,
    now: Long,
    offline: Boolean = false,
    onCopy: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    initialExpanded: Boolean = false,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (segment in segments) {
            val answer = answers[segment.segmentId]
            NarrativeProcessRow(
                segment = segment,
                answerStreaming = !answer?.text.isNullOrBlank() && answer?.final == false && segment.isLive,
                now = now,
                offline = offline,
                initialExpanded = initialExpanded,
            )
            val text = answer?.text.orEmpty()
            if (text.isNotBlank()) {
                NarrativeAnswerText(
                    text = text,
                    streaming = answer?.final == false && segment.isLive,
                    onCopy = onCopy,
                    modifier = Modifier.testTag("narrative.answer.${segment.segmentId}"),
                )
            }
        }
    }
}

/** One segment's headline row and its optional scrolling drawer. */
@Composable
internal fun NarrativeProcessRow(
    segment: TurnNarrativeSegment,
    now: Long,
    answerStreaming: Boolean = false,
    offline: Boolean = false,
    modifier: Modifier = Modifier,
    drawerMaxHeight: androidx.compose.ui.unit.Dp = NarrativeDrawerMaxHeight,
    initialExpanded: Boolean = false,
) {
    val headline = remember(segment.phase, segment.focus, segment.summary) {
        narrativeHeadline(segment)
    }
    val headlineResolved = if (headline.isNotEmpty()) {
        headline
    } else {
        when (segment.phase) {
            NarrativePhase.STARTING -> stringResource(R.string.narrative_understanding)
            NarrativePhase.WAITING_APPROVAL -> stringResource(R.string.narrative_waiting_approval)
            NarrativePhase.WAITING_USER -> stringResource(R.string.narrative_waiting_user)
            else -> ""
        }
    }
    val canExpand = segment.items.isNotEmpty() || segment.thinking != null
    if (headlineResolved.isEmpty() && !canExpand && !(offline && segment.isLive)) return

    // `initialExpanded` seeds the first composition only. After that the operator's
    // own expand/collapse state wins; recomposition never overwrites it.
    var expanded by remember(segment.segmentId) { mutableStateOf(initialExpanded) }
    var wasAnswerStreaming by remember(segment.segmentId) { mutableStateOf(answerStreaming) }
    // As the formal answer starts streaming, yield the drawer space to it. A later
    // manual open stays open because this only runs on the transition.
    LaunchedEffect(answerStreaming) {
        if (answerStreaming && !wasAnswerStreaming && expanded) expanded = false
        wasAnswerStreaming = answerStreaming
    }
    val reduceMotion = me.shirazu.dshmizar.ui.design.LocalReduceMotion.current
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = Motion.pick(Motion.snappy()),
        label = "narrativeDrawerChevron",
    )
    val elapsed = narrativeElapsedMillis(segment, now)
    val toggleLabel = stringResource(
        if (expanded) R.string.conv_stream_hide_process else R.string.conv_stream_show_process,
    )
    val headerModifier = if (canExpand) {
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = toggleLabel) { expanded = !expanded }
    } else {
        Modifier.fillMaxWidth()
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = headerModifier
                .testTag("narrative.process.${segment.segmentId}")
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = headlineResolved,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (segment.isLive) FontWeight.Medium else FontWeight.Normal,
                    fontFeatureSettings = "tnum",
                ),
                color = if (segment.isLive) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .shimmering(active = segment.isLive && !reduceMotion),
            )
            if (elapsed != null) {
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "· ${spellDuration(elapsed)}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFeatureSettings = "tnum",
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (canExpand) {
                Spacer(Modifier.width(5.dp))
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = toggleLabel,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevron),
                )
            }
        }
        if (offline && segment.isLive) {
            Text(
                text = stringResource(R.string.narrative_offline),
                style = MaterialTheme.typography.labelSmall,
                color = MizarColors.Waiting,
                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
            )
        }
        if (expanded && canExpand) {
            NarrativeDrawer(
                segment = segment,
                now = now,
                maxHeight = drawerMaxHeight,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .testTag("narrative.drawer.${segment.segmentId}"),
            )
        }
    }
}

@Composable
private fun NarrativeDrawer(
    segment: TurnNarrativeSegment,
    now: Long,
    maxHeight: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val flow = remember(segment.items) { NarrativeFlow.present(segment.items) }
    val scroll = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .verticalScroll(scroll)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, Corner.md)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), Corner.md)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        for (action in flow.completedFlow) {
            NarrativeActionRow(action = action, now = now, nested = false)
        }
        for (action in flow.activeCluster) {
            NarrativeActionRow(action = action, now = now, nested = false)
        }
        segment.thinking?.let { thinking ->
            NarrativeThinkingRow(thinking)
        }
    }
}

@Composable
private fun NarrativeActionRow(
    action: NarrativeAction,
    now: Long,
    nested: Boolean,
) {
    var groupOpen by remember(action.id) { mutableStateOf(false) }
    val caution = action.status == NarrativeActionStatus.FAILED ||
        action.status == NarrativeActionStatus.REJECTED ||
        action.status == NarrativeActionStatus.INTERRUPTED
    val tint = when {
        caution -> MizarColors.Waiting
        action.status == NarrativeActionStatus.RUNNING -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val fact = if (action.status == NarrativeActionStatus.RUNNING) {
        action.presentText.ifBlank { action.pastText }
    } else {
        action.pastText.ifBlank { action.presentText }
    }
    val rowModifier = if (action.kind == NarrativeActionKind.GROUP) {
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { groupOpen = !groupOpen }
    } else {
        Modifier.fillMaxWidth()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("narrative.action.${action.id}"),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = rowModifier.padding(start = if (nested) 14.dp else 0.dp, top = 1.dp, bottom = 1.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = actionIcon(action),
                contentDescription = null,
                tint = tint.copy(alpha = if (caution) 1f else 0.75f),
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(14.dp),
            )
            Text(
                text = fact,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontWeight = if (action.status == NarrativeActionStatus.RUNNING) FontWeight.Medium else FontWeight.Normal,
                ),
                color = tint,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            actionClockSeconds(action, now)?.let { seconds ->
                Text(
                    text = compactSeconds(seconds),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (action.kind == NarrativeActionKind.GROUP) {
                Text(
                    text = action.children.size.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    softWrap = false,
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (groupOpen) R.string.narrative_hide_grouped else R.string.narrative_show_grouped,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier
                        .size(14.dp)
                        .rotate(if (groupOpen) 180f else 0f),
                )
            }
            if (action.delegation != null || action.kind == NarrativeActionKind.REMOTE) {
                Text(
                    text = "↗",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                if (action.delegation?.archived == true) {
                    Text(
                        text = stringResource(R.string.narrative_archived),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        if (action.kind == NarrativeActionKind.GROUP && groupOpen) {
            Column(
                modifier = Modifier.padding(start = 21.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                for (child in action.children) {
                    NarrativeActionRow(action = child, now = now, nested = true)
                }
            }
        }
    }
}

@Composable
private fun NarrativeThinkingRow(thinking: NarrativeThinking) {
    val elapsedMs = thinking.elapsedMs
    val label = when {
        thinking.active -> stringResource(R.string.narrative_thinking_active)
        elapsedMs != null -> stringResource(
            R.string.narrative_thinking_elapsed,
            spellDuration(elapsedMs.coerceAtLeast(1_000L)),
        )

        else -> stringResource(R.string.narrative_thinking_moment)
    }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier
            .testTag("narrative.thinking")
            .padding(top = 1.dp),
    )
}

/** The formal narrative answer: direct incremental Markdown, no reveal timer. */
@Composable
internal fun NarrativeAnswerText(
    text: String,
    streaming: Boolean,
    onCopy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val blocky = remember(text) { MarkdownBlocks.looksBlocky(text) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
    ) {
        Box(Modifier.widthIn(max = 680.dp)) {
            SelectionContainer {
                if (blocky) {
                    MarkdownMessage(
                        text = text,
                        color = MaterialTheme.colorScheme.onSurface,
                        codeColor = MaterialTheme.colorScheme.onSurface,
                        linkColor = MaterialTheme.colorScheme.primary,
                        onCopy = onCopy,
                    )
                } else {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            lineHeight = MaterialTheme.typography.bodyLarge.lineHeight * 1.15f,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** A centred rule for the four notice families the stream is allowed to draw. */
@Composable
internal fun ConversationNoticeSeparator(
    line: ConversationNoticeLine,
    modifier: Modifier = Modifier,
) {
    val text = noticeText(line)
    if (text.isBlank()) return
    val icon = when (line.style) {
        ConversationNoticeStyle.COMPACTING -> Icons.Default.Sync
        ConversationNoticeStyle.COMPACTED -> Icons.Default.CheckCircle
        ConversationNoticeStyle.MODEL -> Icons.Default.SwapHoriz
        ConversationNoticeStyle.EFFORT -> Icons.Default.Bolt
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag("conversation.notice")
            .semantics { contentDescription = text },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier
                .weight(1f)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

@Composable
private fun noticeText(line: ConversationNoticeLine): String {
    val model = line.model
    val effort = line.effort
    return when (line.style) {
        ConversationNoticeStyle.COMPACTING -> stringResource(R.string.notice_compacting)
        ConversationNoticeStyle.COMPACTED -> stringResource(R.string.notice_compacted)
        ConversationNoticeStyle.EFFORT -> stringResource(
            R.string.notice_effort_changed,
            effortLabel(effort.orEmpty()),
        )

        ConversationNoticeStyle.MODEL -> when {
            model != null && effort != null -> stringResource(
                R.string.notice_model_and_effort,
                model,
                effortLabel(effort),
            )

            model != null -> stringResource(R.string.notice_model_changed, model)
            effort != null -> stringResource(R.string.notice_effort_changed, effortLabel(effort))
            else -> ""
        }
    }
}

@Composable
private fun effortLabel(token: String): String = when (ConversationNotices.normalizedEffort(token)) {
    "off" -> stringResource(R.string.narrative_effort_off)
    "minimal" -> stringResource(R.string.narrative_effort_minimal)
    "low" -> stringResource(R.string.narrative_effort_low)
    "medium" -> stringResource(R.string.narrative_effort_medium)
    "high" -> stringResource(R.string.narrative_effort_high)
    "max" -> stringResource(R.string.narrative_effort_max)
    else -> token
}

private fun narrativeHeadline(segment: TurnNarrativeSegment): String {
    val raw = if (segment.isLive) segment.focus else (segment.summary ?: segment.focus)
    return raw.trim()
}

private fun narrativeElapsedMillis(segment: TurnNarrativeSegment, now: Long): Long? {
    if (segment.startedAt <= 0L) return null
    val end = if (segment.isLive) now else segment.endedAt ?: return null
    return (end - segment.startedAt).coerceAtLeast(0L)
}

private fun actionClockSeconds(action: NarrativeAction, now: Long): Long? {
    if (!action.longRunning) return null
    val started = action.startedAt ?: return null
    val fallback = if (action.status == NarrativeActionStatus.RUNNING) now else null
    val end = action.endedAt ?: fallback ?: return null
    return ((end - started).coerceAtLeast(0L) / 1_000L)
}

@Composable
private fun compactSeconds(seconds: Long): String = when {
    seconds < 60 -> stringResource(R.string.conv_seconds, seconds.toInt())
    else -> stringResource(R.string.conv_minutes, (seconds / 60).toInt(), (seconds % 60).toInt())
}

private fun actionIcon(action: NarrativeAction): ImageVector = when (action.kind) {
    NarrativeActionKind.GROUP -> Icons.Default.Checklist
    NarrativeActionKind.REMOTE -> Icons.Default.Computer
    NarrativeActionKind.SUBAGENT -> Icons.Default.People
    NarrativeActionKind.BROWSER -> Icons.Default.Public
    NarrativeActionKind.SEARCH -> Icons.Default.Search
    NarrativeActionKind.COMMAND -> Icons.Default.Terminal
    NarrativeActionKind.READ -> Icons.Default.Description
    NarrativeActionKind.WRITE, NarrativeActionKind.EDIT -> Icons.Default.Edit
    NarrativeActionKind.TOOL -> Icons.Default.Build
}
