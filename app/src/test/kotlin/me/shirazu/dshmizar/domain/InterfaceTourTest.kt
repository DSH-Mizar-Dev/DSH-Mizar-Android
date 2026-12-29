package me.shirazu.dshmizar.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The first-use interface tour state machine, persistence, capability filtering
 * and motion/bounds rules. Pure JVM: no Compose, no Android framework.
 */
class InterfaceTourTest {

    private class MemoryTourKeyValue(
        val values: MutableMap<String, Any?> = mutableMapOf(),
    ) : InterfaceTourKeyValue {
        override fun getBoolean(key: String, default: Boolean): Boolean =
            if (values.containsKey(key)) values[key] as Boolean else default

        override fun getString(key: String): String? = values[key] as String?

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }

        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    private fun fullContext(
        liveSession: Boolean = false,
        leadingVisible: Boolean = false,
        trailingVisible: Boolean = false,
        compact: Boolean = true,
        canAttach: Boolean = false,
        canUseSkills: Boolean = false,
    ) = InterfaceTourContext(
        liveSessionSelected = liveSession,
        isConnected = true,
        hasComputerAlternative = true,
        hasAgentAlternative = true,
        newSessionAvailable = true,
        canAttach = canAttach,
        canUseSkills = canUseSkills,
        hasTurns = liveSession,
        leadingVisible = leadingVisible,
        trailingVisible = trailingVisible,
        compact = compact,
        drawersMoving = false,
    )

    private fun coordinator(kv: MemoryTourKeyValue = MemoryTourKeyValue()) =
        InterfaceTourCoordinator(InterfaceTourStore(kv))

    private fun InterfaceTourCoordinator.startNow(context: InterfaceTourContext = fullContext()) {
        setHostReady(true)
        updateContext(context)
        if (state.value.autoStartArmed) onAutoStartDelayElapsed()
    }

    private fun InterfaceTourCoordinator.advanceTo(step: InterfaceTourStep) {
        var guard = 0
        while (state.value.step != step && state.value.active && guard++ < 32) {
            next()
        }
        assertEquals(step, state.value.step)
    }

