package me.shirazu.dshmizar.ui.conversation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.MizarColors
import me.shirazu.dshmizar.ui.design.Corner
import me.shirazu.dshmizar.ui.design.pressable
import me.shirazu.dshmizar.ui.design.shapedClickable
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.DelegationTarget
import me.shirazu.mizar.kit.RemoteDelegationEndpoint
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionGoal
import me.shirazu.mizar.kit.SessionGoalPhase
import me.shirazu.mizar.kit.SessionGoalPlanFrame
import me.shirazu.mizar.kit.SessionPlan
import me.shirazu.mizar.kit.SessionPlanStep
import me.shirazu.mizar.kit.SessionPlanStepStatus
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.WorkspaceGitStatus

/**
 * The Material top status surface for an open conversation.
 *
 * One horizontally scrollable capsule row holds the session's live state:
 * Interactions, Goal, Plan, Git, Subagents, Background tasks and Remote
 * delegation. At most one card is open at a time. The state is a small pure
 * reducer so the single-active rule, dismissal and session-switch reset can be
 * tested without Compose.
 *
 * What the owner wires:
 *  - `SessionChanged(sessionId, provenance)` when the selected session changes
 *    (it resets the previous card and auto-peeks a provenance session once);
 *  - `ScrollingStarted` / `DismissOutside` / `KeyboardShown` from the screen's
 *    scroll, outside-tap and focus signals;
 *  - data for the Git card and callbacks for loading files and hops. This
 *    component never fetches and never decides a Remote hop.
 */

internal enum class SessionStatusCardKind {
    INTERACTIONS,
    GOAL,
    PLAN,
    GIT,
    SUBAGENTS,
    BACKGROUND_TASKS,
    REMOTE_DELEGATION,
}

internal sealed interface SessionStatusPresentation {
    data object Collapsed : SessionStatusPresentation
    data class Peek(val kind: SessionStatusCardKind) : SessionStatusPresentation
    data class Expanded(val kind: SessionStatusCardKind) : SessionStatusPresentation
}

internal data class SessionStatusDockState(
    val sessionId: String? = null,
    val presentation: SessionStatusPresentation = SessionStatusPresentation.Collapsed,
    /** The provenance id already auto-peeked for this session, so collapsing is not undone. */
    val autoPeekedDelegationId: String? = null,
) {
    val activeKind: SessionStatusCardKind?
        get() = when (val current = presentation) {
            is SessionStatusPresentation.Peek -> current.kind
            is SessionStatusPresentation.Expanded -> current.kind
            SessionStatusPresentation.Collapsed -> null
        }

    val peekedKind: SessionStatusCardKind?
        get() = (presentation as? SessionStatusPresentation.Peek)?.kind

    val expandedKind: SessionStatusCardKind?
        get() = (presentation as? SessionStatusPresentation.Expanded)?.kind

    val isActive: Boolean
        get() = presentation != SessionStatusPresentation.Collapsed
}

internal sealed interface SessionStatusDockAction {
    /**
     * The open session changed. Resets any open card; a session with provenance
     * auto-peeks the Remote cap once per delegation id.
     */
    data class SessionChanged(
        val sessionId: String?,
        val provenance: DelegationProvenance? = null,
    ) : SessionStatusDockAction

    /**
     * Tapping one capsule. Normal capsules toggle their card; the Remote capsule
     * walks orb -> peek -> detail -> collapsed so the peek keeps its return arrow.
     */
    data class TapCapsule(val kind: SessionStatusCardKind) : SessionStatusDockAction

    /** Open one card directly, closing whatever was open. */
    data class Expand(val kind: SessionStatusCardKind) : SessionStatusDockAction

    /** Put one item into its peek state (used for the Remote capsule). */
    data class Peek(val kind: SessionStatusCardKind) : SessionStatusDockAction

    data object Collapse : SessionStatusDockAction
    data object DismissOutside : SessionStatusDockAction
    data object ScrollingStarted : SessionStatusDockAction
    data object KeyboardShown : SessionStatusDockAction
}

internal object SessionStatusDockReducer {

