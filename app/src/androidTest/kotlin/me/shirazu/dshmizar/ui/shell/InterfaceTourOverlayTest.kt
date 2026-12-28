package me.shirazu.dshmizar.ui.shell

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.domain.InterfaceTourAnchor
import me.shirazu.dshmizar.domain.InterfaceTourBounds
import me.shirazu.dshmizar.domain.InterfaceTourChapter
import me.shirazu.dshmizar.domain.InterfaceTourContext
import me.shirazu.dshmizar.domain.InterfaceTourCoordinator
import me.shirazu.dshmizar.domain.InterfaceTourKeyValue
import me.shirazu.dshmizar.domain.InterfaceTourStep
import me.shirazu.dshmizar.domain.InterfaceTourStore
import me.shirazu.dshmizar.ui.MizarTheme
import me.shirazu.dshmizar.ui.design.LocalReduceMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The interface tour overlay against a real [InterfaceTourCoordinator] and the real
 * [InterfaceTourAnchorRegistry]/[interfaceTourAnchor] measurement path.
 *
 * No view model, shell or host is involved: the test supplies the same composition
 * locals RootScreen does and drives the coordinator through its public state machine.
 */
@RunWith(AndroidJUnit4::class)
class InterfaceTourOverlayTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private class MemoryTourKeyValue : InterfaceTourKeyValue {
        val values = mutableMapOf<String, Any?>()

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

    private fun tourContext(
        liveSessionSelected: Boolean = false,
        leadingVisible: Boolean = false,
        trailingVisible: Boolean = true,
    ) = InterfaceTourContext(
        liveSessionSelected = liveSessionSelected,
        isConnected = true,
        hasComputerAlternative = false,
        hasAgentAlternative = false,
        newSessionAvailable = false,
        canAttach = false,
        canUseSkills = false,
        hasTurns = liveSessionSelected,
        leadingVisible = leadingVisible,
        trailingVisible = trailingVisible,
        compact = true,
        drawersMoving = false,
    )

    private fun activeCoordinator(
        kv: MemoryTourKeyValue = MemoryTourKeyValue(),
        context: InterfaceTourContext = tourContext(liveSessionSelected = true),
    ): Pair<InterfaceTourCoordinator, InterfaceTourStore> {
        val store = InterfaceTourStore(kv)
        val tour = InterfaceTourCoordinator(store)
        tour.setHostReady(true)
        tour.updateContext(context)
        assertTrue("fresh coordinator arms automatic start", tour.state.value.autoStartArmed)
        tour.onAutoStartDelayElapsed()
        assertTrue("tour is active after delay", tour.state.value.active)
        return tour to store
    }

