package me.shirazu.mizar.kit

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The files page's folding rules, preview history tagging and filters.
 *
 * Ported from iOS `SessionFilesTests.swift`, adapted to the Android model names
 * (`ConversationTurn.deliverables`, `DeliveredFile.description`).
 */
class SessionFilesTest {

    @Test
    fun `delivered file and later edits of it are one row including nested groups`() {
        val nested = action(
            id = "inner",
            kind = NarrativeActionKind.GROUP,
            children = listOf(
                action(id = "e2", path = "/repo/docs/report.md", added = 5, deleted = 4),
            ),
        )
        val outer = action(
            id = "outer",
            kind = NarrativeActionKind.GROUP,
            children = listOf(
                action(id = "e1", path = "docs/report.md", added = 2, deleted = 1),
                nested,
            ),
        )
        val snapshot = SessionFilesAggregator.aggregate(
            turns = listOf(
                turn(2, listOf(DeliveredFile(path = "./docs/report.md", description = "根因"))),
            ),
            narrative = narrative(2, 2L, listOf(outer)),
            previewHistory = emptyList(),
            cachedIds = emptySet(),
            workspaceRoot = "/repo",
        )

        assertEquals(1, snapshot.outputs.size)
        val file = snapshot.outputs.single()
        assertEquals("docs/report.md", file.id)
        assertEquals("docs/report.md", file.path)
        assertEquals("docs/report.md", file.previewPath)
        assertEquals("report.md", file.fileName)
        assertEquals("docs", file.directory)
        assertEquals(PreviewKind.MARKDOWN, file.kind)
        assertTrue(file.isDelivered)
        assertTrue(file.isModified)
        assertFalse(file.isCreated)
        assertEquals(7, file.addedLines)
        assertEquals(5, file.deletedLines)
        assertEquals("+7 -5", file.lineDeltaText)
        assertTrue(file.hasLineDelta)
        assertEquals("根因", file.detail)
        assertEquals(2, file.latestTurn)
        assertEquals(1, snapshot.deliveredCount)
        assertEquals(1, snapshot.modifiedCount)
    }

    @Test
    fun `edits across turns accumulate lines and keep the latest turn`() {
        val narrative = NarrativeState(
            sessionId = "s",
            segments = listOf(
                segment(
                    id = "turn-1",
                    turn = 1,
                    anchor = 10L,
                    items = listOf(
                        action(id = "write", kind = NarrativeActionKind.WRITE, path = "src/App.kt", added = 10, deleted = 0),
                    ),
                ),
                segment(
                    id = "turn-2",
                    turn = 2,
                    anchor = 15L,
                    items = listOf(
                        action(id = "edit-1", path = "./src/App.kt", added = 3, deleted = 1),
                    ),
                ),
                segment(
                    id = "turn-4",
                    turn = 4,
                    anchor = 20L,
                    items = listOf(
                        action(id = "edit-2", path = "/repo/src/App.kt", added = 4, deleted = 2),
                    ),
                ),
            ),
        )
        val file = SessionFilesAggregator.aggregate(
            turns = emptyList(),
            narrative = narrative,
            previewHistory = emptyList(),
            cachedIds = emptySet(),
            workspaceRoot = "/repo",
        ).outputs.single()

        assertEquals("src/App.kt", file.id)
        assertTrue(file.isCreated)
        assertTrue(file.isModified)
        assertEquals(17, file.addedLines)
        assertEquals(3, file.deletedLines)
        assertEquals(4, file.latestTurn)
        assertEquals("+17 -3", file.lineDeltaText)
    }

    @Test
    fun `delivered rows come first then modified-only rows each newest first`() {
        val turns = listOf(
            turn(1, listOf(DeliveredFile(path = "docs/old.md", description = "old"))),
            turn(4, listOf(DeliveredFile(path = "docs/new.md", description = "new"))),
        )
        val narrative = NarrativeState(
            sessionId = "s",
            segments = listOf(
                segment(
                    id = "early",
                    turn = 3,
                    anchor = 3L,
                    items = listOf(action(id = "older", path = "src/older.kt", added = 1, deleted = 1)),
                ),
                segment(
                    id = "late",
                    turn = 8,
                    anchor = 8L,
                    items = listOf(
                        action(id = "newer", kind = NarrativeActionKind.WRITE, path = "src/newer.kt", added = 4, deleted = 0),
                    ),
                ),
            ),
        )
        val snapshot = SessionFilesAggregator.aggregate(
            turns = turns,
            narrative = narrative,
            previewHistory = emptyList(),
            cachedIds = emptySet(),
        )

        assertEquals(
            listOf("docs/new.md", "docs/old.md", "src/newer.kt", "src/older.kt"),
            snapshot.outputs.map { it.id },
        )
        assertTrue(snapshot.outputs[2].isCreated)
        assertFalse(snapshot.outputs[2].isDelivered)
        assertTrue(snapshot.outputs[3].isModified)
        assertEquals(listOf("docs/new.md", "docs/old.md"), snapshot.deliveredOutputs.map { it.id })
        assertEquals(listOf("src/newer.kt", "src/older.kt"), snapshot.modifiedOutputs.map { it.id })
    }

