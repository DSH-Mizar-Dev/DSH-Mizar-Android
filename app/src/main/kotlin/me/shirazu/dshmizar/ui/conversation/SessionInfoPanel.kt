package me.shirazu.dshmizar.ui.conversation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.Phase
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.domain.AgentCatalog
import me.shirazu.dshmizar.domain.AgentEngine
import me.shirazu.dshmizar.ui.Format
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.Corner
import me.shirazu.dshmizar.ui.design.Space
import me.shirazu.dshmizar.ui.modelLabel
import me.shirazu.mizar.kit.ContextBreakdown
import me.shirazu.mizar.kit.ContextPressure
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.ModelCatalog
import me.shirazu.mizar.kit.ModelSelection
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.SessionStatsFrame
import me.shirazu.mizar.kit.TokenUsage
import me.shirazu.mizar.kit.WorkspaceGroup
import me.shirazu.mizar.kit.WorkspaceRow

internal enum class SessionInfoStatus {
    READY,
    RUNNING,
    WAITING,
    RECONNECTING,
    OFFLINE,
    UNKNOWN,
}

/** How loud the context card should be about occupancy. */
internal enum class ContextRisk {
    NORMAL,
    /** At or above 75%: amber. */
    ELEVATED,
    /** At or above 90%: a soft warning. */
    HIGH,
}

internal fun contextRisk(percent: Int?): ContextRisk = when {
    percent == null -> ContextRisk.NORMAL
    percent >= 90 -> ContextRisk.HIGH
    percent >= 75 -> ContextRisk.ELEVATED
    else -> ContextRisk.NORMAL
}

/**
 * `cacheRead / (uncachedInput + cacheRead)` in whole percent, or `null` when
 * there is no real cache read figure or the share rounds to nothing.
 */
internal fun cacheHitPercent(cacheRead: Long?, uncachedInput: Long?): Int? {
    if (cacheRead == null || cacheRead <= 0) return null
    val input = uncachedInput ?: return null
    if (input < 0) return null
    val denominator = safeAdd(input, cacheRead) ?: return null
    if (denominator <= 0) return null
    val percent = Math.round(cacheRead.toDouble() / denominator.toDouble() * 100.0).toInt()
    return percent.takeIf { it > 0 }
}

/** The one-line "host · engine" label for a delegated session. */
internal fun delegationLine(provenance: DelegationProvenance?): String? {
    if (provenance == null) return null
    val host = provenance.callerHostName.trim().ifEmpty { provenance.callerHostId.trim() }
    val engine = provenance.callerEngine.trim().let { wire ->
        if (wire.isEmpty()) "" else AgentEngine.fromWire(wire)?.productName ?: wire
    }
    return listOf(host, engine).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }
}

/**
 * Everything the session-info pane shows, already reduced to values from the
 * selected session.
 *
 * Nullable figures are the protocol's "host did not say" state. A non-null zero is
 * a figure the host really reported and stays visible as zero.
 */
internal data class SessionInfoSnapshot(
    val hostId: String?,
    val sessionId: String?,
    val workspace: String?,
    val directory: String?,
    val title: String?,
    val model: String?,
    val agent: String?,
    val status: SessionInfoStatus,
    val contextWindow: Long?,
    val contextUsed: Long?,
    val contextPercent: Int?,
    val systemTokens: Long?,
    val toolsTokens: Long?,
    val messageTokens: Long?,
    val uncategorizedTokens: Long?,
    val remainingTokens: Long?,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val cacheReadTokens: Long?,
    val cacheWriteTokens: Long?,
    val totalTokens: Long?,
    /** The computer's display name, when the shell knows one. */
    val hostName: String? = null,
    /** The paired device / phone label, when known. */
    val deviceName: String? = null,
    /** Lineage when this session was delegated from another computer or agent. */
    val provenance: DelegationProvenance? = null,
    /** Cache-hit share, present only when the host reported a real `cacheRead > 0`. */
    val cacheHitPercent: Int? = null,
) {
    val hasSession: Boolean get() = !sessionId.isNullOrBlank()
    val risk: ContextRisk get() = contextRisk(contextPercent)
}

