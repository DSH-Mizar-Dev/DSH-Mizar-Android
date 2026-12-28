package me.shirazu.dshmizar.ui.conversation

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.Format
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.pressable
import me.shirazu.dshmizar.ui.design.shapedClickable
import me.shirazu.mizar.kit.DelegationTarget
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.RemoteDelegationEndpoint
import me.shirazu.mizar.kit.RemoteDelegationPortal
import me.shirazu.mizar.kit.SessionGrouping
import me.shirazu.mizar.kit.SessionRow

/** Counts for the dock capsule and the card header. */
internal data class SubagentSummary(
    /** Local sub-agent rows not already represented by a Remote delegation row. */
    val localCount: Int,
    /** Deduplicated outbound Remote delegations. */
    val remoteCount: Int,
    /** Rows known to be running, including a local row matched by a Remote target. */
    val runningCount: Int,
) {
    val totalCount: Int get() = localCount + remoteCount
}

internal data class SubagentLocalItem(
    val row: SessionRow,
    val title: String,
    val running: Boolean,
)

internal data class SubagentRemoteItem(
    val target: DelegationTarget,
    val endpoint: RemoteDelegationEndpoint,
    val title: String,
    val hostName: String,
    val engineTitle: String,
    val routeTitle: String,
    /** Known only when the target matches a local sub-agent row. */
    val running: Boolean?,
)

internal data class SubagentCardItems(
    val local: List<SubagentLocalItem>,
    val remote: List<SubagentRemoteItem>,
) {
    val isEmpty: Boolean get() = local.isEmpty() && remote.isEmpty()
}

internal object SubagentsProjection {

    /**
     * Outbound Remote delegations carried by a narrative's actions, including
     * actions nested inside groups, in reading order and deduplicated by target
     * session (falling back to the delegation id).
     */
    fun collectRemoteDelegations(actions: List<NarrativeAction>): List<DelegationTarget> {
        val collected = mutableListOf<DelegationTarget>()
        fun visit(action: NarrativeAction) {
            action.delegation?.let { collected += it }
            action.children.forEach(::visit)
        }
        actions.forEach(::visit)
        return distinctRemote(collected)
    }

    fun collectRemoteDelegations(narrative: NarrativeState?): List<DelegationTarget> {
        if (narrative == null) return emptyList()
        return collectRemoteDelegations(
            narrative.orderedSegments.flatMap { segment -> segment.items },
        )
    }

    fun distinctRemote(targets: List<DelegationTarget>): List<DelegationTarget> {
        val seen = HashSet<String>()
        val out = ArrayList<DelegationTarget>()
        for (target in targets) {
            val key = target.targetSessionId.trim().ifEmpty { target.delegationId }
            if (seen.add(key)) out += target
        }
        return out
    }

    /**
     * Local sub-agents first (running first, then newest update), then outbound
     * Remote delegations. A local row matching a Remote target's session is folded
     * into that Remote row so it is listed once and keeps its jump arrow.
     */
    fun rows(
        localSubagents: List<SessionRow>,
        remoteDelegations: List<DelegationTarget>,
        titles: Map<String, String> = emptyMap(),
        languageTag: String? = null,
    ): SubagentCardItems {
        val locals = localSubagents.filter { it.isSubagent }
        val localById = locals.associateBy { it.sessionId }
        val remoteItems = distinctRemote(remoteDelegations).map { target ->
            val matched = localById[target.targetSessionId]
            val engine = RemoteDelegationPortal.engineTitle(target.targetEngine)
            val title = titles[target.targetSessionId]?.trim()?.takeIf { it.isNotEmpty() }
                ?: matched?.let { SessionGrouping.sessionTitle(it, titles) }
                ?: "$engine · ${target.targetSessionId.take(8)}"
            SubagentRemoteItem(
                target = target,
                endpoint = RemoteDelegationPortal.endpoint(target),
                title = title,
                hostName = target.targetHostName.trim().ifEmpty { target.targetHostId?.trim().orEmpty() },
                engineTitle = engine,
                routeTitle = RemoteDelegationPortal.routeTitle(target.route, languageTag),
                running = matched?.running,
            )
        }
        val remoteSessionIds = remoteItems.mapTo(HashSet()) { it.target.targetSessionId }
        val localItems = locals
            .filter { it.sessionId !in remoteSessionIds }
            .sortedWith(
                compareByDescending<SessionRow> { it.running }
                    .thenByDescending { it.updatedMillis }
                    .thenBy { it.sessionId },
            )
            .map { row ->
                SubagentLocalItem(
                    row = row,
                    title = SessionGrouping.sessionTitle(row, titles),
                    running = row.running,
                )
            }
        return SubagentCardItems(local = localItems, remote = remoteItems)
    }