    @Composable
    private fun TourTestFrame(reduceMotion: Boolean, content: @Composable () -> Unit) {
        val lifecycleOwner = LocalLifecycleOwner.current
        val backOwner = lifecycleOwner as? OnBackPressedDispatcherOwner
            ?: remember(lifecycleOwner) {
                object : OnBackPressedDispatcherOwner {
                    override val onBackPressedDispatcher = OnBackPressedDispatcher()
                    override val lifecycle: Lifecycle get() = lifecycleOwner.lifecycle
                }
            }
        val resultOwner = lifecycleOwner as? ComponentActivity
            ?: error("interface tour test host is not a ComponentActivity")
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides resultOwner,
            LocalOnBackPressedDispatcherOwner provides backOwner,
        ) {
            MizarTheme {
                // MizarTheme installs the system setting; an inner provider pins it.
                CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
                    content()
                }
            }
        }
    }

    /** Real anchors at the top of the screen so every step has a visible target. */
    @Composable
    private fun AnchorStrip() {
        Row(
            modifier = Modifier.padding(start = 24.dp, top = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (anchor in listOf(
                InterfaceTourAnchor.SIDEBAR_TOGGLE,
                InterfaceTourAnchor.SETTINGS,
                InterfaceTourAnchor.SESSION_STATUS,
                InterfaceTourAnchor.TURN_INDEX_TOGGLE,
                InterfaceTourAnchor.COMPOSER,
                InterfaceTourAnchor.COMMANDS,
                InterfaceTourAnchor.SIDE_PANEL,
            )) {
                Box(Modifier.size(8.dp).interfaceTourAnchor(anchor))
            }
        }
    }

    private fun renderTour(
        tour: InterfaceTourCoordinator,
        registry: InterfaceTourAnchorRegistry = InterfaceTourAnchorRegistry(),
        reduceMotion: Boolean = false,
        anchors: Boolean = true,
    ) {
        rule.setContent {
            TourTestFrame(reduceMotion = reduceMotion) {
                CompositionLocalProvider(
                    LocalInterfaceTourCoordinator provides tour,
                    LocalInterfaceTourAnchorRegistry provides registry,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        if (anchors) AnchorStrip()
                        InterfaceTourOverlay(tour = tour)
                    }
                }
            }
        }
    }

    @Test
    fun cardShowsTitleMessageProgressAndTestTags() {
        val (tour, _) = activeCoordinator(context = tourContext(liveSessionSelected = true))
        renderTour(tour)

        rule.onNodeWithTag("interfaceTour.card").assertIsDisplayed()
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_navigation))
        rule.onNodeWithTag("interfaceTour.message")
            .assertTextEquals(text(R.string.interface_tour_message_navigation_closed))
        rule.onNodeWithText(text(R.string.interface_tour_chapter_navigation)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.interface_tour_progress, 1, 2)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.interface_tour_next)).assertIsDisplayed()
        rule.onNodeWithTag("interfaceTour.next").assertIsDisplayed().assertIsEnabled()
        rule.onNodeWithTag("interfaceTour.previous").assertIsDisplayed().assertIsNotEnabled()
        rule.onNodeWithTag("interfaceTour.skip").assertIsDisplayed()
        rule.onNodeWithText(text(R.string.interface_tour_skip)).assertIsDisplayed()
    }

    @Test
    fun nextPreviousAdvanceRetreatAndFinishPersistCompletion() {
        val kv = MemoryTourKeyValue()
        val (tour, store) = activeCoordinator(kv, tourContext(liveSessionSelected = true))
        renderTour(tour)

        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)

        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_settings))
        rule.onNodeWithText(text(R.string.interface_tour_progress, 2, 2)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.interface_tour_continue)).assertIsDisplayed()

        rule.onNodeWithTag("interfaceTour.previous").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_navigation))

        // Navigation chapter ends into the conversation chapter.
        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourChapter.CONVERSATION, tour.state.value.chapter)
        assertEquals(InterfaceTourStep.TURNS, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_turns))
        rule.onNodeWithTag("interfaceTour.message")
            .assertTextEquals(text(R.string.interface_tour_message_turns_compact))
        rule.onNodeWithText(text(R.string.interface_tour_progress, 1, 3)).assertIsDisplayed()

        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.COMPOSER, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_composer))
        rule.onNodeWithText(text(R.string.interface_tour_progress, 2, 3)).assertIsDisplayed()

        rule.onNodeWithTag("interfaceTour.previous").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.TURNS, tour.state.value.step)

        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.SIDE_PANEL, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_side_panel))
        rule.onNodeWithText(text(R.string.interface_tour_progress, 3, 3)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.interface_tour_done)).assertIsDisplayed()

        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertFalse(tour.state.value.active)
        assertTrue(tour.state.value.completed)
        rule.onNodeWithTag("interfaceTour.card").assertDoesNotExist()

        val saved = store.load()
        assertTrue(saved.completed)
        assertFalse(saved.manualReplay)
        assertNull(saved.step)
        assertEquals(true, kv.values[InterfaceTourStore.KEY_COMPLETED])
        assertNull(kv.values[InterfaceTourStore.KEY_STEP])

        val restored = InterfaceTourCoordinator(store)
        assertTrue(restored.state.value.completed)
        assertFalse(restored.state.value.active)
    }

    @Test
    fun skipEndsTourAndPersistsCompletion() {
        val kv = MemoryTourKeyValue()
        val (tour, store) = activeCoordinator(kv, tourContext(liveSessionSelected = true))
        renderTour(tour)

        rule.onNodeWithTag("interfaceTour.skip").performClick()
        rule.waitForIdle()

        assertFalse(tour.state.value.active)
        assertTrue(tour.state.value.completed)
        rule.onNodeWithTag("interfaceTour.card").assertDoesNotExist()
        val saved = store.load()
        assertTrue(saved.completed)
        assertNull(saved.step)
        assertEquals(true, kv.values[InterfaceTourStore.KEY_COMPLETED])
    }

    @Test
    fun waitingCardShowsWithoutNextAndPreviousReturnsToSettings() {
        val (tour, _) = activeCoordinator(context = tourContext(liveSessionSelected = false))
        renderTour(tour)

        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_navigation))
        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()

        assertEquals(InterfaceTourStep.TURNS, tour.state.value.step)
        assertTrue(tour.state.value.isWaitingForConversation)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_waiting_title))
        rule.onNodeWithTag("interfaceTour.message")
            .assertTextEquals(text(R.string.interface_tour_waiting_message))
        rule.onNodeWithText(text(R.string.interface_tour_chapter_conversation)).assertIsDisplayed()
        rule.onAllNodesWithTag("interfaceTour.next").assertCountEquals(0)
        rule.onAllNodesWithText(text(R.string.interface_tour_progress, 2, 2)).assertCountEquals(0)

        rule.onNodeWithTag("interfaceTour.previous").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_settings))
        rule.onNodeWithText(text(R.string.interface_tour_progress, 2, 2)).assertIsDisplayed()
    }

    @Test
    fun missingAndOffscreenAnchorsDoNotShowGhostCard() {
        val registry = InterfaceTourAnchorRegistry()
        val (tour, _) = activeCoordinator(context = tourContext(liveSessionSelected = false))
        renderTour(tour, registry = registry, anchors = false)

        rule.onNodeWithTag("interfaceTour.card").assertDoesNotExist()
        rule.onNodeWithTag("interfaceTour.title").assertDoesNotExist()
        rule.onNodeWithTag("interfaceTour.next").assertDoesNotExist()
        rule.onNodeWithTag("interfaceTour.previous").assertDoesNotExist()
        rule.onNodeWithTag("interfaceTour.skip").assertDoesNotExist()

        rule.runOnIdle {
            registry.update(
                InterfaceTourAnchor.SIDEBAR_TOGGLE,
                "bounds",
                InterfaceTourBounds(-6000f, -6000f, -5800f, -5800f),
            )
        }
        rule.waitForIdle()
        rule.onNodeWithTag("interfaceTour.card").assertDoesNotExist()

        // A fake on-screen rectangle is enough for the overlay to surface the card.
        rule.runOnIdle {
            registry.update(
                InterfaceTourAnchor.SIDEBAR_TOGGLE,
                "bounds",
                InterfaceTourBounds(48f, 96f, 248f, 176f),
            )
        }
        rule.waitForIdle()
        rule.onNodeWithTag("interfaceTour.card").assertExists()
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_navigation))

        rule.runOnIdle {
            registry.remove(InterfaceTourAnchor.SIDEBAR_TOGGLE, "bounds")
        }
        rule.waitForIdle()
        rule.onNodeWithTag("interfaceTour.card").assertDoesNotExist()
    }

    @Test
    fun anchorModifierRegistersBoundsAndOverlayKeepsUnderlyingTouchLive() {
        val registry = InterfaceTourAnchorRegistry()
        var clicked = 0
        val (tour, _) = activeCoordinator(context = tourContext(liveSessionSelected = true))
        tour.next()
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)

        rule.setContent {
            TourTestFrame(reduceMotion = true) {
                CompositionLocalProvider(
                    LocalInterfaceTourCoordinator provides tour,
                    LocalInterfaceTourAnchorRegistry provides registry,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .padding(start = 24.dp, top = 24.dp)
                                .size(120.dp, 48.dp)
                                .interfaceTourAnchor(InterfaceTourAnchor.SETTINGS),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("under.test")
                                    .clickable { clicked += 1 },
                            )
                        }
                        InterfaceTourOverlay(tour = tour)
                    }
                }
            }
        }

        rule.waitForIdle()
        rule.onNodeWithTag("interfaceTour.anchor.settings").assertExists()
        rule.onNodeWithTag("interfaceTour.card").assertIsDisplayed()
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_settings))

        // The scrim canvas has no pointer input, so a real touch at the highlighted
        // control still reaches the control underneath.
        rule.onNodeWithTag("under.test").performTouchInput { click() }
        rule.waitForIdle()
        assertEquals(1, clicked)
    }

    @Test
    fun reduceMotionKeepsTourOperable() {
        val (tour, _) = activeCoordinator(context = tourContext(liveSessionSelected = true))
        renderTour(tour, reduceMotion = true)

        rule.onNodeWithTag("interfaceTour.card").assertIsDisplayed()
        rule.onNodeWithTag("interfaceTour.next").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.SETTINGS, tour.state.value.step)
        rule.onNodeWithTag("interfaceTour.title")
            .assertTextEquals(text(R.string.interface_tour_title_settings))

        rule.onNodeWithTag("interfaceTour.previous").performClick()
        rule.waitForIdle()
        assertEquals(InterfaceTourStep.NAVIGATION, tour.state.value.step)

        rule.onNodeWithTag("interfaceTour.skip").performClick()
        rule.waitForIdle()
        assertTrue(tour.state.value.completed)
    }
}