internal object SessionInfoProjection {

    fun build(
        hostId: String?,
        sessionId: String?,
        sessions: List<SessionRow>,
        titles: Map<String, String>,
        workspaces: List<WorkspaceRow>,
        groups: List<WorkspaceGroup>,
        stats: SessionStatsFrame?,
        modelChoice: ModelSelection?,
        modelCatalog: ModelCatalog?,
        agentCatalog: AgentCatalog,
        hasPendingInteraction: Boolean,
        phase: Phase,
        reconnecting: Boolean,
        offline: Boolean,
        hostName: String? = null,
        deviceName: String? = null,
        provenance: DelegationProvenance? = null,
    ): SessionInfoSnapshot {
        val row = sessionId?.let { id -> sessions.firstOrNull { it.sessionId == id } }
        val cwd = row?.cwd?.trim()?.takeIf { it.isNotEmpty() }
        val workspaceRow = cwd?.let { path -> workspaces.firstOrNull { samePath(it.path, path) } }
        val workspaceGroup = groups.firstOrNull { group ->
            samePath(group.path, cwd) || group.sessions.any { it.sessionId == sessionId }
        }
        val context = stats?.context
        val contextWindow = context?.window
        val breakdown = context?.breakdown
        val usage = stats?.tokenUsage
        val used = context?.projectedTokens ?: context?.pressureTokens
        val knownCategories = breakdown?.knownSum()
        val uncategorized = when {
            used == null || breakdown == null || knownCategories == null -> null
            else -> (used - knownCategories).coerceAtLeast(0L)
        }
        val percent = context?.percent ?: when {
            contextWindow == null || contextWindow <= 0 || used == null -> null
            else -> ((used * 100.0) / contextWindow).toInt().coerceIn(0, 100)
        }
        val selection = stats?.model?.lastUsed
            ?: modelChoice
            ?: stats?.model?.next
            ?: modelCatalog?.defaultSelection

        return SessionInfoSnapshot(
            hostId = hostId?.takeIf { it.isNotBlank() },
            sessionId = sessionId?.takeIf { it.isNotBlank() },
            workspace = workspaceRow?.title?.takeIf { it.isNotBlank() }
                ?: workspaceGroup?.title?.takeIf { it.isNotBlank() },
            directory = cwd ?: workspaceRow?.path?.takeIf { it.isNotBlank() }
                ?: workspaceGroup?.path?.takeIf { it.isNotBlank() },
            title = row?.title?.takeIf { it.isNotBlank() }
                ?: titles[sessionId]?.takeIf { it.isNotBlank() }
                ?: stats?.title?.takeIf { it.isNotBlank() },
            model = modelLabel(selection, modelCatalog) ?: selection?.model?.takeIf { it.isNotBlank() },
            agent = when {
                agentCatalog.current != null -> agentCatalog.current.shortTitle
                agentCatalog.served.isEmpty() -> "DSH"
                else -> null
            },
            status = status(row, hasPendingInteraction, phase, reconnecting, offline),
            contextWindow = context?.window,
            contextUsed = used,
            contextPercent = percent,
            systemTokens = breakdown?.systemTokens,
            toolsTokens = breakdown?.toolsTokens,
            messageTokens = breakdown?.messageTokens,
            uncategorizedTokens = uncategorized,
            remainingTokens = when {
                contextWindow == null || used == null -> null
                else -> (contextWindow - used).coerceAtLeast(0L)
            },
            inputTokens = usage?.uncachedInputTokens,
            outputTokens = usage?.outputTokens,
            cacheReadTokens = usage?.cacheReadTokens,
            cacheWriteTokens = usage?.cacheWriteTokens,
            totalTokens = usage?.totalOrNull(),
            hostName = hostName?.trim()?.takeIf { it.isNotEmpty() },
            deviceName = deviceName?.trim()?.takeIf { it.isNotEmpty() },
            provenance = provenance,
            cacheHitPercent = cacheHitPercent(usage?.cacheReadTokens, usage?.uncachedInputTokens),
        )
    }

