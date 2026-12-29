package me.shirazu.dshmizar.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * First-use interface tour: two short chapters drawn over the real controls.
 *
 * The product goal mirrors iOS `Views/InterfaceTour.swift` while the targets are
 * Android's own shell: the sidebar controls first, then the conversation surface.
 * Everything here is pure Kotlin so the state machine, persistence and capability
 * filtering are testable on the JVM, without Compose or Android.
 */

enum class InterfaceTourChapter(val storageValue: String) {
    NAVIGATION("navigation"),
    CONVERSATION("conversation"),
    ;

    companion object {
        /** Unknown stored values degrade to no value instead of failing startup. */
        fun fromStorage(raw: String?): InterfaceTourChapter? {
            val value = raw?.trim() ?: return null
            return entries.firstOrNull { it.storageValue == value }
        }
    }
}

enum class InterfaceTourStep(
    val storageValue: String,
    val chapter: InterfaceTourChapter,
) {
    NAVIGATION("navigation", InterfaceTourChapter.NAVIGATION),
    COMPUTER("computer", InterfaceTourChapter.NAVIGATION),
    AGENT("agent", InterfaceTourChapter.NAVIGATION),
    NEW_CONTROLS("newControls", InterfaceTourChapter.NAVIGATION),
    SETTINGS("settings", InterfaceTourChapter.NAVIGATION),
    TURNS("turns", InterfaceTourChapter.CONVERSATION),
    COMPOSER("composer", InterfaceTourChapter.CONVERSATION),
    COMMANDS("commands", InterfaceTourChapter.CONVERSATION),
    SIDE_PANEL("sidePanel", InterfaceTourChapter.CONVERSATION),
    ;

    companion object {
        fun fromStorage(raw: String?): InterfaceTourStep? {
            val value = raw?.trim() ?: return null
            return entries.firstOrNull { it.storageValue == value }
        }
    }
}

/**
 * Real controls the overlay can highlight. The [key] is also the suffix of the
 * `interfaceTour.anchor.<key>` test tag on the anchor modifier.
 */
enum class InterfaceTourAnchor(val key: String) {
    SIDEBAR_TOGGLE("sidebarToggle"),
    SESSION_LIST("sessionList"),
    COMPUTER_SELECTOR("computerSelector"),
    AGENT_SELECTOR("agentSelector"),
    NEW_CONTROLS("newControls"),
    SETTINGS("settings"),
    SESSION_STATUS("sessionStatus"),
    TURN_INDEX_TOGGLE("turnIndexToggle"),
    COMPOSER("composer"),
    COMPOSER_SEND("composerSend"),
    COMMANDS("commands"),
    SIDE_PANEL("sidePanel"),
    ;

    val testTag: String get() = "interfaceTour.anchor.$key"
}

/**
 * Pages or windows that suspend the tour. The tour stays on its current step and
 * re-checks availability when the page closes.
 */
enum class InterfaceTourBlocker {
    ONBOARDING,
    SETTINGS,
    PREVIEW,
    PENDING_DIALOG,
    LOCAL_AGENT_PROMPT,
    AGENT_SWITCH_LOADING,
    PICKER,
    FOOTER_PANEL,
    SESSION_POPOVER,
    COMPOSER_POPOVER,
}

/** Where the shell should put its drawers for the current step. */
enum class InterfaceTourDrawer {
    LEADING,
    TRAILING,
    CLOSED,
}

data class InterfaceTourDrawerRequest(
    val id: Long,
    val destination: InterfaceTourDrawer,
)

/**
 * What the shell and the selected session can do right now.
 *
 * Defaults are deliberately conservative: no session, not connected, no optional
 * pickers, no attachments or Skills. Steps whose capability is absent are skipped
 * rather than shown over a disabled control.
 */
