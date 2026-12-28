package me.shirazu.dshmizar.ui.conversation

import me.shirazu.dshmizar.R
import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.PreviewHistoryItem
import me.shirazu.mizar.kit.PreviewKind
import me.shirazu.mizar.kit.PreviewTarget
import me.shirazu.mizar.kit.SessionFilesFilter
import me.shirazu.mizar.kit.SessionFilesSnapshot
import me.shirazu.mizar.kit.SessionOutputFile
import me.shirazu.mizar.kit.SessionPreviewRecord
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionFilesPanelTest {

    private fun output(
        id: String,
        fileName: String,
        path: String,
        previewPath: String? = path,
        directory: String? = null,
        kind: PreviewKind = PreviewKind.fromFileName(fileName),
        description: String? = null,
        delivered: Boolean = false,
        modified: Boolean = false,
        created: Boolean = false,
        added: Int = 0,
        deleted: Int = 0,
        turn: Int? = null,
    ): SessionOutputFile = SessionOutputFile(
        id = id,
        path = path,
        previewPath = previewPath,
        fileName = fileName,
        directory = directory,
        kind = kind,
        delivered = if (delivered) DeliveredFile(path = path, description = description) else null,
        isModified = modified,
        isCreated = created,
        addedLines = added,
        deletedLines = deleted,
        latestTurn = turn,
    )

    private fun record(
        path: String,
        viewedAt: Long,
        cached: Boolean = false,
    ): SessionPreviewRecord = SessionPreviewRecord(
        item = PreviewHistoryItem(
            target = PreviewTarget(
                sessionId = "session-1",
                hostId = "host-1",
                file = DeliveredFile(path = path),
            ),
            viewedAt = viewedAt,
        ),
        isCachedOffline = cached,
    )

    @Test
    fun outputRowsMergeDeliveryAndChangeFactsWithSubtitleParts() {
        val merged = output(
            id = "src/App.kt",
            fileName = "App.kt",
            path = "src/App.kt",
            directory = "src",
            description = "Launch screen",
            delivered = true,
            modified = true,
            added = 12,
            deleted = 3,
            turn = 4,
        )
        val created = output(
            id = "docs/new.md",
            fileName = "new.md",
            path = "docs/new.md",
            directory = "docs",
            delivered = false,
            created = true,
            turn = 2,
        )
        val unknownPath = output(
            id = "name:foo.txt",
            fileName = "foo.txt",
            path = "foo.txt",
            previewPath = null,
            directory = null,
            modified = true,
            added = 2,
            deleted = 1,
            turn = 3,
        )
        val unsupported = output(
            id = "archive.zip",
            fileName = "archive.zip",
            path = "archive.zip",
            directory = null,
            kind = PreviewKind.OTHER,
            delivered = true,
            added = 0,
            deleted = 0,
            turn = 1,
        )
        val snapshot = SessionFilesSnapshot(
            outputs = listOf(merged, created, unknownPath, unsupported),
            previewHistory = emptyList(),
        )
        val gitEntries = listOf(
            WorkspaceGitFileEntry(path = "src/App.kt", additions = 12, deletions = 3),
            WorkspaceGitFileEntry(path = "other.txt"),
        )

        val rows = sessionOutputRows(snapshot, gitEntries, workspaceRoot = "/repo", filter = SessionFilesFilter.ALL)
        assertEquals(4, rows.size)

        val mergedRow = rows[0]
        assertEquals("App.kt", mergedRow.fileName)
        assertEquals("TXT", mergedRow.badge)
        assertEquals(PreviewKind.TEXT, mergedRow.kind)
        assertTrue(mergedRow.delivered)
        assertTrue(mergedRow.deliveredAndChanged)
        assertTrue(mergedRow.modified)
        assertEquals("Launch screen", mergedRow.detail)
        assertEquals("src", mergedRow.directory)
        assertEquals("+12 -3", mergedRow.lineDelta)
        assertNull(mergedRow.change)
        assertEquals(4, mergedRow.turn)
        assertTrue(mergedRow.openable)
        assertNull(mergedRow.issue)
        assertEquals("src/App.kt", mergedRow.diffPath)

        val createdRow = rows[1]
        assertNull(createdRow.lineDelta)
        assertEquals(SessionOutputChange.CREATED, createdRow.change)
        assertFalse(createdRow.delivered)
        assertFalse(createdRow.deliveredAndChanged)
        assertTrue(createdRow.openable)
        assertNull(createdRow.issue)
        assertNull(createdRow.diffPath)

        val unknownRow = rows[2]
        assertFalse(unknownRow.openable)
        assertEquals(SessionOutputIssue.PATH_UNKNOWN, unknownRow.issue)
        assertNull(unknownRow.previewPath)
        assertEquals("+2 -1", unknownRow.lineDelta)
        assertNull(unknownRow.change)
        assertNull(unknownRow.diffPath)

        val unsupportedRow = rows[3]
        assertTrue(unsupportedRow.openable)
        assertEquals(SessionOutputIssue.UNSUPPORTED, unsupportedRow.issue)
        assertEquals("FILE", unsupportedRow.badge)
        // Zero line delta never renders as +0 -0; delivered-only has no change badge.
        assertNull(unsupportedRow.lineDelta)
        assertNull(unsupportedRow.change)
        assertFalse(unsupportedRow.deliveredAndChanged)
    }

    @Test
    fun outputRowsRespectFiltersAndAbsoluteGitPaths() {
        val delivered = output(id = "a", fileName = "a.md", path = "a.md", delivered = true, turn = 1)
        val edited = output(id = "b", fileName = "b.kt", path = "b.kt", modified = true, added = 1, turn = 2)
        val created = output(id = "c", fileName = "c.txt", path = "c.txt", created = true, turn = 3)
        val snapshot = SessionFilesSnapshot(listOf(delivered, edited, created), emptyList())
        val gitEntries = listOf(WorkspaceGitFileEntry(path = "sub/b.kt"))

        assertEquals(listOf("a"), sessionOutputRows(snapshot, filter = SessionFilesFilter.DELIVERED).map { it.id })
        assertEquals(
            listOf("b", "c"),
            sessionOutputRows(snapshot, filter = SessionFilesFilter.MODIFIED).map { it.id },
        )
        assertTrue(sessionOutputRows(snapshot, filter = SessionFilesFilter.PREVIEW_HISTORY).isEmpty())
        val matched = sessionOutputRows(
            snapshot = SessionFilesSnapshot(
                listOf(output(id = "b", fileName = "b.kt", path = "sub/b.kt", modified = true)),
                emptyList(),
            ),
            gitEntries = gitEntries,
            workspaceRoot = "/work/repo",
        )
        assertEquals("sub/b.kt", matched.single().diffPath)
        val absolute = sessionOutputRows(
            snapshot = SessionFilesSnapshot(
                listOf(output(id = "b", fileName = "b.kt", path = "/work/repo/sub/b.kt", modified = true)),
                emptyList(),
            ),
            gitEntries = gitEntries,
            workspaceRoot = "/work/repo",
        )
        assertEquals("sub/b.kt", absolute.single().diffPath)
    }

    @Test
    fun historyShowsFiveInAllAndEverythingInItsOwnFilter() {
        val history = (0 until 7).map { index -> record("dir/file$index.txt", viewedAt = 1_000L + index, cached = index == 0) }
        val snapshot = SessionFilesSnapshot(emptyList(), history)

        val recent = visiblePreviewHistory(snapshot, SessionFilesFilter.ALL)
        assertEquals(5, recent.size)
        assertEquals("dir/file0.txt", recent.first().item.target.path)
        assertTrue(recent.first().isCachedOffline)
        assertFalse(recent[1].isCachedOffline)
        assertTrue(hasMorePreviewHistory(snapshot, SessionFilesFilter.ALL))
        assertEquals(5, snapshot.recentPreviewHistory().size)

        val allHistory = visiblePreviewHistory(snapshot, SessionFilesFilter.PREVIEW_HISTORY)
        assertEquals(7, allHistory.size)
        assertFalse(hasMorePreviewHistory(snapshot, SessionFilesFilter.PREVIEW_HISTORY))
        assertTrue(visiblePreviewHistory(snapshot, SessionFilesFilter.DELIVERED).isEmpty())
        assertTrue(visiblePreviewHistory(snapshot, SessionFilesFilter.MODIFIED).isEmpty())
        assertFalse(hasMorePreviewHistory(snapshot, SessionFilesFilter.PREVIEW_HISTORY))
    }

    @Test
    fun sectionVisibilityAndEmptyStatesFollowTheFilter() {
        val outputs = listOf(
            output(id = "a", fileName = "a.md", path = "a.md", delivered = true, turn = 1),
            output(id = "b", fileName = "b.kt", path = "b.kt", modified = true, added = 2, turn = 2),
        )
        val history = listOf(record("a.md", viewedAt = 10))
        val snapshot = SessionFilesSnapshot(outputs, history)

        assertTrue(sessionFilesShowsOutputs(SessionFilesFilter.ALL))
        assertTrue(sessionFilesShowsOutputs(SessionFilesFilter.DELIVERED))
        assertTrue(sessionFilesShowsOutputs(SessionFilesFilter.MODIFIED))
        assertFalse(sessionFilesShowsOutputs(SessionFilesFilter.PREVIEW_HISTORY))

        assertTrue(sessionFilesShowsHistory(SessionFilesFilter.ALL))
        assertTrue(sessionFilesShowsHistory(SessionFilesFilter.PREVIEW_HISTORY))
        assertFalse(sessionFilesShowsHistory(SessionFilesFilter.DELIVERED))
        assertFalse(sessionFilesShowsHistory(SessionFilesFilter.MODIFIED))

        SessionFilesFilter.entries.forEach { filter ->
            assertFalse(sessionFilesEmpty(snapshot, filter))
        }
        assertTrue(sessionFilesEmpty(SessionFilesSnapshot.EMPTY, SessionFilesFilter.ALL))
        assertTrue(sessionFilesEmpty(SessionFilesSnapshot.EMPTY, SessionFilesFilter.DELIVERED))
        assertTrue(sessionFilesEmpty(SessionFilesSnapshot.EMPTY, SessionFilesFilter.MODIFIED))
        assertTrue(sessionFilesEmpty(SessionFilesSnapshot.EMPTY, SessionFilesFilter.PREVIEW_HISTORY))

        val deliveredOnly = SessionFilesSnapshot(listOf(outputs[0]), emptyList())
        assertFalse(sessionFilesEmpty(deliveredOnly, SessionFilesFilter.DELIVERED))
        assertTrue(sessionFilesEmpty(deliveredOnly, SessionFilesFilter.MODIFIED))
        assertTrue(sessionFilesEmpty(deliveredOnly, SessionFilesFilter.PREVIEW_HISTORY))
    }

    @Test
    fun filterTagsLabelsAndEmptyMessagesAreStable() {
        assertEquals("session.files.filter.all", sessionFilesFilterTag(SessionFilesFilter.ALL))
        assertEquals("session.files.filter.delivered", sessionFilesFilterTag(SessionFilesFilter.DELIVERED))
        assertEquals("session.files.filter.modified", sessionFilesFilterTag(SessionFilesFilter.MODIFIED))
        assertEquals("session.files.filter.history", sessionFilesFilterTag(SessionFilesFilter.PREVIEW_HISTORY))
        assertEquals(R.string.session_files_filter_history, sessionFilesFilterLabelRes(SessionFilesFilter.PREVIEW_HISTORY))
        assertEquals(R.string.session_files_empty_history, sessionFilesEmptyMessageRes(SessionFilesFilter.PREVIEW_HISTORY))
        assertEquals(R.string.session_files_empty_all, sessionFilesEmptyMessageRes(SessionFilesFilter.ALL))
        assertEquals(R.string.session_files_empty_delivered, sessionFilesEmptyMessageRes(SessionFilesFilter.DELIVERED))
        assertEquals(R.string.session_files_empty_modified, sessionFilesEmptyMessageRes(SessionFilesFilter.MODIFIED))
    }

    @Test
    fun previewRecordDirectorySplitsNestedPathsOnly() {
        assertEquals("src/ui", previewRecordDirectory(record("src/ui/App.kt", viewedAt = 1)))
        assertEquals("docs", previewRecordDirectory(record("docs\\readme.md", viewedAt = 1)))
        assertNull(previewRecordDirectory(record("README.md", viewedAt = 1)))
        assertNull(previewRecordDirectory(record("/README.md", viewedAt = 1)))
    }

    @Test
    fun snapshotCountsMatchTheFilterPills() {
        val snapshot = SessionFilesSnapshot(
            outputs = listOf(
                output(id = "a", fileName = "a.md", path = "a.md", delivered = true, turn = 1),
                output(id = "b", fileName = "b.kt", path = "b.kt", delivered = true, modified = true, added = 3, turn = 2),
                output(id = "c", fileName = "c.txt", path = "c.txt", modified = true, added = 1, turn = 3),
            ),
            previewHistory = listOf(record("a.md", viewedAt = 1), record("b.kt", viewedAt = 2)),
        )
        assertEquals(3, snapshot.count(SessionFilesFilter.ALL))
        assertEquals(2, snapshot.count(SessionFilesFilter.DELIVERED))
        assertEquals(2, snapshot.count(SessionFilesFilter.MODIFIED))
        assertEquals(2, snapshot.count(SessionFilesFilter.PREVIEW_HISTORY))
        assertEquals(listOf("a", "b"), snapshot.deliveredOutputs.map { it.id })
        assertEquals(listOf("b", "c"), snapshot.modifiedOutputs.map { it.id })
    }
}