    @Test
    fun `zero line counts stay data flags without a fake plus zero minus zero`() {
        val narrative = NarrativeState(
            sessionId = "s",
            segments = listOf(
                segment(
                    id = "seg",
                    turn = 1,
                    anchor = 1L,
                    items = listOf(
                        action(id = "created", kind = NarrativeActionKind.WRITE, path = "src/New.kt", added = 0, deleted = 0),
                        action(id = "modified", path = "src/Old.kt", added = null, deleted = null),
                    ),
                ),
            ),
        )
        val snapshot = SessionFilesAggregator.aggregate(
            turns = listOf(turn(1, listOf(DeliveredFile(path = "docs/plain.md")))),
            narrative = narrative,
            previewHistory = emptyList(),
            cachedIds = emptySet(),
        )
        val byId = snapshot.outputs.associateBy { it.id }

        val created = byId.getValue("src/New.kt")
        assertTrue(created.isCreated)
        assertFalse(created.isModified)
        assertEquals(0, created.addedLines)
        assertEquals(0, created.deletedLines)
        assertFalse(created.hasLineDelta)
        assertNull(created.lineDeltaText)

        val modified = byId.getValue("src/Old.kt")
        assertTrue(modified.isModified)
        assertFalse(modified.isCreated)
        assertFalse(modified.hasLineDelta)
        assertNull(modified.lineDeltaText)

        val delivered = byId.getValue("docs/plain.md")
        assertTrue(delivered.isDelivered)
        assertFalse(delivered.isModified)
        assertFalse(delivered.isCreated)
        assertFalse(delivered.hasLineDelta)
        assertNull(delivered.lineDeltaText)
    }

    @Test
    fun `same path delivered twice keeps one row with the latest note and falls back to earlier note`() {
        val snapshot = SessionFilesAggregator.aggregate(
            turns = listOf(
                turn(1, listOf(DeliveredFile(path = "docs/a.md", description = "first"))),
                turn(2, listOf(DeliveredFile(path = "./docs/a.md", description = null))),
            ),
            narrative = null,
            previewHistory = emptyList(),
            cachedIds = emptySet(),
        )
        val file = snapshot.outputs.single()
        assertEquals("docs/a.md", file.id)
        assertEquals("first", file.detail)
        assertEquals(2, file.latestTurn)
        assertEquals(1, snapshot.deliveredCount)
    }

    @Test
    fun `missing filePath falls back to a unique basename and stays unnamed when ambiguous`() {
        // A basename-only legacy action matches one delivered file in this session.
        val deliveredMatch = SessionFilesAggregator.aggregate(
            turns = listOf(turn(1, listOf(DeliveredFile(path = "docs/Report.md", description = "报告")))),
            narrative = narrative(
                turn = 2,
                anchor = 2L,
                items = listOf(action(id = "e", target = "Report.md", added = 3, deleted = 0)),
            ),
            previewHistory = emptyList(),
            cachedIds = emptySet(),
        )
        val merged = deliveredMatch.outputs.single()
        assertEquals("docs/Report.md", merged.id)
        assertEquals("docs/Report.md", merged.previewPath)
        assertTrue(merged.isDelivered)
        assertTrue(merged.isModified)
        assertEquals("报告", merged.detail)
        assertEquals(3, merged.addedLines)

        // Or one git path.
        val unique = SessionFilesAggregator.aggregate(
            turns = emptyList(),
            narrative = narrative(
                turn = 1,
                anchor = 1L,
                items = listOf(action(id = "widget", target = "Widget.swift", added = 2, deleted = 0)),
            ),
            previewHistory = emptyList(),
            cachedIds = emptySet(),
            gitPaths = listOf("Modules/Widget.swift", "README.md"),
        )
        val matched = unique.outputs.single()
        assertEquals("Modules/Widget.swift", matched.path)
        assertEquals("Modules/Widget.swift", matched.previewPath)
        assertEquals(2, matched.addedLines)

        // Two git paths with that basename stay unnamed and not previewable by path.
        val ambiguous = SessionFilesAggregator.aggregate(
            turns = emptyList(),
            narrative = narrative(
                turn = 1,
                anchor = 1L,
                items = listOf(action(id = "widget", target = "Widget.swift", added = 1, deleted = 0)),
            ),
            previewHistory = emptyList(),
            cachedIds = emptySet(),
            gitPaths = listOf("A/Widget.swift", "B/Widget.swift"),
        )
        val unnamed = ambiguous.outputs.single()
        assertEquals("name:Widget.swift", unnamed.id)
        assertNull(unnamed.previewPath)
        assertEquals("Widget.swift", unnamed.fileName)
        assertNull(unnamed.directory)

        // filePath wins over target, and a target containing a slash is a path.
        val precedence = SessionFilesAggregator.aggregate(
            turns = emptyList(),
            narrative = narrative(
                turn = 1,
                anchor = 1L,
                items = listOf(
                    action(id = "real", path = "src/Real.kt", target = "Fake.kt"),
                    action(id = "slash", target = "lib/util.py", added = 1),
                ),
            ),
            previewHistory = emptyList(),
            cachedIds = emptySet(),
        )
        // Both are in the same turn; the later action appears first.
        assertEquals(listOf("lib/util.py", "src/Real.kt"), precedence.outputs.map { it.id })
    }

