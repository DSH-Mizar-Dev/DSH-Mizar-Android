package me.shirazu.dshmizar.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.domain.InterfaceTourAnchor
import me.shirazu.dshmizar.domain.InterfaceTourBlocker
import me.shirazu.dshmizar.domain.InterfaceTourBounds
import me.shirazu.dshmizar.domain.InterfaceTourChapter
import me.shirazu.dshmizar.domain.InterfaceTourContext
import me.shirazu.dshmizar.domain.InterfaceTourCoordinator
import me.shirazu.dshmizar.domain.InterfaceTourStep
import me.shirazu.dshmizar.domain.interfaceTourMotion
import me.shirazu.dshmizar.ui.LocalMizarDark
import me.shirazu.dshmizar.ui.design.LocalReduceMotion
import me.shirazu.dshmizar.ui.design.Motion

/** The tour coordinator for the current composition, or null in previews/tests. */
val LocalInterfaceTourCoordinator = androidx.compose.runtime.compositionLocalOf<InterfaceTourCoordinator?> { null }

/** Where anchor layouts report their real on-screen rectangles. */
val LocalInterfaceTourAnchorRegistry = androidx.compose.runtime.compositionLocalOf<InterfaceTourAnchorRegistry?> { null }

/**
 * Measured anchor rectangles in root coordinates.
 *
 * Backed by snapshot state so the overlay follows drawer motion and layout
 * changes without polling or guessing fixed positions.
 */
class InterfaceTourAnchorRegistry {
    private val entries = mutableStateMapOf<InterfaceTourAnchor, Map<Any, InterfaceTourBounds>>()

    fun update(anchor: InterfaceTourAnchor, token: Any, bounds: InterfaceTourBounds?) {
        val current = entries[anchor].orEmpty()
        val next = current.toMutableMap()
        if (bounds == null || !bounds.isUsable()) {
            if (next.remove(token) == null) return
        } else {
            if (current[token] == bounds) return
            next[token] = bounds
        }
        if (next.isEmpty()) entries.remove(anchor) else entries[anchor] = next
    }

    fun remove(anchor: InterfaceTourAnchor, token: Any) {
        val current = entries[anchor] ?: return
        if (!current.containsKey(token)) return
        val next = current.toMutableMap().apply { remove(token) }
        if (next.isEmpty()) entries.remove(anchor) else entries[anchor] = next
    }

    /**
     * Union of visible rectangles for [anchors] inside [container]. Anchors whose
     * centre has left the screen (for example a drawer closed off-screen) do not
     * contribute, so the overlay hides instead of highlighting an unreachable spot.
     */
    fun bounds(anchors: List<InterfaceTourAnchor>, container: InterfaceTourBounds): InterfaceTourBounds? {
        var union: InterfaceTourBounds? = null
        for (anchor in anchors) {
            val rects = entries[anchor]?.values ?: continue
            for (rect in rects) {
                if (!rect.isOnScreen(container)) continue
                union = union?.union(rect) ?: rect
            }
        }
        return union
    }
}

/**
 * Marks a real control as a tour target. Applying this never changes layout or
 * adds a touch target; it only records global bounds and a stable test tag.
 */
@Composable
fun Modifier.interfaceTourAnchor(anchor: InterfaceTourAnchor): Modifier {
    val registry = LocalInterfaceTourAnchorRegistry.current
    val token = remember(registry, anchor) { Any() }
    DisposableEffect(registry, anchor, token) {
        onDispose { registry?.remove(anchor, token) }
    }
    val measured = if (registry == null) {
        Modifier
    } else {
        Modifier.onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInRoot()
            val usable = coordinates.isAttached && bounds.width > 0f && bounds.height > 0f
            registry.update(
                anchor = anchor,
                token = token,
                bounds = if (usable) {
                    InterfaceTourBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
                } else {
                    null
                },
            )
        }
    }
    return this.testTag(anchor.testTag).then(measured)
}

/**
 * Reports a local Compose popover/dialog as a tour blocker while [blocked].
 * Each call site owns a token, so one popover closing cannot clear another.
 */