    private fun status(
        row: SessionRow?,
        hasPendingInteraction: Boolean,
        phase: Phase,
        reconnecting: Boolean,
        offline: Boolean,
    ): SessionInfoStatus = when {
        reconnecting -> SessionInfoStatus.RECONNECTING
        offline -> SessionInfoStatus.OFFLINE
        phase != Phase.READY -> SessionInfoStatus.UNKNOWN
        hasPendingInteraction -> SessionInfoStatus.WAITING
        row?.running == true -> SessionInfoStatus.RUNNING
        row != null -> SessionInfoStatus.READY
        else -> SessionInfoStatus.UNKNOWN
    }

    private fun samePath(left: String?, right: String?): Boolean {
        if (left.isNullOrBlank() || right.isNullOrBlank()) return false
        return left.trimEnd('/', '\\').equals(right.trimEnd('/', '\\'), ignoreCase = true)
    }
}

private fun ContextBreakdown.knownSum(): Long? = safeAdd(systemTokens, toolsTokens, messageTokens)

private fun TokenUsage.totalOrNull(): Long? =
    safeAdd(uncachedInputTokens, outputTokens, cacheReadTokens, cacheWriteTokens)

private fun safeAdd(vararg values: Long): Long? {
    var total = 0L
    for (value in values) {
        if (value < 0) return null
        total = runCatching { Math.addExact(total, value) }.getOrNull() ?: return null
    }
    return total
}

private fun defaultDeviceName(): String? {
    val manufacturer = (android.os.Build.MANUFACTURER ?: "").trim()
    val model = (android.os.Build.MODEL ?: "").trim()
    return listOf(manufacturer, model).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { null }
}