data class InterfaceTourContext(
    val liveSessionSelected: Boolean = false,
    val isConnected: Boolean = false,
    val hasComputerAlternative: Boolean = false,
    val hasAgentAlternative: Boolean = false,
    val newSessionAvailable: Boolean = false,
    val canAttach: Boolean = false,
    val canUseSkills: Boolean = false,
    val hasTurns: Boolean = false,
    val leadingVisible: Boolean = false,
    val trailingVisible: Boolean = false,
    val compact: Boolean = true,
    val drawersMoving: Boolean = false,
)

data class InterfaceTourProgress(val current: Int, val total: Int)

/**
 * A pure screen-space rectangle in root coordinates.
 *
 * Kept here so anchor visibility can be tested on the JVM without Compose. A
 * target is visible only while its centre is inside the container and it overlaps
 * it: a target whose centre has left the screen is unreachable, even if its
 * padding still touches the edge.
 */
data class InterfaceTourBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun isUsable(): Boolean = width > 0f && height > 0f

    fun isOnScreen(container: InterfaceTourBounds): Boolean {
        if (!isUsable() || !container.isUsable()) return false
        val overlaps = left < container.right && right > container.left &&
            top < container.bottom && bottom > container.top
        if (!overlaps) return false
        return centerX in container.left..container.right &&
            centerY in container.top..container.bottom
    }

    fun union(other: InterfaceTourBounds): InterfaceTourBounds = InterfaceTourBounds(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )

    fun inset(dx: Float, dy: Float): InterfaceTourBounds = InterfaceTourBounds(
        left = left - dx,
        top = top - dy,
        right = right + dx,
        bottom = bottom + dy,
    )

    fun intersect(other: InterfaceTourBounds): InterfaceTourBounds = InterfaceTourBounds(
        left = maxOf(left, other.left),
        top = maxOf(top, other.top),
        right = minOf(right, other.right),
        bottom = minOf(bottom, other.bottom),
    )

    fun translated(dx: Float, dy: Float): InterfaceTourBounds = InterfaceTourBounds(
        left = left + dx,
        top = top + dy,
        right = right + dx,
        bottom = bottom + dy,
    )
}

/** Pure motion decision used by the overlay; Reduce Motion never travels or springs. */
data class InterfaceTourMotion(
    val usesSpring: Boolean,
    val geometryDurationMillis: Int,
    val fadeDurationMillis: Int,
)

fun interfaceTourMotion(reduceMotion: Boolean): InterfaceTourMotion = if (reduceMotion) {
    InterfaceTourMotion(
        usesSpring = false,
        geometryDurationMillis = 0,
        fadeDurationMillis = 0,
    )
} else {
    InterfaceTourMotion(
        usesSpring = true,
        geometryDurationMillis = 320,
        fadeDurationMillis = 220,
    )
}

/** Step availability and target anchors, independent of storage or time. */
object InterfaceTourRules {

    fun availableSteps(
        chapter: InterfaceTourChapter,
        context: InterfaceTourContext,
    ): List<InterfaceTourStep> = when (chapter) {
        InterfaceTourChapter.NAVIGATION -> buildList {
            add(InterfaceTourStep.NAVIGATION)
            if (context.hasComputerAlternative) add(InterfaceTourStep.COMPUTER)
            if (context.hasAgentAlternative) add(InterfaceTourStep.AGENT)
            if (context.newSessionAvailable) add(InterfaceTourStep.NEW_CONTROLS)
            add(InterfaceTourStep.SETTINGS)
        }

        InterfaceTourChapter.CONVERSATION -> if (!context.liveSessionSelected) {
            emptyList()
        } else {
            buildList {
                add(InterfaceTourStep.TURNS)
                add(InterfaceTourStep.COMPOSER)
                if (context.canAttach || context.canUseSkills) add(InterfaceTourStep.COMMANDS)
                add(InterfaceTourStep.SIDE_PANEL)
            }
        }
    }