@Composable
fun ReportInterfaceTourBlocker(blocker: InterfaceTourBlocker, blocked: Boolean) {
    val tour = LocalInterfaceTourCoordinator.current ?: return
    val owner = remember(tour, blocker) { Any() }
    DisposableEffect(tour, blocker, owner) {
        onDispose { tour.setBlockerOwned(blocker, owner, false) }
    }
    LaunchedEffect(tour, blocker, owner, blocked) {
        tour.setBlockerOwned(blocker, owner, blocked)
    }
}

/**
 * The interface tour overlay, mounted after the shell and below any root modal.
 *
 * Only the card consumes touches; the scrim canvas has no pointer input, so the
 * highlighted control stays live and a missing anchor never swallows gestures or
 * the system Back key. When the anchor is off-screen or invisible the chrome is
 * not composed at all (no ghost accessibility nodes).
 */
@Composable
fun InterfaceTourOverlay(
    tour: InterfaceTourCoordinator,
    modifier: Modifier = Modifier,
) {
    val state by tour.state.collectAsState()

    LaunchedEffect(state.autoStartArmed, state.autoStartRevision) {
        if (!state.autoStartArmed) return@LaunchedEffect
        delay(InterfaceTourCoordinator.AUTO_START_DELAY_MILLIS)
        tour.onAutoStartDelayElapsed()
    }

    if (!state.active || !state.canSurface) return

    val registry = LocalInterfaceTourAnchorRegistry.current
    val waiting = state.isWaitingForConversation
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    val rootBounds = remember(rootOrigin, rootSize) {
        InterfaceTourBounds(
            left = rootOrigin.x,
            top = rootOrigin.y,
            right = rootOrigin.x + rootSize.width,
            bottom = rootOrigin.y + rootSize.height,
        )
    }
    val union = if (!waiting && registry != null && rootSize.width > 0 && rootSize.height > 0) {
        registry.bounds(state.targetAnchors, rootBounds)
    } else {
        null
    }
    val density = LocalDensity.current
    val localTarget = union
        ?.translated(-rootOrigin.x, -rootOrigin.y)
        ?.takeIf { it.isOnScreen(InterfaceTourBounds(0f, 0f, rootSize.width.toFloat(), rootSize.height.toFloat())) }
    val padPx = with(density) { 8.dp.toPx() }
    val localContainer = InterfaceTourBounds(0f, 0f, rootSize.width.toFloat(), rootSize.height.toFloat())
    val cutoutBounds = localTarget?.inset(padPx, padPx)?.intersect(localContainer)?.takeIf { it.isUsable() }

    val dark = LocalMizarDark.current
    val reduceMotion = LocalReduceMotion.current
    val motion = remember(reduceMotion) { interfaceTourMotion(reduceMotion) }

    BackHandler(enabled = waiting || cutoutBounds != null) { tour.handleBack() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                rootOrigin = coordinates.boundsInRoot().topLeft
                rootSize = coordinates.size
            },
    ) {
        if (waiting || cutoutBounds != null) {
            if (!waiting && cutoutBounds != null) {
                val cutout = Rect(
                    left = cutoutBounds.left,
                    top = cutoutBounds.top,
                    right = cutoutBounds.right,
                    bottom = cutoutBounds.bottom,
                )
                val radiusPx = minOf(with(density) { 18.dp.toPx() }, cutout.height / 2f)
                val scrimColor = Color.Black.copy(alpha = if (dark) 0.62f else 0.40f)
                val highlightColor = MaterialTheme.colorScheme.primary
                val strokeWidth = with(density) { 2.dp.toPx() }
                Canvas(Modifier.fillMaxSize()) {
                    val path = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(0f, 0f, size.width, size.height))
                        addRoundRect(
                            RoundRect(
                                rect = cutout,
                                cornerRadius = CornerRadius(radiusPx, radiusPx),
                            ),
                        )
                    }
                    drawPath(path, scrimColor)
                    drawRoundRect(
                        color = highlightColor,
                        topLeft = cutout.topLeft,
                        size = cutout.size,
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        style = Stroke(width = strokeWidth),
                    )
                }
            }

            val cardWidth = minOf(420.dp, (maxWidth - 32.dp).coerceAtLeast(0.dp))
            val systemBars = WindowInsets.systemBars.asPaddingValues()
            val ime = WindowInsets.ime.asPaddingValues()
            val safeTop = systemBars.calculateTopPadding() + 12.dp
            val safeBottom = systemBars.calculateBottomPadding() + 12.dp
            val bottomLimit = maxHeight - maxOf(safeBottom, ime.calculateBottomPadding() + 12.dp)
            val maxCardHeight = (bottomLimit - safeTop).coerceAtLeast(0.dp)
            if (cardWidth > 0.dp && maxCardHeight > 0.dp) {
                var cardSize by remember { mutableStateOf(IntSize.Zero) }
                val cardHeight = with(density) { cardSize.height.toDp() }

                val cutout = cutoutBounds
                val desiredX: Dp
                val desiredY: Dp
                if (cutout == null) {
                    desiredX = ((maxWidth - cardWidth) / 2).coerceAtLeast(0.dp)
                    desiredY = (bottomLimit - cardHeight).coerceAtLeast(safeTop)
                } else {
                    val cutTop = with(density) { cutout.top.toDp() }
                    val cutBottom = with(density) { cutout.bottom.toDp() }
                    val cutCenterX = with(density) { ((cutout.left + cutout.right) / 2f).toDp() }
                    val below = cutBottom + 16.dp
                    val above = cutTop - 16.dp - cardHeight
                    desiredY = when {
                        below + cardHeight <= bottomLimit -> below
                        above >= safeTop -> above
                        else -> (bottomLimit - cardHeight).coerceAtLeast(safeTop)
                    }
                    val minX = 16.dp
                    val maxX = (maxWidth - cardWidth - 16.dp).coerceAtLeast(minX)
                    desiredX = (cutCenterX - cardWidth / 2).coerceIn(minX, maxX)
                }

                val offsetSpec: AnimationSpec<Dp> = if (motion.usesSpring) Motion.smooth() else snap()
                val animatedX by animateDpAsState(desiredX, offsetSpec, label = "interfaceTourCardX")
                val animatedY by animateDpAsState(desiredY, offsetSpec, label = "interfaceTourCardY")

                InterfaceTourCard(
                    state = state,
                    tour = tour,
                    title = if (waiting) {
                        stringResource(R.string.interface_tour_waiting_title)
                    } else {
                        tourTitle(state.step ?: InterfaceTourStep.NAVIGATION, state.context)
                    },
                    message = if (waiting) {
                        stringResource(R.string.interface_tour_waiting_message)
                    } else {
                        tourMessage(state.step ?: InterfaceTourStep.NAVIGATION, state.context)
                    },
                    waiting = waiting,
                    modifier = Modifier
                        .offset { IntOffset(animatedX.roundToPx(), animatedY.roundToPx()) }
                        .width(cardWidth)
                        .heightIn(max = maxCardHeight)
                        .onSizeChanged { cardSize = it },
                )
            }
        }
    }
}