@Composable
internal fun SessionInfoPane(
    state: UiState,
    modifier: Modifier = Modifier,
    hostName: String? = state.host?.displayName ?: state.welcome?.hostName,
    deviceName: String? = null,
    provenance: DelegationProvenance? = state.provenance,
    onCopyText: ((String) -> Unit)? = null,
) {
    val resolvedDevice = deviceName?.trim()?.takeIf { it.isNotEmpty() }
        ?: remember { defaultDeviceName() }
    val snapshot = SessionInfoProjection.build(
        hostId = state.host?.hostId,
        sessionId = state.selectedSessionId,
        sessions = state.sessions,
        titles = state.titles,
        workspaces = state.workspaces,
        groups = state.groups,
        stats = state.stats,
        modelChoice = state.selectedSessionId?.let { state.modelChoice[it] },
        modelCatalog = state.modelCatalog,
        agentCatalog = state.agentCatalog,
        hasPendingInteraction = state.pending?.isEmpty == false,
        phase = state.phase,
        reconnecting = state.reconnecting,
        offline = state.offlineBrowser,
        hostName = hostName,
        deviceName = resolvedDevice,
        provenance = provenance,
    )
    val clipboard = LocalClipboardManager.current
    val copy: (String) -> Unit = { value ->
        if (value.isNotBlank()) {
            clipboard.setText(AnnotatedString(value))
            onCopyText?.invoke(value)
        }
    }
    val key = (snapshot.hostId ?: "") + "\u0000" + (snapshot.sessionId ?: "")
    var environmentExpanded by rememberSaveable(key) { mutableStateOf(true) }
    var contextExpanded by rememberSaveable(key) { mutableStateOf(true) }
    var usageExpanded by rememberSaveable(key) { mutableStateOf(true) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("session.info.page"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (!snapshot.hasSession) {
            Text(
                text = stringResource(R.string.session_info_no_session),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md)
                    .padding(16.dp),
            )
            return@Column
        }

        val provenanceLine = delegationLine(snapshot.provenance)

        InfoCard(
            title = stringResource(R.string.session_info_environment),
            expanded = environmentExpanded,
            onToggle = { environmentExpanded = !environmentExpanded },
        ) {
            InfoValue(stringResource(R.string.session_info_workspace), snapshot.workspace)
            InfoValue(
                stringResource(R.string.session_info_directory),
                snapshot.directory,
                monospace = true,
                onClick = snapshot.directory?.let { directory -> { copy(directory) } },
                onClickLabel = stringResource(R.string.session_info_copy_directory),
                tag = "session.info.copy.directory",
            )
            InfoValue(stringResource(R.string.session_info_host), snapshot.hostName)
            InfoValue(stringResource(R.string.session_info_device), snapshot.deviceName)
            if (provenanceLine != null) {
                InfoValue(
                    stringResource(R.string.session_info_provenance),
                    provenanceLine,
                    tag = "session.info.provenance",
                )
            }
            InfoValue(stringResource(R.string.session_info_title), snapshot.title)
            InfoValue(stringResource(R.string.model), snapshot.model)
            InfoValue(stringResource(R.string.session_info_agent), snapshot.agent)
            InfoValue(
                stringResource(R.string.session_info_status),
                stringResource(snapshot.status.labelRes()),
                tint = snapshot.status.tint(),
            )
            InfoValue(
                stringResource(R.string.session_info_session_id),
                snapshot.sessionId,
                monospace = true,
                onClick = snapshot.sessionId?.let { id -> { copy(id) } },
                onClickLabel = stringResource(R.string.session_info_copy_session_id),
                tag = "session.info.copy.sessionId",
            )
        }

        val risk = snapshot.risk
        val riskTint = when (risk) {
            ContextRisk.NORMAL -> MaterialTheme.colorScheme.onSurface
            ContextRisk.ELEVATED -> MizarColors.Waiting
            ContextRisk.HIGH -> MizarColors.Failure.copy(alpha = 0.88f)
        }

        InfoCard(
            title = stringResource(R.string.session_info_context),
            expanded = contextExpanded,
            onToggle = { contextExpanded = !contextExpanded },
        ) {
            InfoValue(
                stringResource(R.string.session_info_context_used),
                snapshot.contextPercent?.let { "$it%" }
                    ?: snapshot.contextUsed?.let(Format::count),
                prominent = true,
                tint = riskTint,
            )
            InfoValue(stringResource(R.string.session_info_context_window), snapshot.contextWindow?.let(Format::count))
            if (risk != ContextRisk.NORMAL && snapshot.contextPercent != null) {
                val percent = snapshot.contextPercent
                Text(
                    text = stringResource(
                        if (risk == ContextRisk.HIGH) R.string.session_info_context_critical
                        else R.string.session_info_context_high,
                        percent,
                    ),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = riskTint,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(riskTint.copy(alpha = 0.10f), Corner.sm)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("session.info.context.warning"),
                )
            }
            ContextBar(snapshot, riskTint.takeIf { risk != ContextRisk.NORMAL })
            InfoValue(stringResource(R.string.system), snapshot.systemTokens?.let(Format::count))
            InfoValue(stringResource(R.string.tools), snapshot.toolsTokens?.let(Format::count))
            InfoValue(stringResource(R.string.messages), snapshot.messageTokens?.let(Format::count))
            InfoValue(stringResource(R.string.session_info_uncategorized), snapshot.uncategorizedTokens?.let(Format::count))
            InfoValue(stringResource(R.string.session_info_remaining), snapshot.remainingTokens?.let(Format::count))
        }

        InfoCard(
            title = stringResource(R.string.session_info_usage),
            expanded = usageExpanded,
            onToggle = { usageExpanded = !usageExpanded },
        ) {
            snapshot.cacheHitPercent?.let { hit ->
                Text(
                    text = stringResource(R.string.session_info_cache_hit, hit),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("session.info.cacheHit"),
                )
            }
            InfoValue(stringResource(R.string.session_info_input), snapshot.inputTokens?.let(Format::count))
            InfoValue(stringResource(R.string.session_info_output), snapshot.outputTokens?.let(Format::count))
            InfoValue(stringResource(R.string.session_info_cache_read), snapshot.cacheReadTokens?.let(Format::count))
            InfoValue(stringResource(R.string.session_info_cache_write), snapshot.cacheWriteTokens?.let(Format::count))
            InfoValue(stringResource(R.string.session_info_total), snapshot.totalTokens?.let(Format::count), prominent = true)
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    val state = stringResource(if (expanded) R.string.session_info_expanded else R.string.session_info_collapsed)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .semantics {
                    role = Role.Button
                    stateDescription = state
                }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun InfoValue(
    label: String,
    value: String?,
    monospace: Boolean = false,
    prominent: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    tag: String? = null,
) {
    val shown = value?.takeIf { it.isNotBlank() } ?: stringResource(R.string.session_info_unknown)
    val interactive = onClick != null && !value.isNullOrBlank()
    var rowModifier = Modifier
        .fillMaxWidth()
        .then(if (tag != null) Modifier.testTag(tag) else Modifier)
    if (interactive) {
        rowModifier = rowModifier.clickable(
            onClickLabel = onClickLabel,
            role = Role.Button,
            onClick = { onClick?.invoke() },
        )
    }
    Row(modifier = rowModifier, verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(Space.sm))
        Text(
            shown,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
                fontWeight = if (prominent) FontWeight.SemiBold else FontWeight.Normal,
                fontFeatureSettings = "tnum",
            ),
            color = tint,
            maxLines = if (monospace) 3 else 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.35f),
        )
    }
}