    fun targetAnchors(
        step: InterfaceTourStep,
        context: InterfaceTourContext,
    ): List<InterfaceTourAnchor> = when (step) {
        InterfaceTourStep.NAVIGATION ->
            if (context.leadingVisible) {
                listOf(InterfaceTourAnchor.SESSION_LIST)
            } else {
                listOf(InterfaceTourAnchor.SIDEBAR_TOGGLE)
            }

        InterfaceTourStep.COMPUTER -> listOf(InterfaceTourAnchor.COMPUTER_SELECTOR)
        InterfaceTourStep.AGENT -> listOf(InterfaceTourAnchor.AGENT_SELECTOR)
        InterfaceTourStep.NEW_CONTROLS -> listOf(InterfaceTourAnchor.NEW_CONTROLS)
        InterfaceTourStep.SETTINGS -> listOf(InterfaceTourAnchor.SETTINGS)
        InterfaceTourStep.TURNS -> listOf(
            InterfaceTourAnchor.SESSION_STATUS,
            InterfaceTourAnchor.TURN_INDEX_TOGGLE,
        )

        InterfaceTourStep.COMPOSER -> listOf(InterfaceTourAnchor.COMPOSER)
        InterfaceTourStep.COMMANDS -> listOf(InterfaceTourAnchor.COMMANDS)
        InterfaceTourStep.SIDE_PANEL -> listOf(InterfaceTourAnchor.SIDE_PANEL)
    }
}

/** Storage seam; Android supplies SharedPreferences, tests supply a map. */
interface InterfaceTourKeyValue {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getString(key: String): String?
    fun putBoolean(key: String, value: Boolean)
    fun putString(key: String, value: String)
    fun remove(key: String)
}

/**
 * Persisted tour state. Keys match iOS `mizar.interfaceTour.*`; unknown chapter
 * or step spellings degrade to "no saved step" instead of breaking launch.
 */
class InterfaceTourStore(private val storage: InterfaceTourKeyValue) {

    data class Snapshot(
        val completed: Boolean,
        val manualReplay: Boolean,
        val chapter: InterfaceTourChapter,
        val step: InterfaceTourStep?,
    )

    fun load(): Snapshot {
        val completed = runCatching { storage.getBoolean(KEY_COMPLETED, false) }.getOrDefault(false)
        val manualReplay = runCatching { storage.getBoolean(KEY_MANUAL_REPLAY, false) }.getOrDefault(false)
        var chapter = runCatching { storage.getString(KEY_CHAPTER) }.getOrNull()
            ?.let(InterfaceTourChapter::fromStorage)
            ?: InterfaceTourChapter.NAVIGATION
        val step = runCatching { storage.getString(KEY_STEP) }.getOrNull()
            ?.let(InterfaceTourStep::fromStorage)
        if (step != null) chapter = step.chapter
        return Snapshot(
            completed = completed,
            manualReplay = manualReplay,
            chapter = chapter,
            step = step,
        )
    }

    fun save(
        completed: Boolean,
        manualReplay: Boolean,
        chapter: InterfaceTourChapter,
        step: InterfaceTourStep?,
    ) {
        storage.putBoolean(KEY_COMPLETED, completed)
        storage.putBoolean(KEY_MANUAL_REPLAY, manualReplay)
        storage.putString(KEY_CHAPTER, chapter.storageValue)
        if (step != null) {
            storage.putString(KEY_STEP, step.storageValue)
        } else {
            storage.remove(KEY_STEP)
        }
    }

    companion object {
        const val KEY_COMPLETED = "mizar.interfaceTour.completed"
        const val KEY_STEP = "mizar.interfaceTour.step"
        const val KEY_CHAPTER = "mizar.interfaceTour.chapter"
        const val KEY_MANUAL_REPLAY = "mizar.interfaceTour.manualReplay"
    }
}

/**
 * App-level coordinator for the two-chapter tour.
 *
 * Automatic start is gated on shell readiness, scene activity, no blocking page
 * and no external-route suppression; the 320 ms delay is armed here and elapsed
 * by the host's scheduler (`onAutoStartDelayElapsed`), keeping this class pure.
 */