    @Test
    fun `paths drop leading dot slash and workspace root`() {
        assertEquals("src/A.swift", SessionFilesAggregator.normalizePath("  ././src/A.swift  "))
        assertEquals("src/A.swift", SessionFilesAggregator.normalizePath("/repo/src/A.swift", "/repo/"))
        assertEquals("src/A.swift", SessionFilesAggregator.normalizePath("./repo/src/A.swift", "./repo"))
        assertEquals("", SessionFilesAggregator.normalizePath("/repo", "/repo"))
        assertEquals("src/A.swift", SessionFilesAggregator.normalizePath("src/A.swift", null))
    }

    @Test
    fun `git matching prefers normalized path then longest unique suffix`() {
        val entries = listOf("src/A.swift", "lib/util.swift", "src/lib/util.swift")

        assertEquals(
            "src/A.swift",
            SessionFilesAggregator.matchGitPath("/repo/src/A.swift", entries, workspaceRoot = "/repo"),
        )
        assertEquals("src/A.swift", SessionFilesAggregator.matchGitPath("./src/A.swift", entries))
        assertEquals(
            "src/lib/util.swift",
            SessionFilesAggregator.matchGitPath("/other/src/lib/util.swift", entries),
        )
        assertNull(SessionFilesAggregator.matchGitPath("missing.swift", entries))

        val tied = listOf("src/A.swift", "src/A.swift")
        assertNull(SessionFilesAggregator.matchGitPath("/work/src/A.swift", tied))

        // An entry with ./ still matches after normalization, returning the entry as given.
        assertEquals(
            "./src/A.swift",
            SessionFilesAggregator.matchGitPath("/repo/src/A.swift", listOf("./src/A.swift"), "/repo"),
        )

        data class Entry(val path: String, val additions: Int)
        val entry = Entry(path = "src/A.swift", additions = 3)
        assertSame(
            entry,
            SessionFilesAggregator.matchGitEntry("/repo/src/A.swift", listOf(entry), "/repo") { it.path },
        )

        // The typed overload preserves the entry's line counts for the preview top bar.
        val gitEntry = WorkspaceGitFileEntry(path = "src/A.swift", additions = 3, deletions = 1)
        assertEquals(
            3,
            SessionFilesAggregator.matchGitPath(
                "/repo/src/A.swift",
                listOf(gitEntry),
                workspaceRoot = "/repo",
            )?.additions,
        )
        assertEquals(
            "src/A.swift",
            SessionFilesAggregator.matchGitPath("./src/A.swift", listOf(gitEntry))?.path,
        )
        assertNull(SessionFilesAggregator.matchGitPath("missing.swift", listOf(gitEntry)))
    }

    @Test
    fun `preview history keeps its order and only cached ids are flagged`() {
        val cached = historyItem("a.md", 20L)
        val missing = historyItem("b.md", 10L)
        val snapshot = SessionFilesAggregator.aggregate(
            turns = emptyList(),
            narrative = null,
            previewHistory = listOf(cached, missing),
            cachedIds = setOf(cached.id),
        )

        assertEquals(listOf(cached.id, missing.id), snapshot.previewHistory.map { it.id })
        assertEquals(listOf(true, false), snapshot.previewHistory.map { it.isCachedOffline })
        assertEquals(2, snapshot.previewCount)
        assertEquals(0, snapshot.outputCount)
        assertTrue(snapshot.outputs.isEmpty())
    }

