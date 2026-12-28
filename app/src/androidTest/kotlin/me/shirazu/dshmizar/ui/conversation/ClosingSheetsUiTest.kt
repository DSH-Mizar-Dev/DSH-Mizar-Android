package me.shirazu.dshmizar.ui.conversation

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.shirazu.dshmizar.HostToolsUiState
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.domain.HostFeatureSupport
import me.shirazu.dshmizar.ui.MizarTheme
import me.shirazu.mizar.kit.AgentSkill
import me.shirazu.mizar.kit.AgentSkillCatalog
import me.shirazu.mizar.kit.ModelCatalog
import me.shirazu.mizar.kit.ModelOption
import me.shirazu.mizar.kit.ModelSelection
import me.shirazu.mizar.kit.ProviderGroup
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Closing-parity behaviour for the model picker failure state and the skill engine
 * filter in the command palette. Rendered through the real sheet contents with a
 * plain [UiState]; no view model, socket or host is involved.
 */
@RunWith(AndroidJUnit4::class)
class ClosingSheetsUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun skill(
        id: String,
        name: String,
        description: String,
        engine: String,
    ): AgentSkill = AgentSkill(
        id = id,
        name = name,
        description = description,
        fingerprint = "fp-$id",
        engine = engine,
    )

    private fun commandState(skills: List<AgentSkill>): UiState = UiState(
        hostTools = HostToolsUiState(
            hostId = "host-1",
            sessionId = "session-1",
            connected = true,
            skills = AgentSkillCatalog(
                hostId = "host-1",
                scannedAt = 1L,
                complete = true,
                skills = skills,
            ),
            skillSupport = HostFeatureSupport.SUPPORTED,
            skillsLoading = false,
        ),
    )

    private fun renderCommands(
        skills: List<AgentSkill>,
        onCommand: (String) -> Unit = {},
    ) {
        val state = commandState(skills)
        rule.setContent {
            MizarTheme {
                CommandContent(
                    state = state,
                    attachmentsEnabled = false,
                    onPickPhoto = {},
                    onPickFile = {},
                    onCommand = onCommand,
                )
            }
        }
    }

    @Test
    fun modelCatalogFailureShowsErrorCopyAndRetryCallback() {
        val failure = "Couldn't load models from the computer."
        var retries = 0
        rule.setContent {
            MizarTheme {
                ModelPickerContent(
                    state = UiState(modelCatalog = null, modelCatalogError = failure),
                    onChoose = {},
                    onRetry = { retries += 1 },
                )
            }
        }

        rule.onNodeWithTag("model.catalog.error").assertIsDisplayed()
        rule.onNodeWithTag("model.catalog.error").assertTextEquals(failure)
        rule.onNodeWithText(failure).assertIsDisplayed()
        rule.onNodeWithTag("model.catalog.retry").assertIsDisplayed()
        rule.onNodeWithText(text(R.string.model_catalog_retry)).assertIsDisplayed()

        rule.onNodeWithTag("model.catalog.retry").performClick()
        rule.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun modelCatalogPresentHidesFailureState() {
        var retries = 0
        val catalog = ModelCatalog(
            defaultSelection = ModelSelection("deepseek", "deepseek-v4.1-pro"),
            providers = listOf(
                ProviderGroup(
                    id = "deepseek",
                    name = "DeepSeek",
                    models = listOf(
                        ModelOption(
                            id = "deepseek-v4.1-pro",
                            name = "DeepSeek V4.1 Pro",
                        ),
                    ),
                ),
            ),
        )
        rule.setContent {
            MizarTheme {
                ModelPickerContent(
                    state = UiState(
                        modelCatalog = catalog,
                        modelCatalogError = "stale failure",
                    ),
                    onChoose = {},
                    onRetry = { retries += 1 },
                )
            }
        }

        rule.onAllNodesWithTag("model.catalog.error").assertCountEquals(0)
        rule.onAllNodesWithTag("model.catalog.retry").assertCountEquals(0)
        rule.onAllNodesWithText("stale failure").assertCountEquals(0)
        rule.onNodeWithText("DEEPSEEK").assertExists()
        rule.onNodeWithText("DeepSeek V4.1 Pro").assertExists()
        rule.runOnIdle { assertEquals(0, retries) }
    }

    @Test
    fun skillEngineFilterNarrowsRowsAndCombinesWithSearch() {
        val review = skill("dsh-review", "Review changes", "Review the diff", "dsh")
        val lint = skill("claude-lint", "Lint code", "Check style", "claude")
        val tests = skill("claude-test", "Write tests", "Add coverage", "claude")
        renderCommands(listOf(review, lint, tests))

        rule.onNodeWithTag("skill.engine.all").assertIsDisplayed()
        rule.onNodeWithTag("skill.engine.dsh").assertIsDisplayed()
        rule.onNodeWithTag("skill.engine.claude").assertIsDisplayed()
        rule.onNodeWithText(text(R.string.skill_filter_all)).assertIsDisplayed()
        rule.onNodeWithText("DSH").assertIsDisplayed()
        rule.onNodeWithText("Claude").assertIsDisplayed()
        rule.onNodeWithText("Review changes").assertIsDisplayed()
        rule.onNodeWithText("Lint code").assertIsDisplayed()
        rule.onNodeWithText("Write tests").assertIsDisplayed()

        rule.onNodeWithTag("skill.engine.dsh").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithText("Review changes").assertIsDisplayed()
        rule.onAllNodesWithText("Lint code").assertCountEquals(0)
        rule.onAllNodesWithText("Write tests").assertCountEquals(0)

        // Search stacks on top of the selected engine: "lint" belongs to Claude,
        // so the DSH selection leaves an explained empty state.
        rule.onNode(hasSetTextAction()).performTextInput("lint")
        rule.onNodeWithText(text(R.string.skill_filter_empty)).assertIsDisplayed()
        rule.onAllNodesWithText("Review changes").assertCountEquals(0)
        rule.onAllNodesWithText("Lint code").assertCountEquals(0)

        rule.onNodeWithTag("skill.engine.all").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithText("Lint code").assertIsDisplayed()
        rule.onAllNodesWithText("Review changes").assertCountEquals(0)
        rule.onAllNodesWithText("Write tests").assertCountEquals(0)

        rule.onNodeWithTag("skill.engine.claude").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithText("Lint code").assertIsDisplayed()
        rule.onAllNodesWithText("Write tests").assertCountEquals(0)

        rule.onNode(hasSetTextAction()).performTextClearance()
        rule.onNodeWithText("Lint code").assertIsDisplayed()
        rule.onNodeWithText("Write tests").assertIsDisplayed()
        rule.onAllNodesWithText("Review changes").assertCountEquals(0)
    }

    @Test
    fun singleEngineHidesFilterChips() {
        renderCommands(
            listOf(
                skill("dsh-one", "One skill", "First", "dsh"),
                skill("dsh-two", "Two skill", "Second", "DSH"),
            ),
        )

        rule.onNodeWithText("One skill").assertIsDisplayed()
        rule.onNodeWithText("Two skill").assertIsDisplayed()
        rule.onAllNodesWithTag("skill.engine.all").assertCountEquals(0)
        rule.onAllNodesWithTag("skill.engine.dsh").assertCountEquals(0)
    }

    @Test
    fun supportedEmptySkillCatalogShowsEmptyCopyWithoutFilter() {
        renderCommands(emptyList())

        rule.onNodeWithText(text(R.string.host_skill_none)).assertIsDisplayed()
        rule.onAllNodesWithTag("skill.engine.all").assertCountEquals(0)
        rule.onAllNodesWithTag("skill.engine.dsh").assertCountEquals(0)
    }
}