    fun reduce(
        state: SessionStatusDockState,
        action: SessionStatusDockAction,
    ): SessionStatusDockState = when (action) {
        is SessionStatusDockAction.SessionChanged ->
            onSessionChanged(state, action.sessionId, action.provenance)

        is SessionStatusDockAction.TapCapsule -> onTap(state, action.kind)
        is SessionStatusDockAction.Expand ->
            state.copy(presentation = SessionStatusPresentation.Expanded(action.kind))

        is SessionStatusDockAction.Peek ->
            state.copy(presentation = SessionStatusPresentation.Peek(action.kind))

        SessionStatusDockAction.Collapse,
        SessionStatusDockAction.DismissOutside,
        SessionStatusDockAction.ScrollingStarted,
        SessionStatusDockAction.KeyboardShown,
        -> if (state.presentation == SessionStatusPresentation.Collapsed) {
            state
        } else {
            state.copy(presentation = SessionStatusPresentation.Collapsed)
        }
    }

    private fun onTap(state: SessionStatusDockState, kind: SessionStatusCardKind): SessionStatusDockState {
        val current = state.presentation
        val next: SessionStatusPresentation = if (kind == SessionStatusCardKind.REMOTE_DELEGATION) {
            when (current) {
                SessionStatusPresentation.Collapsed -> SessionStatusPresentation.Peek(kind)
                is SessionStatusPresentation.Peek ->
                    if (current.kind == kind) SessionStatusPresentation.Expanded(kind)
                    else SessionStatusPresentation.Peek(kind)

                is SessionStatusPresentation.Expanded ->
                    if (current.kind == kind) SessionStatusPresentation.Collapsed
                    else SessionStatusPresentation.Peek(kind)
            }
        } else {
            when {
                current is SessionStatusPresentation.Expanded && current.kind == kind ->
                    SessionStatusPresentation.Collapsed

                current is SessionStatusPresentation.Peek && current.kind == kind ->
                    SessionStatusPresentation.Expanded(kind)

                else -> SessionStatusPresentation.Expanded(kind)
            }
        }
        return state.copy(presentation = next)
    }

    private fun onSessionChanged(
        state: SessionStatusDockState,
        sessionId: String?,
        provenance: DelegationProvenance?,
    ): SessionStatusDockState {
        if (sessionId == null) return SessionStatusDockState()
        val delegationId = provenance?.delegationId?.trim()?.takeIf { it.isNotEmpty() }
        if (state.sessionId != sessionId) {
            val fresh = SessionStatusDockState(sessionId = sessionId)
            return if (delegationId != null) {
                fresh.copy(
                    presentation = SessionStatusPresentation.Peek(
                        SessionStatusCardKind.REMOTE_DELEGATION,
                    ),
                    autoPeekedDelegationId = delegationId,
                )
            } else {
                fresh
            }
        }
        // Same session: only a new provenance id auto-peeks; collapsing stays collapsed.
        if (delegationId != null && delegationId != state.autoPeekedDelegationId) {
            return state.copy(
                presentation = SessionStatusPresentation.Peek(
                    SessionStatusCardKind.REMOTE_DELEGATION,
                ),
                autoPeekedDelegationId = delegationId,
            )
        }
        return state
    }
}

/** Pending approvals and questions, reduced by the owner from `PendingInteractions`. */
internal data class SessionStatusInteractions(
    val approvals: Int = 0,
    val questions: Int = 0,
) {
    val total: Int get() = approvals.coerceAtLeast(0) + questions.coerceAtLeast(0)
    val isEmpty: Boolean get() = total == 0
}

internal object SessionStatusProjection {

