package me.shirazu.dshmizar.snapshot

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.LocalMizarDark
import me.shirazu.dshmizar.ui.conversation.BackgroundTasksCard
import me.shirazu.dshmizar.ui.conversation.CodeLine
import me.shirazu.dshmizar.ui.conversation.CodeSyntaxLanguage
import me.shirazu.dshmizar.ui.conversation.CodeTokenKind
import me.shirazu.dshmizar.ui.conversation.ConversationList
import me.shirazu.dshmizar.ui.conversation.SessionFilesPanel
import me.shirazu.dshmizar.ui.conversation.SessionStatusSurface
import me.shirazu.dshmizar.ui.conversation.SourceSyntaxHighlighter
import me.shirazu.dshmizar.ui.design.Corner
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.TimeZone

/**
 * Visual baselines for the 2026-12 Android parity surfaces.
 *
 * All four scenes render the real production composables in the pinned
 * [SnapshotPage]/[SnapshotCrop] environment (density 2, fontScale 1, en-US,
 * light, Reduce Motion, fixed 390/440 dp width and 844 dp height where a page
 * is drawn). Every clock value is passed in from [ParitySnapshotFixtures];
 * nothing here reads the wall clock, a network or the keyboard.
 */
@RunWith(AndroidJUnit4::class)
class ParitySnapshotTest {

    @get:Rule
    val rule = createComposeRule()

    companion object {
        private var savedLocale: Locale? = null
        private var savedTimeZone: TimeZone? = null

        @JvmStatic
        @BeforeClass
        fun pinFormatting() {
            savedLocale = Locale.getDefault()
            savedTimeZone = TimeZone.getDefault()
            Locale.setDefault(Locale.US)
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        }

        @JvmStatic
        @AfterClass
        fun restoreFormatting() {
            savedLocale?.let(Locale::setDefault)
            savedTimeZone?.let(TimeZone::setDefault)
        }
    }

    // ── 1. narrative conversation ───────────────────────────────────────────

    /**
     * The narrative transcript: a user prompt, the model/effort notice rule, a
     * completed process row with its expanded drawer and final Markdown answer,
     * then a running process row with its expanded active drawer and streamed
     * (non-final) answer.
     */
    @Test
    fun theNarrativeSessionMatchesItsGolden() {
        val state = ParitySnapshotFixtures.narrativeConversationState()
        rule.setContent {
            SnapshotPage {
                ConversationList(
                    state = state,
                    listState = rememberLazyListState(),
                    now = ParitySnapshotFixtures.FIXED_NOW,
                    onLoadOlder = {},
                    onCopy = {},
                    onRetry = {},
                    narrative = state.narrative,
                    provenance = state.provenance,
                    notices = state.notices,
                    initialExpanded = true,
                )
            }
        }
        rule.captureSnapshot("narrative-session")
    }

    // ── 2. session files page ───────────────────────────────────────────────

    /**
     * The Files page: all four filter pills with counts, the outputs card with a
     * delivered+modified merged row, a delivered-only row and a modified-only
     * row (with Git diff shortcuts), then five preview-history rows including a
     * cached entry.
     *
     * 440 dp keeps every filter pill and its count visible without scrolling the
     * horizontal chip row; the fixed height is still the 844 dp page frame.
     */
    @Test
    fun theSessionFilesPageMatchesItsGolden() {
        val snapshot = ParitySnapshotFixtures.sessionFilesSnapshot()
        rule.setContent {
            SnapshotPage(width = 440.dp) {
                SessionFilesPanel(
                    snapshot = snapshot,
                    gitEntries = ParitySnapshotFixtures.sessionFilesGitEntries(),
                    workspaceGit = ParitySnapshotFixtures.sessionFilesWorkspaceGit(),
                    workspaceRoot = ParitySnapshotFixtures.WORKSPACE_ROOT,
                    previewUnlocked = true,
                    now = ParitySnapshotFixtures.FIXED_NOW,
                )
            }
        }
        rule.captureSnapshot("session-files")
    }