class InterfaceTourCoordinator(
    private val store: InterfaceTourStore,
) {
    data class State(
        val active: Boolean = false,
        val chapter: InterfaceTourChapter = InterfaceTourChapter.NAVIGATION,
        val step: InterfaceTourStep? = null,
        val awaitingConversation: Boolean = false,
        val completed: Boolean = false,
        val manualReplay: Boolean = false,
        val hostReady: Boolean = false,
        val sceneActive: Boolean = true,
        val externalRouteSuppressed: Boolean = false,
        val blockers: Set<InterfaceTourBlocker> = emptySet(),
        val context: InterfaceTourContext = InterfaceTourContext(),
        val drawerRequest: InterfaceTourDrawerRequest? = null,
        val autoStartArmed: Boolean = false,
        val autoStartRevision: Int = 0,
    ) {
        val hasBlockingPresentation: Boolean get() = blockers.isNotEmpty()

        /** Only true while the shell is ready, unblocked, not suppressed and unfinished. */
        val shouldAutomaticallyStart: Boolean
            get() = !active &&
                hostReady &&
                sceneActive &&
                !externalRouteSuppressed &&
                !hasBlockingPresentation &&
                (manualReplay || !completed)

        /** Waiting for the operator to open a live session before chapter two. */
        val isWaitingForConversation: Boolean
            get() = awaitingConversation && !context.liveSessionSelected

        /** Whether the overlay chrome may be on screen right now. */
        val canSurface: Boolean
            get() = active &&
                hostReady &&
                sceneActive &&
                !externalRouteSuppressed &&
                !hasBlockingPresentation &&
                !context.drawersMoving

        val availableSteps: List<InterfaceTourStep>
            get() = InterfaceTourRules.availableSteps(chapter, context)

        val chapterProgress: InterfaceTourProgress?
            get() {
                val currentStep = step ?: return null
                val index = availableSteps.indexOf(currentStep)
                if (index < 0) return null
                return InterfaceTourProgress(current = index + 1, total = availableSteps.size)
            }

        val isFinalStep: Boolean
            get() {
                val currentStep = step ?: return false
                return availableSteps.lastOrNull() == currentStep
            }

        val canAdvance: Boolean
            get() = active &&
                step != null &&
                !context.drawersMoving &&
                !isWaitingForConversation

        val canGoPrevious: Boolean
            get() {
                if (!active || step == null) return false
                if (chapter == InterfaceTourChapter.CONVERSATION) return true
                val progress = chapterProgress ?: return false
                return progress.current > 1
            }

        val targetAnchors: List<InterfaceTourAnchor>
            get() {
                if (!active || isWaitingForConversation) return emptyList()
                val currentStep = step ?: return emptyList()
                return InterfaceTourRules.targetAnchors(currentStep, context)
            }
    }

    private val _state: MutableStateFlow<State>
    val state: StateFlow<State> get() = _state.asStateFlow()

    private val blockerOwners = mutableMapOf<InterfaceTourBlocker, MutableSet<Any>>()
    private var drawerRequestId = 0L
    private var autoStartRevision = 0
    private var navigationDrawerWasOpen = false

    init {
        val saved = store.load()
        var awaiting = false
        if (!saved.completed && saved.step?.chapter == InterfaceTourChapter.CONVERSATION) {
            awaiting = true
        }
        _state = MutableStateFlow(
            State(
                chapter = saved.chapter,
                step = saved.step,
                awaitingConversation = awaiting,
                completed = saved.completed,
                manualReplay = saved.manualReplay,
            ),
        )
    }

    // ── lifecycle / host inputs ──────────────────────────────────────────────

    fun setHostReady(ready: Boolean) {
        val current = _state.value
        if (current.hostReady == ready) return
        publish(current.copy(hostReady = ready))
        reconcile()
    }

    fun setSceneActive(active: Boolean) {
        val current = _state.value
        if (current.sceneActive == active) return
        publish(current.copy(sceneActive = active))
        reconcile()
    }

    fun setBlocker(reason: InterfaceTourBlocker, blocked: Boolean) {
        setBlockerOwned(reason, DEFAULT_BLOCKER_OWNER, blocked)
    }

    /**
     * Multiple UI call sites can share a blocker reason (for example two popovers
     * both reporting PICKER): each owns a token so closing one cannot clear another.
     */
    fun setBlockerOwned(reason: InterfaceTourBlocker, owner: Any, blocked: Boolean) {
        val changed = if (blocked) {
            blockerOwners.getOrPut(reason) { mutableSetOf() }.add(owner)
        } else {
            val owners = blockerOwners[reason] ?: return
            val removed = owners.remove(owner)
            if (owners.isEmpty()) blockerOwners.remove(reason)
            removed
        }
        if (!changed) return
        val nextBlockers = blockerOwners.filterValues { it.isNotEmpty() }.keys.toSet()
        val current = _state.value
        if (current.blockers == nextBlockers) return
        publish(current.copy(blockers = nextBlockers))
        reconcile()
    }

    /** External pair/auth links, notification taps and similar deep links. */
    fun suppressForExternalRoute() {
        val current = _state.value
        if (current.externalRouteSuppressed && !current.active && !current.autoStartArmed) return
        autoStartRevision += 1
        publish(
            current.copy(
                externalRouteSuppressed = true,
                active = false,
                autoStartArmed = false,
                autoStartRevision = autoStartRevision,
            ),
        )
    }

    fun updateContext(next: InterfaceTourContext) {
        val current = _state.value
        if (current.context == next) return
        val sidebarJustOpened = current.active &&
            current.step == InterfaceTourStep.NAVIGATION &&
            !navigationDrawerWasOpen &&
            next.leadingVisible
        var updated = current.copy(context = next)
        if (current.step == InterfaceTourStep.NAVIGATION) {
            navigationDrawerWasOpen = next.leadingVisible
        }
        publish(updated)
        if (sidebarJustOpened) {
            advanceFromNavigation()
            return
        }
        reconcile()
    }

    // ── automatic start ──────────────────────────────────────────────────────

    /**
     * Called by the host after [AUTO_START_DELAY_MILLIS] once the state reported
     * `autoStartArmed`. Re-checks every gate so a stale timer can never surface
     * the tour over a page that appeared in the meantime.
     */
    fun onAutoStartDelayElapsed() {
        val current = _state.value
        if (!current.autoStartArmed) return
        if (!current.shouldAutomaticallyStart) {
            disarmAutoStart()
            return
        }
        autoStartRevision += 1
        publish(
            current.copy(
                autoStartArmed = false,
                autoStartRevision = autoStartRevision,
            ),
        )
        val restored = current.step ?: InterfaceTourStep.NAVIGATION
        if (current.awaitingConversation && !current.context.liveSessionSelected) {
            showWaiting(restored)
        } else if (restored.chapter == InterfaceTourChapter.CONVERSATION &&
            !current.context.liveSessionSelected
        ) {
            showWaiting(restored)
        } else {
            show(restored)
        }
    }

    // ── navigation ───────────────────────────────────────────────────────────

    fun next() {
        val current = _state.value
        if (!current.canAdvance) return
        val step = current.step ?: return
        if (step == InterfaceTourStep.SIDE_PANEL && !current.context.trailingVisible) {
            publish(current.requesting(InterfaceTourDrawer.TRAILING))
            return
        }
        val steps = current.availableSteps
        val index = steps.indexOf(step)
        if (index < 0) {
            reconcile()
            return
        }
        if (index + 1 < steps.size) {
            show(steps[index + 1])
            return
        }
        if (current.chapter == InterfaceTourChapter.NAVIGATION) {
            show(InterfaceTourStep.TURNS)
        } else {
            finish()
        }
    }

    fun previous() {
        val current = _state.value
        if (!current.active) return
        val step = current.step ?: return
        if (current.isWaitingForConversation) {
            show(InterfaceTourStep.SETTINGS)
            return
        }
        val steps = current.availableSteps
        val index = steps.indexOf(step)
        if (index > 0) {
            show(steps[index - 1])
            return
        }
        if (current.chapter == InterfaceTourChapter.CONVERSATION) {
            show(InterfaceTourStep.SETTINGS)
        }
    }

    /** Android system Back: step back, or leave the tour from its first step. */
    fun handleBack(): Boolean {
        val current = _state.value
        if (!current.active) return false
        if (current.canGoPrevious) previous() else finish()
        return true
    }

    fun skipAll() = finish()

    fun finish() {
        val current = _state.value
        autoStartRevision += 1
        val finished = current.copy(
            active = false,
            awaitingConversation = false,
            completed = true,
            manualReplay = false,
            chapter = InterfaceTourChapter.NAVIGATION,
            step = null,
            autoStartArmed = false,
            autoStartRevision = autoStartRevision,
        ).requesting(InterfaceTourDrawer.CLOSED)
        persist(finished)
        publish(finished)
    }

    /**
     * About → Interface tour. Clears the finished record, returns to the first
     * step and becomes eligible for the normal automatic start again. Separate
     * from the onboarding replay switch.
     */
    fun requestReplay() {
        val current = _state.value
        autoStartRevision += 1
        val replay = current.copy(
            active = false,
            awaitingConversation = false,
            completed = false,
            manualReplay = true,
            externalRouteSuppressed = false,
            chapter = InterfaceTourChapter.NAVIGATION,
            step = InterfaceTourStep.NAVIGATION,
            autoStartArmed = false,
            autoStartRevision = autoStartRevision,
        ).requesting(InterfaceTourDrawer.CLOSED)
        persist(replay)
        publish(replay)
        reconcile()
    }

    // ── reconcile / show ─────────────────────────────────────────────────────

    private fun reconcile() {
        val current = _state.value
        if (!current.hostReady || !current.sceneActive) {
            disarmAutoStart()
            return
        }
        if (current.externalRouteSuppressed) {
            disarmAutoStart()
            return
        }
        if (current.awaitingConversation && current.context.liveSessionSelected) {
            show(current.step ?: InterfaceTourStep.TURNS)
            return
        }
        if (current.hasBlockingPresentation) {
            disarmAutoStart()
            return
        }
        if (current.active) {
            normalizeCurrentStep()
            return
        }
        if (current.shouldAutomaticallyStart) {
            armAutoStart()
        } else {
            disarmAutoStart()
        }
    }

    private fun armAutoStart() {
        val current = _state.value
        if (current.autoStartArmed) return
        autoStartRevision += 1
        publish(
            current.copy(
                autoStartArmed = true,
                autoStartRevision = autoStartRevision,
            ),
        )
    }

    private fun disarmAutoStart() {
        val current = _state.value
        if (!current.autoStartArmed) return
        autoStartRevision += 1
        publish(
            current.copy(
                autoStartArmed = false,
                autoStartRevision = autoStartRevision,
            ),
        )
    }

    private fun normalizeCurrentStep() {
        val current = _state.value
        val step = current.step
        if (step == null) {
            publish(current.copy(active = false))
            return
        }
        if (current.chapter == InterfaceTourChapter.CONVERSATION &&
            !current.context.liveSessionSelected
        ) {
            if (current.active && !current.awaitingConversation) {
                publish(current.copy(awaitingConversation = true))
            }
            return
        }
        val steps = InterfaceTourRules.availableSteps(current.chapter, current.context)
        if (steps.contains(step)) return
        val index = InterfaceTourStep.entries.indexOf(step)
        val next = InterfaceTourStep.entries.drop(index + 1).firstOrNull {
            it.chapter == current.chapter && steps.contains(it)
        }
        if (next != null) {
            show(next)
        } else if (current.chapter == InterfaceTourChapter.CONVERSATION) {
            finish()
        } else {
            show(InterfaceTourStep.TURNS)
        }
    }

    private fun show(next: InterfaceTourStep) {
        val current = _state.value
        if (next.chapter == InterfaceTourChapter.CONVERSATION &&
            !current.context.liveSessionSelected
        ) {
            showWaiting(next)
            return
        }
        val steps = InterfaceTourRules.availableSteps(next.chapter, current.context)
        if (!steps.contains(next)) {
            advancePastUnavailable(next)
            return
        }
        if (current.autoStartArmed) autoStartRevision += 1
        var nextState = current.copy(
            chapter = next.chapter,
            step = next,
            active = true,
            awaitingConversation = false,
            autoStartArmed = false,
            autoStartRevision = autoStartRevision,
        )
        val drawer = when (next) {
            InterfaceTourStep.COMPUTER,
            InterfaceTourStep.AGENT,
            InterfaceTourStep.NEW_CONTROLS,
            InterfaceTourStep.SETTINGS,
            -> InterfaceTourDrawer.LEADING

            InterfaceTourStep.TURNS,
            InterfaceTourStep.COMPOSER,
            InterfaceTourStep.COMMANDS,
            -> InterfaceTourDrawer.CLOSED

            InterfaceTourStep.SIDE_PANEL -> InterfaceTourDrawer.TRAILING
            InterfaceTourStep.NAVIGATION -> if (!current.context.liveSessionSelected) {
                InterfaceTourDrawer.LEADING
            } else {
                null
            }
        }
        // A drawer the tour asks for is not the operator opening it: without this
        // the requested sidebar would immediately advance the first step.
        navigationDrawerWasOpen = next == InterfaceTourStep.NAVIGATION &&
            (current.context.leadingVisible || drawer == InterfaceTourDrawer.LEADING)
        if (drawer != null) nextState = nextState.requesting(drawer)
        persist(nextState)
        publish(nextState)
    }

    private fun showWaiting(next: InterfaceTourStep) {
        val current = _state.value
        val waiting = current.copy(
            chapter = InterfaceTourChapter.CONVERSATION,
            step = next,
            active = true,
            awaitingConversation = true,
            autoStartArmed = false,
        )
        persist(waiting)
        publish(waiting)
    }

    private fun advancePastUnavailable(unavailable: InterfaceTourStep) {
        val current = _state.value
        val steps = InterfaceTourRules.availableSteps(unavailable.chapter, current.context)
        val index = InterfaceTourStep.entries.indexOf(unavailable)
        val next = InterfaceTourStep.entries.drop(index + 1).firstOrNull {
            it.chapter == unavailable.chapter && steps.contains(it)
        }
        if (next != null) {
            show(next)
        } else if (unavailable.chapter == InterfaceTourChapter.NAVIGATION) {
            showWaiting(InterfaceTourStep.TURNS)
        } else {
            finish()
        }
    }

    private fun advanceFromNavigation() {
        val current = _state.value
        val steps = InterfaceTourRules.availableSteps(InterfaceTourChapter.NAVIGATION, current.context)
        val index = steps.indexOf(InterfaceTourStep.NAVIGATION)
        if (index >= 0 && index + 1 < steps.size) {
            show(steps[index + 1])
        } else {
            showWaiting(InterfaceTourStep.TURNS)
        }
    }

    private fun State.requesting(destination: InterfaceTourDrawer): State {
        drawerRequestId += 1
        return copy(drawerRequest = InterfaceTourDrawerRequest(drawerRequestId, destination))
    }

    private fun persist(state: State) {
        store.save(
            completed = state.completed,
            manualReplay = state.manualReplay,
            chapter = state.chapter,
            step = state.step,
        )
    }

    private fun publish(next: State) {
        _state.value = next
    }

    companion object {
        /** The pause the shell gives the operator to see the page before the tour. */
        const val AUTO_START_DELAY_MILLIS = 320L

        private val DEFAULT_BLOCKER_OWNER = Any()
    }
}
