package me.shirazu.dshmizar.ui.conversation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.design.pressable
import me.shirazu.dshmizar.ui.design.shapedClickable
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.RemoteDelegationPortal

/** The three shapes a delegated session's provenance capsule can take. */
internal enum class RemoteDelegationPresentation {
    /** Collapsed: a small round bead in the status row. */
    ORB,

    /** The default peek: one-line provenance with a separate return arrow. */
    PEEK,

    /** The full detail card with the task preview and caller fields. */
    DETAIL,
}

/** How the dock state maps onto the Remote delegation component. */
internal fun remoteDelegationPresentation(
    state: SessionStatusDockState,
    provenance: DelegationProvenance?,
): RemoteDelegationPresentation? {
    if (provenance == null) return null
    return when {
        state.expandedKind == SessionStatusCardKind.REMOTE_DELEGATION ->
            RemoteDelegationPresentation.DETAIL

        state.peekedKind == SessionStatusCardKind.REMOTE_DELEGATION ->
            RemoteDelegationPresentation.PEEK

        else -> RemoteDelegationPresentation.ORB
    }
}

/** The strings the Remote delegation card draws, resolved for one language. */
internal data class RemoteDelegationText(
    val peekLine: String,
    val routeTitle: String,
    val hostName: String,
    val engineTitle: String,
    val callerTitle: String,
    val callerSessionId: String,
    val taskPreview: String?,
)

internal object RemoteDelegationProjection {

    /**
     * Pick the copy once so the peek capsule, orb description and detail card agree.
     * The peek wording comes from MizarKit's [RemoteDelegationPortal.peekLine]; the
     * fields fall back to harmless stand-ins when the host omitted them.
     */
    fun text(provenance: DelegationProvenance, languageTag: String? = null): RemoteDelegationText {
        val engine = RemoteDelegationPortal.engineTitle(provenance.callerEngine)
        val hostName = provenance.callerHostName.trim()
            .ifEmpty { provenance.callerHostId.trim() }
            .ifEmpty { engine }
        val callerTitle = provenance.callerTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: provenance.callerSessionId.trim().take(8)
        return RemoteDelegationText(
            peekLine = RemoteDelegationPortal.peekLine(provenance, languageTag),
            routeTitle = RemoteDelegationPortal.routeTitle(provenance.route, languageTag),
            hostName = hostName,
            engineTitle = engine,
            callerTitle = callerTitle,
            callerSessionId = provenance.callerSessionId,
            taskPreview = provenance.promptPreview?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

/**
 * Pure presentation of a delegated session's [DelegationProvenance].
 *
 * The caller passes the current [RemoteDelegationPresentation] (derived from the
 * dock reducer through [remoteDelegationPresentation]) and the callbacks. Routing
 * belongs to the owner: the return arrow and the detail card's primary button both
 * call [onReturn], and the owner decides where the hop lands with
 * [RemoteDelegationPortal.decide].
 */
@Composable
internal fun RemoteDelegationCard(
    provenance: DelegationProvenance,
    presentation: RemoteDelegationPresentation = RemoteDelegationPresentation.PEEK,
    onOrbClick: () -> Unit = {},
    onPeekClick: () -> Unit = {},
    onReturn: () -> Unit = {},
    onCollapse: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val languageTag = LocalConfiguration.current.locales[0].toLanguageTag()
    val text = remember(provenance, languageTag) {
        RemoteDelegationProjection.text(provenance, languageTag)
    }
    when (presentation) {
        RemoteDelegationPresentation.ORB -> RemoteOrb(text, onOrbClick, modifier)
        RemoteDelegationPresentation.PEEK -> RemotePeek(text, onPeekClick, onReturn, modifier)
        RemoteDelegationPresentation.DETAIL -> RemoteDetail(text, onReturn, onCollapse, modifier)
    }
}

@Composable
private fun RemoteOrb(
    text: RemoteDelegationText,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.status_remote_title) + " · " + text.peekLine
    Box(
        modifier = modifier
            .size(36.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .pressable(scale = 0.94f)
            .shapedClickable(CircleShape, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.SwapHoriz,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(17.dp),
        )
    }
}

@Composable
private fun RemotePeek(
    text: RemoteDelegationText,
    onClick: () -> Unit,
    onReturn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val returnLabel = stringResource(R.string.status_remote_return)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier.height(36.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .height(36.dp)
                    .pressable(scale = 0.98f)
                    .shapedClickable(CircleShape, role = Role.Button, onClick = onClick)
                    .semantics { contentDescription = text.peekLine }
                    .padding(start = 12.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.SwapHoriz,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text.peekLine,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
            }
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(36.dp)
                    .pressable(scale = 0.9f)
                    .shapedClickable(CircleShape, role = Role.Button, onClick = onReturn)
                    .semantics { contentDescription = returnLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RemoteDetail(
    text: RemoteDelegationText,
    onReturn: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    StatusCardSurface(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.status_remote_title).uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text.routeTitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text.peekLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onCollapse, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Default.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.status_collapse),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.status_remote_task),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text.taskPreview ?: stringResource(R.string.status_remote_no_preview),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Column(
                modifier = Modifier.padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RemoteDetailRow(stringResource(R.string.status_remote_caller_host), text.hostName)
                RemoteDetailRow(stringResource(R.string.status_remote_engine), text.engineTitle)
                RemoteDetailRow(stringResource(R.string.status_remote_session), text.callerTitle)
            }
            Button(
                onClick = onReturn,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.status_remote_go))
            }
        }
    }
}

@Composable
private fun RemoteDetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(84.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}