    @Test
    fun `filters and counts cover all delivered modified and preview history`() {
        val turns = listOf(
            turn(
                3,
                listOf(
                    DeliveredFile(path = "docs/delivered.md", description = "d"),
                    DeliveredFile(path = "docs/both.md", description = "b"),
                ),
            ),
        )
        val narrative = narrative(
            turn = 4,
            anchor = 4L,
            items = listOf(
                action(id = "m", path = "src/modified.kt", added = 2, deleted = 1),
                action(id = "dm", path = "docs/both.md", added = 1, deleted = 0),
            ),
        )
        val history = listOf(historyItem("h1.md", 30L), historyItem("h2.md", 20L))
        val snapshot = SessionFilesAggregator.aggregate(
            turns = turns,
            narrative = narrative,
            previewHistory = history,
            cachedIds = emptySet(),
        )

        assertEquals(
            listOf("docs/both.md", "docs/delivered.md", "src/modified.kt"),
            snapshot.outputs.map { it.id },
        )
        assertEquals(snapshot.outputs, snapshot.filteredOutputs(SessionFilesFilter.ALL))
        assertEquals(
            listOf("docs/both.md", "docs/delivered.md"),
            snapshot.filteredOutputs(SessionFilesFilter.DELIVERED).map { it.id },
        )
        assertEquals(
            listOf("docs/both.md", "src/modified.kt"),
            snapshot.filteredOutputs(SessionFilesFilter.MODIFIED).map { it.id },
        )
        assertTrue(snapshot.filteredOutputs(SessionFilesFilter.PREVIEW_HISTORY).isEmpty())
        assertEquals(3, snapshot.count(SessionFilesFilter.ALL))
        assertEquals(2, snapshot.count(SessionFilesFilter.DELIVERED))
        assertEquals(2, snapshot.count(SessionFilesFilter.MODIFIED))
        assertEquals(2, snapshot.count(SessionFilesFilter.PREVIEW_HISTORY))
        assertEquals(
            history.map { it.id },
            snapshot.filteredHistory(SessionFilesFilter.PREVIEW_HISTORY).map { it.id },
        )
        assertTrue(snapshot.filteredHistory(SessionFilesFilter.ALL).isEmpty())
        assertEquals(1, snapshot.recentPreviewHistory(limit = 1).size)
        assertEquals(history.first().id, snapshot.recentPreviewHistory(limit = 1).single().id)
    }

    @Test
    fun `preview kinds follow the app classifier`() {
        assertEquals(PreviewKind.MARKDOWN, PreviewKind.fromFileName("README.md"))
        assertEquals("MD", PreviewKind.MARKDOWN.badge)
        assertEquals(PreviewKind.PDF, PreviewKind.fromFileName("report.PDF"))
        assertEquals(PreviewKind.DOCX, PreviewKind.fromFileName("plan.docx"))
        assertEquals(PreviewKind.IMAGE, PreviewKind.fromFileName("shot.png"))
        assertEquals(PreviewKind.TEXT, PreviewKind.fromFileName("src/Main.kt"))
        assertEquals(PreviewKind.OTHER, PreviewKind.fromFileName("archive.zip"))
        assertTrue(PreviewKind.TEXT.isPreviewable)
        assertFalse(PreviewKind.OTHER.isPreviewable)
    }

    // MARK: - Fixtures

    private fun turn(number: Int?, files: List<DeliveredFile>): ConversationTurn = ConversationTurn(
        turn = number,
        prompts = emptyList(),
        steps = emptyList(),
        startedAtMillis = null,
        endedAtMillis = null,
        endedReason = null,
        deliverables = files,
    )

    private fun action(
        id: String,
        kind: NarrativeActionKind = NarrativeActionKind.EDIT,
        path: String? = null,
        target: String? = null,
        added: Int? = null,
        deleted: Int? = null,
        children: List<NarrativeAction> = emptyList(),
    ): NarrativeAction = NarrativeAction(
        id = id,
        kind = kind,
        status = NarrativeActionStatus.DONE,
        presentText = "Editing",
        pastText = "Edited",
        target = target,
        filePath = path,
        addedLines = added,
        deletedLines = deleted,
        children = children,
    )

    private fun segment(
        id: String,
        turn: Int,
        anchor: Long,
        items: List<NarrativeAction>,
    ): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = id,
        turn = turn,
        anchorSeq = anchor,
        phase = NarrativePhase.COMPLETED,
        focus = "Done",
        startedAt = 0L,
        items = items,
    )

    private fun narrative(turn: Int, anchor: Long, items: List<NarrativeAction>): NarrativeState =
        NarrativeState(
            sessionId = "s",
            segments = listOf(segment(id = "seg-$turn", turn = turn, anchor = anchor, items = items)),
        )

    private fun target(sessionId: String, path: String, detail: String? = null): PreviewTarget =
        PreviewTarget(
            sessionId = sessionId,
            hostId = "h",
            file = DeliveredFile(path = path, description = detail),
        )

    private fun historyItem(path: String, at: Long): PreviewHistoryItem =
        PreviewHistoryItem(target = target("s", path), viewedAt = at)
}
