package me.shirazu.dshmizar.ui.conversation

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.domain.InterfaceTourAnchor
import me.shirazu.dshmizar.snapshot.SnapshotFixtures
import me.shirazu.dshmizar.ui.MizarTheme
import me.shirazu.dshmizar.ui.design.LocalReduceMotion
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The archived-session read-only state on the real [SessionScreen].
 *
 * The screen is given the same plain [me.shirazu.dshmizar.UiState] snapshot fixtures
 * already use and an unstarted AppViewModel, so no host or socket is touched.
 */
@RunWith(AndroidJUnit4::class)
class ArchivedSessionUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    @Composable
    private fun SessionTestFrame(content: @Composable () -> Unit) {
        val lifecycleOwner = LocalLifecycleOwner.current
        val backOwner = lifecycleOwner as? OnBackPressedDispatcherOwner
            ?: remember(lifecycleOwner) {
                object : OnBackPressedDispatcherOwner {
                    override val onBackPressedDispatcher = OnBackPressedDispatcher()
                    override val lifecycle: Lifecycle get() = lifecycleOwner.lifecycle
                }
            }
        val resultOwner = lifecycleOwner as? ComponentActivity
            ?: error("session test host is not a ComponentActivity")
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides resultOwner,
            LocalOnBackPressedDispatcherOwner provides backOwner,
        ) {
            MizarTheme {
                CompositionLocalProvider(LocalReduceMotion provides true) {
                    content()
                }
            }
        }
    }

    @Test
    fun archivedSessionShowsReadOnlyNoticeAndHidesComposer() {
        val state = SnapshotFixtures.sessionState().copy(selectedSessionArchived = true)
        rule.setContent {
            SessionTestFrame {
                SessionScreen(model = SnapshotFixtures.model, state = state)
            }
        }

        rule.onNodeWithTag("session.historicalStats").assertIsDisplayed()
        rule.onNodeWithText(text(R.string.session_archived_readonly)).assertIsDisplayed()
        rule.onAllNodesWithTag(InterfaceTourAnchor.COMPOSER.testTag).assertCountEquals(0)
        rule.onAllNodesWithTag(InterfaceTourAnchor.COMPOSER_SEND.testTag).assertCountEquals(0)
        rule.onAllNodesWithTag(InterfaceTourAnchor.COMMANDS.testTag).assertCountEquals(0)
        rule.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        rule.onAllNodesWithText(text(R.string.composer_hint)).assertCountEquals(0)
    }

    @Test
    fun liveSessionShowsComposerWithoutReadOnlyNotice() {
        val state = SnapshotFixtures.sessionState().copy(selectedSessionArchived = false)
        rule.setContent {
            SessionTestFrame {
                SessionScreen(model = SnapshotFixtures.model, state = state)
            }
        }

        rule.onAllNodesWithTag("session.historicalStats").assertCountEquals(0)
        rule.onNodeWithTag(InterfaceTourAnchor.COMPOSER.testTag).assertExists()
        rule.onNodeWithTag(InterfaceTourAnchor.COMPOSER_SEND.testTag, useUnmergedTree = true).assertExists()
        rule.onNodeWithText(text(R.string.composer_hint)).assertExists()
    }
}
