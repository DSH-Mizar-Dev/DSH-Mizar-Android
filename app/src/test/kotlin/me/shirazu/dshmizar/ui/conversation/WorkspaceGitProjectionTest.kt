package me.shirazu.dshmizar.ui.conversation

import me.shirazu.mizar.kit.UnifiedDiffParser
import me.shirazu.mizar.kit.WorkspaceGitDetail
import me.shirazu.mizar.kit.WorkspaceGitFileDiff
import me.shirazu.mizar.kit.WorkspaceGitFileStatus
import me.shirazu.mizar.kit.WorkspaceGitStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceGitProjectionTest {

    @Test
    fun lockedGateWinsEvenWhenDetailOrLoadingIsPresent() {
        val detail = WorkspaceGitDetail(
            branch = "main",
            files = 1,
            additions = 2,
            deletions = 0,
            entries = emptyList(),
        )
        assertEquals(
            GitDetailAvailability.LOCKED,
            GitDetailProjection.availability(
                unlocked = false,
                loading = true,
                error = null,
                detail = detail,
            ),
        )
        assertEquals(
            GitDetailAvailability.LOCKED,
            GitDetailProjection.availability(
                unlocked = false,
                loading = false,
                error = "boom",
                detail = null,
            ),
        )
    }

    @Test
    fun availabilityDistinguishesLoadingErrorEmptyAndReady() {
        val detail = WorkspaceGitDetail(files = 1)
        assertEquals(
            GitDetailAvailability.READY,
            GitDetailProjection.availability(true, false, null, detail),
        )
        assertEquals(
            GitDetailAvailability.READY,
            GitDetailProjection.availability(true, true, "stale", detail),
        )
        assertEquals(
            GitDetailAvailability.LOADING,
            GitDetailProjection.availability(true, true, null, null),
        )
        assertEquals(
            GitDetailAvailability.ERROR,
            GitDetailProjection.availability(true, false, "offline", null),
        )
        assertEquals(
            GitDetailAvailability.EMPTY,
            GitDetailProjection.availability(true, false, null, null),
        )
    }

    @Test
    fun shortCommitTrimsAndTakesSevenCharacters() {
        assertEquals("abcdef0", GitDetailProjection.shortCommit("  abcdef0123456789  "))
        assertNull(GitDetailProjection.shortCommit("   "))
        assertNull(GitDetailProjection.shortCommit(null))
    }

    @Test
    fun addShareIsNullWithoutChangedLines() {
        assertEquals(0.75f, GitDetailProjection.addShare(3, 1)!!, 0.0001f)
        assertEquals(0f, GitDetailProjection.addShare(0, 2)!!, 0.0001f)
        assertEquals(1f, GitDetailProjection.addShare(5, 0)!!, 0.0001f)
        assertNull(GitDetailProjection.addShare(0, 0))
        assertNull(GitDetailProjection.addShare(-1, -2))
    }

    @Test
    fun capsulePrefersDetailAndFallsBackToPolledSummary() {
        val detail = WorkspaceGitDetail(
            branch = "  feature/x  ",
            detached = true,
            head = "abcdef0123456789",
            files = 3,
            additions = 9,
            deletions = 4,
            entries = emptyList(),
        )
        val fromDetail = GitDetailProjection.capsule(
            status = WorkspaceGitStatus(files = 99, additions = 0, deletions = 0),
            detail = detail,
        )!!
        assertEquals(3, fromDetail.files)
        assertEquals(9, fromDetail.additions)
        assertEquals(4, fromDetail.deletions)
        assertEquals("feature/x", fromDetail.branch)
        assertTrue(fromDetail.detached)
        assertEquals("abcdef0", fromDetail.shortHead)
        assertTrue(fromDetail.dirty)

        val fromSummary = GitDetailProjection.capsule(
            status = WorkspaceGitStatus(files = 0, additions = 0, deletions = 0),
            detail = null,
        )!!
        assertEquals(0, fromSummary.files)
        assertNull(fromSummary.branch)
        assertNull(fromSummary.shortHead)
        assertEquals(false, fromSummary.dirty)

        assertNull(GitDetailProjection.capsule(null, null))
    }

    @Test
    fun summaryClampsFiguresAndKeepsTruncation() {
        val summary = GitDetailProjection.summary(
            WorkspaceGitDetail(
                branch = "  ",
                detached = true,
                head = "123456789",
                files = -1,
                additions = 2,
                deletions = 2,
                truncated = true,
            ),
        )!!
        assertNull(summary.branch)
        assertTrue(summary.detached)
        assertEquals("1234567", summary.shortHead)
        assertEquals(0, summary.files)
        assertEquals(0.5f, summary.addShare!!, 0.0001f)
        assertTrue(summary.truncated)
    }

    @Test
    fun statusLettersCoverEveryWireKind() {
        assertEquals("M", GitDetailProjection.statusLetter(WorkspaceGitFileStatus.MODIFIED))
        assertEquals("A", GitDetailProjection.statusLetter(WorkspaceGitFileStatus.ADDED))
        assertEquals("D", GitDetailProjection.statusLetter(WorkspaceGitFileStatus.DELETED))
        assertEquals("R", GitDetailProjection.statusLetter(WorkspaceGitFileStatus.RENAMED))
        assertEquals("C", GitDetailProjection.statusLetter(WorkspaceGitFileStatus.COPIED))
        assertEquals("U", GitDetailProjection.statusLetter(WorkspaceGitFileStatus.UNTRACKED))
    }

    @Test
    fun diffRowsMapLineNumbersAndMarkers() {
        val patch = """
            diff --git a/src/Foo.kt b/src/Foo.kt
            index 1111111..2222222 100644
            --- a/src/Foo.kt
            +++ b/src/Foo.kt
            @@ -10,4 +10,5 @@ fun demo()
             context line
            -old line
            +new line
            +another line
            \ No newline at end of file
        """.trimIndent()
        val rows = DiffDisplayProjection.rows(
            WorkspaceGitFileDiff(path = "src/Foo.kt", patch = patch),
        )
        assertEquals(6, rows.size)

        val hunk = rows[0]
        assertEquals(UnifiedDiffParser.LineKind.HUNK_HEADER, hunk.kind)
        assertEquals("@@ -10,4 +10,5 @@ fun demo()", hunk.text)
        assertNull(hunk.oldNumber)
        assertNull(hunk.newNumber)
        assertEquals("", hunk.marker)

        val context = rows[1]
        assertEquals(UnifiedDiffParser.LineKind.CONTEXT, context.kind)
        assertEquals("10", context.oldNumber)
        assertEquals("10", context.newNumber)
        assertEquals("context line", context.text)
        assertEquals(" ", context.marker)

        val deleted = rows[2]
        assertEquals(UnifiedDiffParser.LineKind.DELETION, deleted.kind)
        assertEquals("11", deleted.oldNumber)
        assertNull(deleted.newNumber)
        assertEquals("old line", deleted.text)
        assertEquals("-", deleted.marker)

        val added = rows[3]
        assertEquals(UnifiedDiffParser.LineKind.ADDITION, added.kind)
        assertNull(added.oldNumber)
        assertEquals("11", added.newNumber)
        assertEquals("new line", added.text)
        assertEquals("+", added.marker)

        val addedSecond = rows[4]
        assertEquals("12", addedSecond.newNumber)
        assertEquals("another line", addedSecond.text)

        val meta = rows[5]
        assertEquals(UnifiedDiffParser.LineKind.META, meta.kind)
        assertNull(meta.oldNumber)
        assertNull(meta.newNumber)
    }

    @Test
    fun binaryTruncatedAndEmptyDiffsBecomeNotices() {
        val binary = WorkspaceGitFileDiff(
            path = "logo.png",
            isBinary = true,
            truncated = true,
            patch = "should not be parsed",
        )
        assertTrue(DiffDisplayProjection.rows(binary).isEmpty())
        assertEquals(
            listOf(DiffNotice.BINARY, DiffNotice.TRUNCATED),
            DiffDisplayProjection.notices(binary),
        )

        val empty = WorkspaceGitFileDiff(path = "empty.txt", patch = "  ")
        assertTrue(DiffDisplayProjection.rows(empty).isEmpty())
        assertEquals(listOf(DiffNotice.EMPTY), DiffDisplayProjection.notices(empty))

        val truncated = WorkspaceGitFileDiff(
            path = "big.txt",
            truncated = true,
            patch = "@@ -1 +1 @@\n-a\n+b\n",
        )
        assertEquals(3, DiffDisplayProjection.rows(truncated).size)
        assertEquals(listOf(DiffNotice.TRUNCATED), DiffDisplayProjection.notices(truncated))

        val normal = WorkspaceGitFileDiff(
            path = "ok.txt",
            patch = "@@ -1 +1 @@\n-a\n+b\n",
        )
        assertTrue(DiffDisplayProjection.notices(normal).isEmpty())
        assertNull(DiffDisplayProjection.rows(null).firstOrNull())
        assertTrue(DiffDisplayProjection.notices(null).isEmpty())
    }
}