    // ── 3. top status surface ───────────────────────────────────────────────

    /**
     * The top status surface in two fixed dock states, plus the background-task
     * card on its own:
     *
     *  - all seven capsule families present with the Git detail card expanded;
     *  - a delegated session with the Remote peek row and its detail card open,
     *    beside the finished-task capsule;
     *  - the Background tasks card with settled rows only (no one-second ticker).
     */
    @Test
    fun theSessionStatusSurfaceMatchesItsGolden() {
        rule.setContent {
            SnapshotCrop {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SessionStatusSurface(
                        dock = ParitySnapshotFixtures.statusGitDock(),
                        onDockAction = {},
                        interactions = ParitySnapshotFixtures.statusInteractions(),
                        goalPlan = ParitySnapshotFixtures.statusGoalPlan(),
                        workspaceGit = ParitySnapshotFixtures.statusWorkspaceGit(),
                        gitCard = ParitySnapshotFixtures.statusGitCard(),
                        localSubagents = listOf(ParitySnapshotFixtures.statusLocalSubagent()),
                        subagentTitles = mapOf("session-subagent" to "Inspect pairing parser"),
                        backgroundTasks = ParitySnapshotFixtures.statusTasksWithRunning(),
                        provenance = ParitySnapshotFixtures.statusProvenance(),
                    )
                    SessionStatusSurface(
                        dock = ParitySnapshotFixtures.statusRemoteDock(),
                        onDockAction = {},
                        backgroundTasks = ParitySnapshotFixtures.statusFinishedTasks(),
                        provenance = ParitySnapshotFixtures.statusProvenance(),
                    )
                    BackgroundTasksCard(
                        tasks = ParitySnapshotFixtures.statusFinishedTasks(),
                        onCollapse = {},
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
            }
        }
        rule.captureSnapshot("session-status-surface")
    }

    // ── 4. source preview ───────────────────────────────────────────────────

    /**
     * Source preview highlighting and line wrapping in both states.
     *
     * `FilePreviewSheet` is a Material `ModalBottomSheet` in its own window, so
     * — like the popover snapshots — it is outside the pinned scene crop. This
     * renders the production [SourceSyntaxHighlighter] through the same
     * line-number gutter and code palette as `SourcePreview` / `CodeSurface`,
     * once wrapped and once unwrapped, with no file I/O or network.
     */
    @Test
    fun theSourcePreviewMatchesItsGolden() {
        rule.setContent {
            SnapshotPage {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = ParitySnapshotFixtures.SOURCE_PREVIEW_NAME,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = ParitySnapshotFixtures.SOURCE_PREVIEW_PATH,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SnapshotCodeBlock(
                        fileName = ParitySnapshotFixtures.SOURCE_PREVIEW_NAME,
                        source = ParitySnapshotFixtures.SOURCE_PREVIEW,
                        wrap = true,
                    )
                    SnapshotCodeBlock(
                        fileName = ParitySnapshotFixtures.SOURCE_PREVIEW_NAME,
                        source = ParitySnapshotFixtures.SOURCE_PREVIEW,
                        wrap = false,
                    )
                }
            }
        }
        rule.captureSnapshot("source-preview")
    }
}

// ── source preview fixture ──────────────────────────────────────────────────

private data class SnapshotCodePalette(
    val keyword: Color,
    val type: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val function: Color,
    val property: Color,
    val attribute: Color,
    val tag: Color,
    val heading: Color,
) {
    fun colorOf(kind: CodeTokenKind): Color = when (kind) {
        CodeTokenKind.KEYWORD -> keyword
        CodeTokenKind.TYPE -> type
        CodeTokenKind.STRING -> string
        CodeTokenKind.COMMENT -> comment
        CodeTokenKind.NUMBER -> number
        CodeTokenKind.FUNCTION -> function
        CodeTokenKind.PROPERTY -> property
        CodeTokenKind.ATTRIBUTE -> attribute
        CodeTokenKind.TAG -> tag
        CodeTokenKind.HEADING -> heading
    }
}