@Composable
private fun ContextBar(snapshot: SessionInfoSnapshot, riskTint: Color?) {
    val window = snapshot.contextWindow
    if (window == null || window <= 0 || snapshot.contextUsed == null) {
        Text(
            stringResource(R.string.session_info_context_unknown),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val used = snapshot.contextUsed.coerceIn(0L, window)
    val total = used.toFloat() / window.toFloat()
    val pieces = listOf(
        snapshot.systemTokens,
        snapshot.toolsTokens,
        snapshot.messageTokens,
        snapshot.uncategorizedTokens,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .semantics {
                contentDescription = "$used / $window"
            },
    ) {
        val colors = listOf(
            MaterialTheme.colorScheme.primary,
            MizarColors.Running,
            riskTint ?: MizarColors.Busy,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (pieces.all { it != null }) {
            pieces.forEachIndexed { index, value ->
                val fraction = (value!!.toDouble() / window.toDouble()).toFloat().coerceAtLeast(0f)
                if (fraction > 0f) {
                    Box(
                        Modifier
                            .weight(fraction)
                            .fillMaxSize()
                            .background(colors[index]),
                    )
                }
            }
        } else if (total > 0f) {
            Box(
                Modifier
                    .weight(total)
                    .fillMaxSize()
                    .background(riskTint ?: MaterialTheme.colorScheme.primary),
            )
            if (total < 1f) Spacer(Modifier.weight(1f - total))
        }
    }
}

private fun SessionInfoStatus.labelRes(): Int = when (this) {
    SessionInfoStatus.READY -> R.string.status_idle
    SessionInfoStatus.RUNNING -> R.string.status_thinking
    SessionInfoStatus.WAITING -> R.string.status_waiting
    SessionInfoStatus.RECONNECTING -> R.string.session_info_reconnecting
    SessionInfoStatus.OFFLINE -> R.string.offline_banner
    SessionInfoStatus.UNKNOWN -> R.string.session_info_unknown
}

@Composable
private fun SessionInfoStatus.tint(): Color = when (this) {
    SessionInfoStatus.RUNNING -> MizarColors.Busy
    SessionInfoStatus.WAITING -> MizarColors.Warning
    SessionInfoStatus.RECONNECTING, SessionInfoStatus.OFFLINE -> MizarColors.Failure
    SessionInfoStatus.READY, SessionInfoStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurface
}