    @Test
    fun `fresh install starts automatically after shell ready and delay`() {
        val kv = MemoryTourKeyValue()
        val tour = coordinator(kv)
        assertFalse(tour.state.value.shouldAutomaticallyStart)
        assertFalse(tour.state.value.autoStartArmed)

        tour.setHostReady(true)
        tour.updateContext(fullContext())
        assertTrue(tour.state.value.shouldAutomaticallyStart)
        assertTrue(tour.state.value.autoStartArmed)
        assertFalse(tour.state.value.active)

        tour.onAutoStartDelayElapsed()
        assertTrue(tour.state.value.active)
        assertEquals(InterfaceTourChapter.NAVIGATION, tour.state.value.chapter)
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)
        assertFalse(tour.state.value.shouldAutomaticallyStart)
        assertFalse(tour.state.value.autoStartArmed)
    }

    @Test
    fun `blocking pages pause automatic start and hide an active tour`() {
        val tour = coordinator()
        tour.setHostReady(true)
        tour.updateContext(fullContext())

        for (blocker in InterfaceTourBlocker.entries) {
            tour.setBlocker(blocker, true)
            assertFalse("$blocker should block auto start", tour.state.value.shouldAutomaticallyStart)
            assertFalse(tour.state.value.autoStartArmed)
        }
        tour.onAutoStartDelayElapsed()
        assertFalse(tour.state.value.active)

        for (blocker in InterfaceTourBlocker.entries) {
            tour.setBlocker(blocker, false)
        }
        assertTrue(tour.state.value.shouldAutomaticallyStart)
        assertTrue(tour.state.value.autoStartArmed)
        tour.onAutoStartDelayElapsed()
        assertTrue(tour.state.value.active)
        val step = tour.state.value.step

        tour.setBlocker(InterfaceTourBlocker.SETTINGS, true)
        assertTrue("tour stays active behind a blocker", tour.state.value.active)
        assertFalse("overlay hides while blocked", tour.state.value.canSurface)
        assertEquals(step, tour.state.value.step)

        tour.setBlocker(InterfaceTourBlocker.SETTINGS, false)
        assertTrue(tour.state.value.canSurface)
        assertEquals(step, tour.state.value.step)
    }

    @Test
    fun `blocker owners are reference counted per reason`() {
        val tour = coordinator()
        tour.setHostReady(true)
        tour.updateContext(fullContext())
        tour.setBlockerOwned(InterfaceTourBlocker.PICKER, "one", true)
        tour.setBlockerOwned(InterfaceTourBlocker.PICKER, "two", true)
        assertTrue(InterfaceTourBlocker.PICKER in tour.state.value.blockers)
        tour.setBlockerOwned(InterfaceTourBlocker.PICKER, "one", false)
        assertTrue(InterfaceTourBlocker.PICKER in tour.state.value.blockers)
        tour.setBlockerOwned(InterfaceTourBlocker.PICKER, "two", false)
        assertFalse(InterfaceTourBlocker.PICKER in tour.state.value.blockers)
    }

    @Test
    fun `scene inactive disarms automatic start and resumes when active`() {
        val tour = coordinator()
        tour.setSceneActive(false)
        tour.setHostReady(true)
        tour.updateContext(fullContext())
        assertFalse(tour.state.value.shouldAutomaticallyStart)
        assertFalse(tour.state.value.autoStartArmed)

        tour.setSceneActive(true)
        assertTrue(tour.state.value.autoStartArmed)
        tour.setSceneActive(false)
        assertFalse(tour.state.value.autoStartArmed)
        tour.setSceneActive(true)
        tour.onAutoStartDelayElapsed()
        assertTrue(tour.state.value.active)
    }

    @Test
    fun `external route suppresses automatic start for this launch`() {
        val tour = coordinator()
        tour.suppressForExternalRoute()
        tour.setHostReady(true)
        tour.updateContext(fullContext())
        assertFalse(tour.state.value.shouldAutomaticallyStart)
        assertFalse(tour.state.value.autoStartArmed)
        tour.onAutoStartDelayElapsed()
        assertFalse(tour.state.value.active)
    }

    @Test
    fun `step availability is filtered by real capabilities`() {
        val bare = InterfaceTourContext(isConnected = true)
        assertEquals(
            listOf(InterfaceTourStep.NAVIGATION, InterfaceTourStep.SETTINGS),
            InterfaceTourRules.availableSteps(InterfaceTourChapter.NAVIGATION, bare),
        )

        val full = fullContext()
        assertEquals(
            listOf(
                InterfaceTourStep.NAVIGATION,
                InterfaceTourStep.COMPUTER,
                InterfaceTourStep.AGENT,
                InterfaceTourStep.NEW_CONTROLS,
                InterfaceTourStep.SETTINGS,
            ),
            InterfaceTourRules.availableSteps(InterfaceTourChapter.NAVIGATION, full),
        )

        assertTrue(
            InterfaceTourRules.availableSteps(
                InterfaceTourChapter.CONVERSATION,
                full.copy(canAttach = true, canUseSkills = true),
            ).isEmpty(),
        )
        val live = fullContext(liveSession = true)
        assertEquals(
            listOf(
                InterfaceTourStep.TURNS,
                InterfaceTourStep.COMPOSER,
                InterfaceTourStep.SIDE_PANEL,
            ),
            InterfaceTourRules.availableSteps(InterfaceTourChapter.CONVERSATION, live),
        )
        assertEquals(
            listOf(
                InterfaceTourStep.TURNS,
                InterfaceTourStep.COMPOSER,
                InterfaceTourStep.COMMANDS,
                InterfaceTourStep.SIDE_PANEL,
            ),
            InterfaceTourRules.availableSteps(
                InterfaceTourChapter.CONVERSATION,
                live.copy(canAttach = true),
            ),
        )
        assertEquals(
            listOf(
                InterfaceTourStep.TURNS,
                InterfaceTourStep.COMPOSER,
                InterfaceTourStep.COMMANDS,
                InterfaceTourStep.SIDE_PANEL,
            ),
            InterfaceTourRules.availableSteps(
                InterfaceTourChapter.CONVERSATION,
                live.copy(canUseSkills = true),
            ),
        )
    }

    @Test
    fun `advanced feature and skill gates follow capability changes while touring`() {
        val tour = coordinator()
        tour.setHostReady(true)
        val context = fullContext(
            liveSession = false,
            canAttach = false,
            canUseSkills = true,
            trailingVisible = true,
        )
        tour.updateContext(context)
        tour.onAutoStartDelayElapsed()
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)

        // The computer step disappears while on the first step.
        tour.updateContext(context.copy(hasComputerAlternative = false))
        tour.next()
        assertEquals(InterfaceTourStep.AGENT, tour.state.value.step)
        tour.next()
        assertEquals(InterfaceTourStep.NEW_CONTROLS, tour.state.value.step)

        // Starting new sessions stops being available: advance to Settings.
        tour.updateContext(context.copy(hasComputerAlternative = false, newSessionAvailable = false))
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)
        assertEquals(InterfaceTourDrawer.LEADING, tour.state.value.drawerRequest?.destination)

        // Finish navigation without a selected session: waiting card, no anchors.
        tour.next()
        assertTrue(tour.state.value.isWaitingForConversation)
        assertTrue(tour.state.value.active)
        assertFalse(tour.state.value.canAdvance)
        assertEquals(InterfaceTourStep.TURNS, tour.state.value.step)
        assertTrue(tour.state.value.targetAnchors.isEmpty())

        // Opening a session enters the conversation chapter.
        val live = context.copy(
            hasComputerAlternative = false,
            newSessionAvailable = false,
            liveSessionSelected = true,
        )
        tour.updateContext(live)
        assertFalse(tour.state.value.isWaitingForConversation)
        assertEquals(InterfaceTourStep.TURNS, tour.state.value.step)
        assertEquals(InterfaceTourDrawer.CLOSED, tour.state.value.drawerRequest?.destination)
        assertEquals(
            listOf(InterfaceTourAnchor.SESSION_STATUS, InterfaceTourAnchor.TURN_INDEX_TOGGLE),
            tour.state.value.targetAnchors,
        )

        tour.next()
        assertEquals(InterfaceTourStep.COMPOSER, tour.state.value.step)
        assertEquals(listOf(InterfaceTourAnchor.COMPOSER), tour.state.value.targetAnchors)
        tour.next()
        assertEquals(InterfaceTourStep.COMMANDS, tour.state.value.step)
        assertEquals(listOf(InterfaceTourAnchor.COMMANDS), tour.state.value.targetAnchors)

        // Skills capability disappears while on Commands: skip to the side panel.
        tour.updateContext(live.copy(canUseSkills = false, canAttach = false))
        assertEquals(InterfaceTourStep.SIDE_PANEL, tour.state.value.step)
        assertEquals(listOf(InterfaceTourAnchor.SIDE_PANEL), tour.state.value.targetAnchors)
        assertEquals(InterfaceTourDrawer.TRAILING, tour.state.value.drawerRequest?.destination)
    }

    @Test
    fun `navigation step falls back to sidebar toggle and auto advances when sidebar opens`() {
        val selected = fullContext(liveSession = true, leadingVisible = false)
        val tour = coordinator()
        tour.startNow(selected)
        assertEquals(
            listOf(InterfaceTourAnchor.SIDEBAR_TOGGLE),
            tour.state.value.targetAnchors,
        )
        tour.updateContext(selected.copy(leadingVisible = true))
        assertEquals(InterfaceTourStep.COMPUTER, tour.state.value.step)
        assertEquals(InterfaceTourDrawer.LEADING, tour.state.value.drawerRequest?.destination)

        // A fresh coordinator opening with the sidebar visible targets the list.
        val open = coordinator()
        open.startNow(selected.copy(leadingVisible = true))
        assertEquals(listOf(InterfaceTourAnchor.SESSION_LIST), open.state.value.targetAnchors)

        // Without a session the tour opens the sidebar itself; that requested open
        // must not count as the operator opening it and skip the first step.
        val empty = coordinator()
        empty.startNow(fullContext(liveSession = false, leadingVisible = false))
        assertEquals(InterfaceTourDrawer.LEADING, empty.state.value.drawerRequest?.destination)
        empty.updateContext(fullContext(liveSession = false, leadingVisible = true))
        assertEquals(InterfaceTourStep.NAVIGATION, empty.state.value.step)
        assertEquals(listOf(InterfaceTourAnchor.SESSION_LIST), empty.state.value.targetAnchors)
    }

    @Test
    fun `waiting for a session can be left safely and resumes when one opens`() {
        val tour = coordinator()
        tour.startNow(fullContext(liveSession = false))
        tour.advanceTo(InterfaceTourStep.TURNS)
        assertTrue(tour.state.value.isWaitingForConversation)
        assertFalse(tour.state.value.canAdvance)

        // Back from the waiting card returns to Settings rather than trapping.
        assertTrue(tour.handleBack())
        assertFalse(tour.state.value.isWaitingForConversation)
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)

        tour.next()
        assertTrue(tour.state.value.isWaitingForConversation)
        tour.skipAll()
        assertFalse(tour.state.value.active)
        assertFalse(tour.state.value.isWaitingForConversation)
        assertTrue(tour.state.value.completed)
        assertNull(tour.state.value.step)
    }

    @Test
    fun `restart restores saved navigation step and conversation step`() {
        val navKv = MemoryTourKeyValue()
        val first = coordinator(navKv)
        first.startNow(fullContext(liveSession = true, trailingVisible = true))
        first.next()
        first.next()
        assertEquals(InterfaceTourStep.AGENT, first.state.value.step)
        assertEquals("agent", navKv.values[InterfaceTourStore.KEY_STEP])
        assertEquals("navigation", navKv.values[InterfaceTourStore.KEY_CHAPTER])

        val navRestored = coordinator(navKv)
        assertFalse(navRestored.state.value.active)
        assertEquals(InterfaceTourStep.AGENT, navRestored.state.value.step)
        assertFalse(navRestored.state.value.awaitingConversation)
        navRestored.setHostReady(true)
        navRestored.updateContext(fullContext(liveSession = true, trailingVisible = true))
        assertTrue(navRestored.state.value.autoStartArmed)
        navRestored.onAutoStartDelayElapsed()
        assertTrue(navRestored.state.value.active)
        assertEquals(InterfaceTourStep.AGENT, navRestored.state.value.step)

        val conKv = MemoryTourKeyValue()
        val conversation = coordinator(conKv)
        conversation.startNow(fullContext(liveSession = true, trailingVisible = true))
        conversation.advanceTo(InterfaceTourStep.COMPOSER)
        assertEquals("composer", conKv.values[InterfaceTourStore.KEY_STEP])
        assertEquals("conversation", conKv.values[InterfaceTourStore.KEY_CHAPTER])

        val restored = coordinator(conKv)
        assertFalse(restored.state.value.active)
        assertEquals(InterfaceTourChapter.CONVERSATION, restored.state.value.chapter)
        assertEquals(InterfaceTourStep.COMPOSER, restored.state.value.step)
        assertTrue(restored.state.value.awaitingConversation)
        assertTrue(restored.state.value.isWaitingForConversation)

        restored.setHostReady(true)
        restored.updateContext(fullContext(liveSession = false))
        restored.onAutoStartDelayElapsed()
        assertTrue(restored.state.value.active)
        assertTrue(restored.state.value.isWaitingForConversation)
        assertEquals(InterfaceTourStep.COMPOSER, restored.state.value.step)

        restored.updateContext(fullContext(liveSession = true))
        assertFalse(restored.state.value.isWaitingForConversation)
        assertTrue(restored.state.value.active)
        assertEquals(InterfaceTourStep.COMPOSER, restored.state.value.step)
    }

    @Test
    fun `finish and skip persist completion and clear the saved step`() {
        val finishKv = MemoryTourKeyValue()
        val tour = coordinator(finishKv)
        tour.startNow(fullContext(liveSession = true, trailingVisible = true))
        var guard = 0
        while (tour.state.value.active && guard++ < 32) tour.next()
        assertFalse(tour.state.value.active)
        assertTrue(tour.state.value.completed)
        assertFalse(tour.state.value.manualReplay)
        assertNull(tour.state.value.step)
        assertEquals(InterfaceTourChapter.NAVIGATION, tour.state.value.chapter)
        assertEquals(true, finishKv.values[InterfaceTourStore.KEY_COMPLETED])
        assertEquals(false, finishKv.values[InterfaceTourStore.KEY_MANUAL_REPLAY])
        assertEquals("navigation", finishKv.values[InterfaceTourStore.KEY_CHAPTER])
        assertFalse(InterfaceTourStore.KEY_STEP in finishKv.values)

        val nextLaunch = coordinator(finishKv)
        assertTrue(nextLaunch.state.value.completed)
        nextLaunch.setHostReady(true)
        nextLaunch.updateContext(fullContext(liveSession = true))
        assertFalse(nextLaunch.state.value.shouldAutomaticallyStart)
        assertFalse(nextLaunch.state.value.autoStartArmed)
        nextLaunch.onAutoStartDelayElapsed()
        assertFalse(nextLaunch.state.value.active)

        val skipKv = MemoryTourKeyValue()
        val skipped = coordinator(skipKv)
        skipped.startNow(fullContext())
        skipped.next()
        skipped.skipAll()
        assertTrue(skipped.state.value.completed)
        assertFalse(skipped.state.value.active)
        assertNull(skipped.state.value.step)
        assertEquals(true, skipKv.values[InterfaceTourStore.KEY_COMPLETED])
        assertFalse(InterfaceTourStore.KEY_STEP in skipKv.values)
    }

    @Test
    fun `request replay resets completion and plays once after the dialog closes`() {
        val kv = MemoryTourKeyValue()
        val tour = coordinator(kv)
        tour.startNow(fullContext())
        tour.skipAll()
        assertTrue(tour.state.value.completed)

        // About is still closing (settings blocker still held) when replay is asked.
        tour.setBlocker(InterfaceTourBlocker.SETTINGS, true)
        tour.requestReplay()
        assertFalse(tour.state.value.completed)
        assertTrue(tour.state.value.manualReplay)
        assertFalse(tour.state.value.active)
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)
        assertEquals(InterfaceTourChapter.NAVIGATION, tour.state.value.chapter)
        assertFalse(tour.state.value.shouldAutomaticallyStart)
        assertEquals(false, kv.values[InterfaceTourStore.KEY_COMPLETED])
        assertEquals(true, kv.values[InterfaceTourStore.KEY_MANUAL_REPLAY])
        assertEquals("navigation", kv.values[InterfaceTourStore.KEY_STEP])

        tour.setBlocker(InterfaceTourBlocker.SETTINGS, false)
        assertTrue(tour.state.value.autoStartArmed)
        tour.onAutoStartDelayElapsed()
        assertTrue(tour.state.value.active)
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)

        tour.finish()
        assertEquals(true, kv.values[InterfaceTourStore.KEY_COMPLETED])
        assertFalse(tour.state.value.manualReplay)
        val relaunch = coordinator(kv)
        relaunch.setHostReady(true)
        relaunch.updateContext(fullContext())
        assertFalse(relaunch.state.value.shouldAutomaticallyStart)
        relaunch.onAutoStartDelayElapsed()
        assertFalse(relaunch.state.value.active)
    }

    @Test
    fun `unrelated cleared blockers never leave phantom blockers behind`() {
        val tour = coordinator()
        tour.setBlocker(InterfaceTourBlocker.PICKER, false)
        tour.setBlocker(InterfaceTourBlocker.SESSION_POPOVER, false)
        assertTrue(tour.state.value.blockers.isEmpty())

        tour.setBlocker(InterfaceTourBlocker.SETTINGS, true)
        assertEquals(setOf(InterfaceTourBlocker.SETTINGS), tour.state.value.blockers)

        tour.setBlocker(InterfaceTourBlocker.SETTINGS, false)
        assertTrue(tour.state.value.blockers.isEmpty())
    }

    @Test
    fun `system back steps backwards and exits from the first step`() {
        val tour = coordinator()
        assertFalse(tour.handleBack())
        tour.startNow(fullContext())
        tour.next()
        tour.next()
        tour.next()
        assertEquals(InterfaceTourStep.NEW_CONTROLS, tour.state.value.step)

        assertTrue(tour.handleBack())
        assertEquals(InterfaceTourStep.AGENT, tour.state.value.step)
        assertTrue(tour.state.value.active)
        assertTrue(tour.handleBack())
        assertEquals(InterfaceTourStep.COMPUTER, tour.state.value.step)
        assertTrue(tour.handleBack())
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)

        assertTrue(tour.handleBack())
        assertFalse(tour.state.value.active)
        assertTrue(tour.state.value.completed)
        assertNull(tour.state.value.step)
    }

    @Test
    fun `unknown persisted values degrade safely and malformed types read as defaults`() {
        assertEquals("mizar.interfaceTour.completed", InterfaceTourStore.KEY_COMPLETED)
        assertEquals("mizar.interfaceTour.step", InterfaceTourStore.KEY_STEP)
        assertEquals("mizar.interfaceTour.chapter", InterfaceTourStore.KEY_CHAPTER)
        assertEquals("mizar.interfaceTour.manualReplay", InterfaceTourStore.KEY_MANUAL_REPLAY)

        val kv = MemoryTourKeyValue(
            mutableMapOf(
                InterfaceTourStore.KEY_COMPLETED to "not-a-boolean",
                InterfaceTourStore.KEY_MANUAL_REPLAY to 42,
                InterfaceTourStore.KEY_CHAPTER to "bogus",
                InterfaceTourStore.KEY_STEP to "bogus",
            ),
        )
        val snapshot = InterfaceTourStore(kv).load()
        assertFalse(snapshot.completed)
        assertFalse(snapshot.manualReplay)
        assertEquals(InterfaceTourChapter.NAVIGATION, snapshot.chapter)
        assertNull(snapshot.step)

        val tour = coordinator(kv)
        assertFalse(tour.state.value.completed)
        assertNull(tour.state.value.step)

        val stepWins = MemoryTourKeyValue(
            mutableMapOf(
                InterfaceTourStore.KEY_CHAPTER to "bogus",
                InterfaceTourStore.KEY_STEP to "composer",
            ),
        )
        val restored = InterfaceTourStore(stepWins).load()
        assertEquals(InterfaceTourChapter.CONVERSATION, restored.chapter)
        assertEquals(InterfaceTourStep.COMPOSER, restored.step)
    }

    @Test
    fun `reduce motion chooses snap geometry and no spring`() {
        val normal = interfaceTourMotion(reduceMotion = false)
        assertTrue(normal.usesSpring)
        assertEquals(320, normal.geometryDurationMillis)
        assertEquals(220, normal.fadeDurationMillis)

        val reduced = interfaceTourMotion(reduceMotion = true)
        assertFalse(reduced.usesSpring)
        assertEquals(0, reduced.geometryDurationMillis)
        assertEquals(0, reduced.fadeDurationMillis)
    }

    @Test
    fun `anchor bounds must have their centre on screen`() {
        val container = InterfaceTourBounds(0f, 0f, 100f, 200f)
        val visible = InterfaceTourBounds(10f, 20f, 60f, 80f)
        assertTrue(visible.isOnScreen(container))

        val offscreen = InterfaceTourBounds(120f, 20f, 160f, 80f)
        assertFalse(offscreen.isOnScreen(container))

        // Padding can still overlap the edge while the centre has left the screen.
        val mostlyOffscreen = InterfaceTourBounds(-90f, 20f, 10f, 80f)
        assertFalse(mostlyOffscreen.isOnScreen(container))

        val zero = InterfaceTourBounds(10f, 10f, 10f, 30f)
        assertFalse(zero.isOnScreen(container))
    }

    @Test
    fun `drawer requests follow chapter steps and closing finishes the tour`() {
        val tour = coordinator()
        tour.startNow(fullContext(liveSession = true, trailingVisible = false))
        assertEquals(null, tour.state.value.drawerRequest)

        tour.next()
        assertEquals(InterfaceTourStep.COMPUTER, tour.state.value.step)
        assertEquals(InterfaceTourDrawer.LEADING, tour.state.value.drawerRequest?.destination)
        val firstId = tour.state.value.drawerRequest?.id

        tour.advanceTo(InterfaceTourStep.TURNS)
        assertEquals(InterfaceTourDrawer.CLOSED, tour.state.value.drawerRequest?.destination)
        assertNotNull(tour.state.value.drawerRequest)
        assertTrue((tour.state.value.drawerRequest?.id ?: 0L) > (firstId ?: 0L))

        tour.advanceTo(InterfaceTourStep.SIDE_PANEL)
        assertEquals(InterfaceTourDrawer.TRAILING, tour.state.value.drawerRequest?.destination)
        val panelId = tour.state.value.drawerRequest?.id

        // Still waiting for the drawer to come out: Next asks again, then finishes.
        tour.updateContext(fullContext(liveSession = true, trailingVisible = false))
        tour.next()
        assertTrue((tour.state.value.drawerRequest?.id ?: 0L) > (panelId ?: 0L))
        tour.updateContext(fullContext(liveSession = true, trailingVisible = true))
        tour.next()
        assertFalse(tour.state.value.active)
        assertTrue(tour.state.value.completed)
        assertEquals(InterfaceTourDrawer.CLOSED, tour.state.value.drawerRequest?.destination)
    }
}