    /** Which capsules are shown, in their stable left-to-right order. */
    fun visibleKinds(
        interactions: SessionStatusInteractions,
        goalPlan: SessionGoalPlanFrame?,
        git: GitCapsuleSummary?,
        localSubagents: List<SessionRow>,
        remoteDelegations: List<DelegationTarget>,
        backgroundTasks: List<SessionBackgroundTask>,
        provenance: DelegationProvenance?,
    ): List<SessionStatusCardKind> {
        val kinds = ArrayList<SessionStatusCardKind>(7)
        if (!interactions.isEmpty) kinds += SessionStatusCardKind.INTERACTIONS
        if (goalPlan?.goal != null) kinds += SessionStatusCardKind.GOAL
        val planSteps = goalPlan?.plan?.steps
        if (!planSteps.isNullOrEmpty()) kinds += SessionStatusCardKind.PLAN
        if (git != null) kinds += SessionStatusCardKind.GIT
        if (localSubagents.any { it.isSubagent } || remoteDelegations.isNotEmpty()) {
            kinds += SessionStatusCardKind.SUBAGENTS
        }
        if (backgroundTasks.isNotEmpty()) kinds += SessionStatusCardKind.BACKGROUND_TASKS
        if (provenance != null) kinds += SessionStatusCardKind.REMOTE_DELEGATION
        return kinds
    }
}

/**
 * The status surface: capsule row plus at most one expanded card.
 *
 * The card lives in the layout flow (not an overlay), so it never covers the
 * composer; each card also caps its own body height. Nothing in this component
 * ticks except the background-task card's elapsed time while a task is running.
 */