    fun summary(
        localSubagents: List<SessionRow>,
        remoteDelegations: List<DelegationTarget>,
    ): SubagentSummary {
        val locals = localSubagents.filter { it.isSubagent }
        val localById = locals.associateBy { it.sessionId }
        val remotes = distinctRemote(remoteDelegations)
        val remoteIds = remotes.mapTo(HashSet()) { it.targetSessionId }
        val localOnly = locals.filter { it.sessionId !in remoteIds }
        val running = localOnly.count { it.running } +
            remotes.count { localById[it.targetSessionId]?.running == true }
        return SubagentSummary(
            localCount = localOnly.size,
            remoteCount = remotes.size,
            runningCount = running,
        )
    }
}

/**
 * Subagents in the open session: local child rows and outbound Remote delegations.
 *
 * Local rows are read-only; a Remote row's trailing arrow calls
 * [onOpenDelegation] with the endpoint MizarKit derived, leaving the actual hop
 * to the owner (`RemoteDelegationPortal.decide`).
 */
@Composable
internal fun SubagentsCard(
    localSubagents: List<SessionRow>,
    remoteDelegations: List<DelegationTarget>,
    titles: Map<String, String> = emptyMap(),
    onOpenDelegation: (RemoteDelegationEndpoint) -> Unit = {},
    onCollapse: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val languageTag = LocalConfiguration.current.locales[0].toLanguageTag()
    val items = remember(localSubagents, remoteDelegations, titles, languageTag) {
        SubagentsProjection.rows(localSubagents, remoteDelegations, titles, languageTag)
    }
    if (items.isEmpty) return
    val runningCount = items.local.count { it.running } + items.remote.count { it.running == true }
    val maxListHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.30f).coerceIn(140.dp, 260.dp)
    val remoteSection = stringResource(R.string.status_subagents_remote)

    StatusCardSurface(modifier = modifier) {
        StatusCardHeader(
            title = stringResource(R.string.subagents),
            onCollapse = onCollapse,
        ) {
            Row(
                modifier = Modifier.padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(
                        R.string.status_subagents_counts,
                        items.local.size,
                        items.remote.size,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (runningCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.status_subagents_running, runningCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MizarColors.Running,
                    )
                }
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = maxListHeight),
            contentPadding = PaddingValues(bottom = 6.dp),
        ) {
            items(items.local) { item ->
                LocalSubagentRow(item)
            }
            items(items.remote) { item ->
                RemoteSubagentRow(
                    item = item,
                    remoteTag = remoteSection,
                    onOpen = { onOpenDelegation(item.endpoint) },
                )
            }
        }
    }
}

@Composable
private fun LocalSubagentRow(item: SubagentLocalItem) {
    val tint = if (item.running) MizarColors.Running else MaterialTheme.colorScheme.outline
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(tint, CircleShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(
                    if (item.running) R.string.subagent_running else R.string.subagent_finished,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (item.running) MizarColors.Running
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            Format.relativeTime(item.row.updatedMillis),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RemoteSubagentRow(
    item: SubagentRemoteItem,
    remoteTag: String,
    onOpen: () -> Unit,
) {
    val openLabel = stringResource(R.string.status_subagents_open_remote)
    val subtitle = buildList {
        item.hostName.takeIf { it.isNotBlank() }?.let(::add)
        item.engineTitle.takeIf { it.isNotBlank() }?.let(::add)
        item.routeTitle.takeIf { it.isNotBlank() }?.let(::add)
    }.joinToString(" · ")
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.SwapHoriz,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    remoteTag,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.target.archived) {
                Text(
                    stringResource(R.string.status_subagents_archived),
                    style = MaterialTheme.typography.labelSmall,
                    color = MizarColors.Waiting,
                )
            }
            item.running?.let { running ->
                Text(
                    stringResource(
                        if (running) R.string.subagent_running else R.string.subagent_finished,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (running) MizarColors.Running
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .pressable(scale = 0.9f)
                .shapedClickable(CircleShape, role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = "$openLabel · ${item.title}" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.NorthEast,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