@Composable
private fun snapshotCodePalette(): SnapshotCodePalette {
    val dark = LocalMizarDark.current
    return remember(dark) {
        if (dark) {
            SnapshotCodePalette(
                keyword = Color(0xFFC4B5FD),
                type = Color(0xFF67E8F9),
                string = Color(0xFF86EFAC),
                comment = Color(0xFF9CA3AF),
                number = Color(0xFFFCD34D),
                function = Color(0xFF93C5FD),
                property = Color(0xFF7DD3FC),
                attribute = Color(0xFFE9D5FF),
                tag = Color(0xFFF9A8D4),
                heading = Color(0xFF5EEAD4),
            )
        } else {
            SnapshotCodePalette(
                keyword = Color(0xFF7C3AED),
                type = Color(0xFF0E7490),
                string = Color(0xFF15803D),
                comment = Color(0xFF6B7280),
                number = Color(0xFFB45309),
                function = Color(0xFF2563EB),
                property = Color(0xFF0369A1),
                attribute = Color(0xFF9333EA),
                tag = Color(0xFFBE185D),
                heading = Color(0xFF0F766E),
            )
        }
    }
}

@Composable
private fun SnapshotCodeBlock(
    fileName: String,
    source: String,
    wrap: Boolean,
    modifier: Modifier = Modifier,
) {
    val language = remember(fileName) { CodeSyntaxLanguage.fromFileName(fileName) }
    val lines = remember(source, language) { SourceSyntaxHighlighter.lines(source, language) }
    val palette = snapshotCodePalette()
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        lineHeight = 18.sp,
        color = MaterialTheme.colorScheme.onSurface,
        fontFeatureSettings = "tnum",
    )
    val gutterStyle = style.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
    )
    val gutterWidth = with(LocalDensity.current) {
        val digits = lines.size.coerceAtLeast(1).toString().length
        (8 * digits + 18).dp
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = language.displayName.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.5.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(
                    if (wrap) R.string.file_preview_wrap_on else R.string.file_preview_wrap_off,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (wrap) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.file_preview_line_count, lines.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (wrap) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                    .padding(vertical = 10.dp),
            ) {
                lines.forEachIndexed { index, line ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = (index + 1).toString(),
                            style = gutterStyle,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            modifier = Modifier
                                .width(gutterWidth)
                                .padding(start = 8.dp, end = 8.dp),
                        )
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(
                                text = annotatedSnapshotLine(line, palette),
                                style = style,
                                modifier = Modifier.padding(end = 14.dp),
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                    .padding(vertical = 10.dp),
            ) {
                Text(
                    text = (1..lines.size).joinToString("\n"),
                    style = gutterStyle,
                    textAlign = TextAlign.End,
                    maxLines = lines.size,
                    softWrap = false,
                    modifier = Modifier
                        .width(gutterWidth)
                        .padding(start = 8.dp, end = 8.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(
                            text = buildSnapshotAnnotatedCode(lines, palette),
                            style = style,
                            softWrap = false,
                            modifier = Modifier.padding(end = 14.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun annotatedSnapshotLine(
    line: CodeLine,
    palette: SnapshotCodePalette,
): AnnotatedString = buildAnnotatedString {
    append(line.text)
    line.tokens.forEach { span ->
        val start = span.start.coerceAtLeast(0)
        val end = span.end.coerceAtMost(line.text.length)
        if (end > start) {
            addStyle(SpanStyle(color = palette.colorOf(span.kind)), start, end)
        }
    }
}

private fun buildSnapshotAnnotatedCode(
    lines: List<CodeLine>,
    palette: SnapshotCodePalette,
): AnnotatedString = buildAnnotatedString {
    lines.forEachIndexed { index, line ->
        if (index > 0) append("\n")
        append(annotatedSnapshotLine(line, palette))
    }
}