@Composable
internal fun SessionStatusSurface(
    dock: SessionStatusDockState,
    onDockAction: (SessionStatusDockAction) -> Unit,
    modifier: Modifier = Modifier,
    interactions: SessionStatusInteractions = SessionStatusInteractions(),
    goalPlan: SessionGoalPlanFrame? = null,
    workspaceGit: WorkspaceGitStatus? = null,
    gitCard: WorkspaceGitCardState = WorkspaceGitCardState(),
    localSubagents: List<SessionRow> = emptyList(),
    remoteDelegations: List<DelegationTarget> = emptyList(),
    subagentTitles: Map<String, String> = emptyMap(),
    backgroundTasks: List<SessionBackgroundTask> = emptyList(),
    provenance: DelegationProvenance? = null,
    onLoadGitDiff: (String) -> Unit = {},
    onRefreshGit: () -> Unit = {},
    onUpgradeGit: () -> Unit = {},
    onOpenDelegation: (RemoteDelegationEndpoint) -> Unit = {},
    onReturnFromDelegation: () -> Unit = {},
) {
    val gitCapsule = remember(workspaceGit, gitCard.detail) {
        GitDetailProjection.capsule(workspaceGit, gitCard.detail)
    }
    val visibleKinds = remember(
        interactions,
        goalPlan,
        gitCapsule,
        localSubagents,
        remoteDelegations,
        backgroundTasks,
        provenance,
    ) {
        SessionStatusProjection.visibleKinds(
            interactions = interactions,
            goalPlan = goalPlan,
            git = gitCapsule,
            localSubagents = localSubagents,
            remoteDelegations = remoteDelegations,
            backgroundTasks = backgroundTasks,
            provenance = provenance,
        )
    }
    val backgroundSummary = remember(backgroundTasks) {
        BackgroundTasksProjection.summary(backgroundTasks)
    }
    val subagentSummary = remember(localSubagents, remoteDelegations) {
        SubagentsProjection.summary(localSubagents, remoteDelegations)
    }
    val activeKind = dock.activeKind
    val expandedKind = dock.expandedKind?.takeIf { it in visibleKinds }

    LaunchedEffect(visibleKinds, dock.expandedKind) {
        val expanded = dock.expandedKind
        if (expanded != null && expanded !in visibleKinds) {
            onDockAction(SessionStatusDockAction.Collapse)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (visibleKinds.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                visibleKinds.forEach { kind ->
                    when (kind) {
                        SessionStatusCardKind.INTERACTIONS -> {
                            val spoken = stringResource(
                                R.string.status_interactions_spoken,
                                interactions.approvals,
                                interactions.questions,
                            )
                            StatusCapsule(
                                icon = Icons.Default.PanTool,
                                label = "${stringResource(R.string.status_interactions)} ${interactions.total}",
                                selected = activeKind == kind,
                                onClick = {
                                    onDockAction(SessionStatusDockAction.TapCapsule(kind))
                                },
                                modifier = Modifier.semantics { contentDescription = spoken },
                                iconTint = MizarColors.Waiting,
                            )
                        }

                        SessionStatusCardKind.GOAL -> {
                            val goal = goalPlan?.goal
                            val phaseTint = goalPhaseColor(goal?.normalizedPhase ?: SessionGoalPhase.ACTIVE)
                            StatusCapsule(
                                icon = Icons.Default.Flag,
                                label = stringResource(R.string.host_goal),
                                selected = activeKind == kind,
                                onClick = {
                                    onDockAction(SessionStatusDockAction.TapCapsule(kind))
                                },
                                iconTint = phaseTint,
                            )
                        }

                        SessionStatusCardKind.PLAN -> {
                            val plan = goalPlan?.plan
                            val done = plan?.completedCount ?: 0
                            val total = plan?.steps?.size ?: 0
                            StatusCapsule(
                                icon = Icons.Default.Checklist,
                                label = "${stringResource(R.string.host_plan)} $done/$total",
                                selected = activeKind == kind,
                                onClick = {
                                    onDockAction(SessionStatusDockAction.TapCapsule(kind))
                                },
                                iconTint = if (plan?.hasStepInProgress == true) MizarColors.Running
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        SessionStatusCardKind.GIT -> {
                            val git = gitCapsule ?: return@forEach
                            val branchLabel = git.branch
                                ?: if (git.detached) stringResource(R.string.status_git_detached)
                                else stringResource(R.string.status_git_label)
                            val spoken = stringResource(
                                R.string.host_git_spoken,
                                git.files,
                                git.additions,
                                git.deletions,
                            )
                            StatusCapsule(
                                icon = Icons.Default.AccountTree,
                                label = branchLabel,
                                selected = activeKind == kind,
                                onClick = {
                                    onDockAction(SessionStatusDockAction.TapCapsule(kind))
                                },
                                modifier = Modifier.semantics { contentDescription = spoken },
                            ) {
                                if (git.dirty) {
                                    Spacer(Modifier.width(5.dp))
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .background(MizarColors.Waiting, CircleShape),
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "+${git.additions}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = diffAddedColor(),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "-${git.deletions}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = diffDeletedColor(),
                                )
                            }
                        }

                        SessionStatusCardKind.SUBAGENTS -> {
                            val label = if (subagentSummary.runningCount > 0) {
                                stringResource(
                                    R.string.status_subagents_capsule_running,
                                    subagentSummary.totalCount,
                                    subagentSummary.runningCount,
                                )
                            } else {
                                stringResource(
                                    R.string.status_subagents_capsule,
                                    subagentSummary.totalCount,
                                )
                            }
                            StatusCapsule(
                                icon = Icons.Default.Person,
                                label = label,
                                selected = activeKind == kind,
                                onClick = {
                                    onDockAction(SessionStatusDockAction.TapCapsule(kind))
                                },
                                iconTint = if (subagentSummary.runningCount > 0) MizarColors.Running
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        SessionStatusCardKind.BACKGROUND_TASKS -> {
                            val label = when {
                                backgroundSummary.running > 0 && backgroundSummary.finished > 0 ->
                                    stringResource(
                                        R.string.status_background_capsule_mixed,
                                        backgroundSummary.running,
                                        backgroundSummary.finished,
                                    )

                                backgroundSummary.running > 0 ->
                                    stringResource(
                                        R.string.status_background_capsule_running,
                                        backgroundSummary.running,
                                    )

                                else ->
                                    stringResource(
                                        R.string.status_background_capsule_finished,
                                        backgroundSummary.finished,
                                    )
                            }
                            StatusCapsule(
                                icon = Icons.Default.HourglassEmpty,
                                label = label,
                                selected = activeKind == kind,
                                onClick = {
                                    onDockAction(SessionStatusDockAction.TapCapsule(kind))
                                },
                                iconTint = if (backgroundSummary.running > 0) MizarColors.Running
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        SessionStatusCardKind.REMOTE_DELEGATION -> {
                            provenance?.let { provenanceValue ->
                                val presentation = remoteDelegationPresentation(dock, provenanceValue)
                                    ?: RemoteDelegationPresentation.ORB
                                val rowPresentation =
                                    if (presentation == RemoteDelegationPresentation.DETAIL) {
                                        RemoteDelegationPresentation.PEEK
                                    } else {
                                        presentation
                                    }
                                RemoteDelegationCard(
                                    provenance = provenanceValue,
                                    presentation = rowPresentation,
                                    onOrbClick = {
                                        onDockAction(
                                            SessionStatusDockAction.TapCapsule(
                                                SessionStatusCardKind.REMOTE_DELEGATION,
                                            ),
                                        )
                                    },
                                    onPeekClick = {
                                        onDockAction(
                                            SessionStatusDockAction.TapCapsule(
                                                SessionStatusCardKind.REMOTE_DELEGATION,
                                            ),
                                        )
                                    },
                                    onReturn = onReturnFromDelegation,
                                    onCollapse = {
                                        onDockAction(SessionStatusDockAction.Collapse)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (expandedKind != null) {
            val collapse = { onDockAction(SessionStatusDockAction.Collapse) }
            Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
                when (expandedKind) {
                    SessionStatusCardKind.INTERACTIONS -> InteractionsSummaryCard(
                        interactions = interactions,
                        onCollapse = collapse,
                    )

                    SessionStatusCardKind.GOAL -> goalPlan?.goal?.let { goal ->
                        GoalSummaryCard(
                            goal = goal,
                            onCollapse = collapse,
                        )
                    }

                    SessionStatusCardKind.PLAN -> goalPlan?.plan?.let { plan ->
                        PlanSummaryCard(
                            plan = plan,
                            onCollapse = collapse,
                        )
                    }

                    SessionStatusCardKind.GIT -> WorkspaceGitDetailCard(
                        detail = gitCard.detail,
                        diff = gitCard.diff,
                        unlocked = gitCard.unlocked,
                        loading = gitCard.loading,
                        error = gitCard.error,
                        diffLoading = gitCard.diffLoading,
                        diffError = gitCard.diffError,
                        onLoadDiff = onLoadGitDiff,
                        onRefresh = onRefreshGit,
                        onRetry = onRefreshGit,
                        onUpgrade = onUpgradeGit,
                        onCollapse = collapse,
                    )

                    SessionStatusCardKind.SUBAGENTS -> SubagentsCard(
                        localSubagents = localSubagents,
                        remoteDelegations = remoteDelegations,
                        titles = subagentTitles,
                        onOpenDelegation = onOpenDelegation,
                        onCollapse = collapse,
                    )

                    SessionStatusCardKind.BACKGROUND_TASKS -> BackgroundTasksCard(
                        tasks = backgroundTasks,
                        onCollapse = collapse,
                    )

                    SessionStatusCardKind.REMOTE_DELEGATION -> provenance?.let { provenanceValue ->
                        RemoteDelegationCard(
                            provenance = provenanceValue,
                            presentation = RemoteDelegationPresentation.DETAIL,
                            onReturn = onReturnFromDelegation,
                            onCollapse = collapse,
                        )
                    }
                }
            }
        }
    }
}

/** A Material card surface shared by the status cards. */
@Composable
internal fun StatusCardSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = Corner.md,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/** A card's uppercase title row with an optional collapse control. */
@Composable
internal fun StatusCardHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onCollapse: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing()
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
private fun StatusCapsule(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconTint: Color? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val shape = CircleShape
    val background = if (selected) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHigh
    val borderColor = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    else MaterialTheme.colorScheme.outlineVariant
    val contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .height(34.dp)
            .background(background, shape)
            .border(1.dp, borderColor, shape)
            .pressable(scale = 0.96f)
            .shapedClickable(shape, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = iconTint ?: contentColor,
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

@Composable
private fun InteractionsSummaryCard(
    interactions: SessionStatusInteractions,
    onCollapse: () -> Unit,
) {
    StatusCardSurface {
        StatusCardHeader(
            title = stringResource(R.string.status_interactions_title),
            onCollapse = onCollapse,
        )
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (interactions.approvals > 0) {
                StatusCountRow(
                    icon = Icons.Default.PanTool,
                    tint = MizarColors.Waiting,
                    text = stringResource(
                        R.string.status_interactions_approvals,
                        interactions.approvals,
                    ),
                )
            }
            if (interactions.questions > 0) {
                StatusCountRow(
                    icon = Icons.Default.QuestionAnswer,
                    tint = MizarColors.Question,
                    text = stringResource(
                        R.string.status_interactions_questions,
                        interactions.questions,
                    ),
                )
            }
            if (interactions.total == 0) {
                Text(
                    stringResource(R.string.status_interactions_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatusCountRow(
    icon: ImageVector,
    tint: Color,
    text: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun GoalSummaryCard(
    goal: SessionGoal,
    onCollapse: () -> Unit,
) {
    val phase = goal.normalizedPhase
    StatusCardSurface {
        StatusCardHeader(
            title = stringResource(R.string.host_goal),
            onCollapse = onCollapse,
        ) {
            Text(
                stringResource(goalPhaseLabelRes(phase)),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = goalPhaseColor(phase),
                modifier = Modifier.padding(end = 6.dp),
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                goal.objective.orEmpty().ifBlank { "—" },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val maxRounds = goal.maxGoalRounds
            if (maxRounds != null && maxRounds > 0) {
                Text(
                    stringResource(R.string.status_goal_rounds, goal.roundsStarted ?: 0, maxRounds),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            goal.blockedReason?.takeIf { it.isNotBlank() }?.let { reason ->
                Text(
                    reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MizarColors.Failure,
                )
            }
        }
    }
}

private fun goalPhaseLabelRes(phase: SessionGoalPhase): Int = when (phase) {
    SessionGoalPhase.ACTIVE -> R.string.host_goal_active
    SessionGoalPhase.PAUSED -> R.string.host_goal_paused
    SessionGoalPhase.BLOCKED -> R.string.host_goal_blocked
    SessionGoalPhase.COMPLETE -> R.string.host_goal_complete
}

@Composable
private fun goalPhaseColor(phase: SessionGoalPhase): Color = when (phase) {
    SessionGoalPhase.ACTIVE, SessionGoalPhase.COMPLETE -> MizarColors.Running
    SessionGoalPhase.PAUSED -> MaterialTheme.colorScheme.onSurfaceVariant
    SessionGoalPhase.BLOCKED -> MizarColors.Failure
}

@Composable
private fun PlanSummaryCard(
    plan: SessionPlan,
    onCollapse: () -> Unit,
) {
    val total = plan.steps.size
    val done = plan.completedCount
    val fraction = if (total > 0) done.toFloat() / total.toFloat() else 0f
    StatusCardSurface {
        StatusCardHeader(
            title = stringResource(R.string.host_plan),
            subtitle = stringResource(R.string.status_plan_progress, done, total),
            onCollapse = onCollapse,
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            ) {
                if (fraction > 0f) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .height(4.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 200.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            plan.steps.forEach { step ->
                PlanStepRow(step)
            }
        }
    }
}

@Composable
private fun PlanStepRow(step: SessionPlanStep) {
    val status = step.normalizedStatus
    val icon = when (status) {
        SessionPlanStepStatus.PENDING -> Icons.Default.RadioButtonUnchecked
        SessionPlanStepStatus.IN_PROGRESS -> Icons.Default.PlayCircle
        SessionPlanStepStatus.COMPLETED -> Icons.Default.CheckCircle
    }
    val tint = when (status) {
        SessionPlanStepStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
        SessionPlanStepStatus.IN_PROGRESS, SessionPlanStepStatus.COMPLETED -> MizarColors.Running
    }
    val label = stringResource(
        when (status) {
            SessionPlanStepStatus.PENDING -> R.string.host_plan_pending
            SessionPlanStepStatus.IN_PROGRESS -> R.string.host_plan_in_progress
            SessionPlanStepStatus.COMPLETED -> R.string.host_plan_completed
        },
    )
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            step.content.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = if (status == SessionPlanStepStatus.COMPLETED) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            modifier = Modifier.weight(1f),
        )
    }
}