@Composable
private fun InterfaceTourCard(
    state: InterfaceTourCoordinator.State,
    tour: InterfaceTourCoordinator,
    title: String,
    message: String,
    waiting: Boolean,
    modifier: Modifier = Modifier,
) {
    val chapterLabel = stringResource(
        if (waiting || state.chapter == InterfaceTourChapter.CONVERSATION) {
            R.string.interface_tour_chapter_conversation
        } else {
            R.string.interface_tour_chapter_navigation
        },
    )
    val progress = if (waiting) null else state.chapterProgress
    val shape = RoundedCornerShape(22.dp)
    Surface(
        modifier = modifier
            .shadow(elevation = 16.dp, shape = shape, clip = false)
            .testTag("interfaceTour.card")
            .semantics { isTraversalGroup = true }
            .pointerInput(Unit) { detectTapGestures { } },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    text = chapterLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (progress != null) {
                    Text(
                        text = stringResource(
                            R.string.interface_tour_progress,
                            progress.current,
                            progress.total,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .testTag("interfaceTour.title")
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("interfaceTour.message"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = { tour.previous() },
                    enabled = state.canGoPrevious,
                    modifier = Modifier.testTag("interfaceTour.previous"),
                ) {
                    Text(stringResource(R.string.interface_tour_previous))
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { tour.skipAll() },
                    modifier = Modifier.testTag("interfaceTour.skip"),
                ) {
                    Text(stringResource(R.string.interface_tour_skip))
                }
            }
            if (!waiting) {
                Button(
                    onClick = { tour.next() },
                    enabled = state.canAdvance,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("interfaceTour.next"),
                ) {
                    Text(
                        text = when {
                            state.step == InterfaceTourStep.SIDE_PANEL && !state.context.trailingVisible ->
                                stringResource(R.string.interface_tour_open_panel)
                            state.isFinalStep && state.chapter == InterfaceTourChapter.CONVERSATION ->
                                stringResource(R.string.interface_tour_done)
                            state.isFinalStep && state.chapter == InterfaceTourChapter.NAVIGATION ->
                                stringResource(R.string.interface_tour_continue)
                            else -> stringResource(R.string.interface_tour_next)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun tourTitle(step: InterfaceTourStep, context: InterfaceTourContext): String = when (step) {
    InterfaceTourStep.NAVIGATION -> stringResource(R.string.interface_tour_title_navigation)
    InterfaceTourStep.COMPUTER -> stringResource(R.string.interface_tour_title_computer)
    InterfaceTourStep.AGENT -> stringResource(R.string.interface_tour_title_agent)
    InterfaceTourStep.NEW_CONTROLS -> stringResource(R.string.interface_tour_title_new)
    InterfaceTourStep.SETTINGS -> stringResource(R.string.interface_tour_title_settings)
    InterfaceTourStep.TURNS -> stringResource(R.string.interface_tour_title_turns)
    InterfaceTourStep.COMPOSER -> stringResource(R.string.interface_tour_title_composer)
    InterfaceTourStep.COMMANDS -> when {
        context.canAttach && context.canUseSkills ->
            stringResource(R.string.interface_tour_title_commands_both)
        context.canAttach -> stringResource(R.string.interface_tour_title_commands_attach)
        else -> stringResource(R.string.interface_tour_title_commands_skills)
    }
    InterfaceTourStep.SIDE_PANEL -> stringResource(R.string.interface_tour_title_side_panel)
}

@Composable
private fun tourMessage(step: InterfaceTourStep, context: InterfaceTourContext): String = when (step) {
    InterfaceTourStep.NAVIGATION -> if (context.leadingVisible) {
        stringResource(R.string.interface_tour_message_navigation_open)
    } else {
        stringResource(R.string.interface_tour_message_navigation_closed)
    }

    InterfaceTourStep.COMPUTER -> stringResource(R.string.interface_tour_message_computer)
    InterfaceTourStep.AGENT -> stringResource(R.string.interface_tour_message_agent)
    InterfaceTourStep.NEW_CONTROLS -> stringResource(R.string.interface_tour_message_new)
    InterfaceTourStep.SETTINGS -> stringResource(R.string.interface_tour_message_settings)
    InterfaceTourStep.TURNS -> if (context.compact) {
        stringResource(R.string.interface_tour_message_turns_compact)
    } else {
        stringResource(R.string.interface_tour_message_turns_wide)
    }

    InterfaceTourStep.COMPOSER -> stringResource(R.string.interface_tour_message_composer)
    InterfaceTourStep.COMMANDS -> when {
        context.canAttach && context.canUseSkills ->
            stringResource(R.string.interface_tour_message_commands_both)
        context.canAttach -> stringResource(R.string.interface_tour_message_commands_attach)
        else -> stringResource(R.string.interface_tour_message_commands_skills)
    }
    InterfaceTourStep.SIDE_PANEL -> if (context.compact) {
        stringResource(R.string.interface_tour_message_side_panel_compact)
    } else {
        stringResource(R.string.interface_tour_message_side_panel_wide)
    }
}
