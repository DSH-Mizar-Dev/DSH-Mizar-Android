package me.shirazu.mizar.kit

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Wire contract for `session.workspaceGitDetail`, `session.workspaceGitDiff` and the gate. */
class WorkspaceGitDetailTest {

    @Test
    fun `decodes the full detail answer`() {
        val result = WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
            """
            {
              "sessionId": "dsh:session-1",
              "detail": {
                "branch": "main",
                "detached": false,
                "head": "447f6cc",
                "files": 3,
                "additions": 42,
                "deletions": 9,
                "truncated": false,
                "entries": [
                  {
                    "path": "src/main.rs",
                    "oldPath": null,
                    "status": "modified",
                    "additions": 30,
                    "deletions": 9,
                    "isBinary": false
                  },
                  {
                    "path": "src/lib.rs",
                    "oldPath": null,
                    "status": "added",
                    "additions": 12,
                    "deletions": 0,
                    "isBinary": false
                  },
                  {
                    "path": "assets/logo.png",
                    "oldPath": null,
                    "status": "untracked",
                    "additions": 0,
                    "deletions": 0,
                    "isBinary": true
                  }
                ]
              }
            }
            """.trimIndent(),
        )
        assertEquals("dsh:session-1", result.sessionId)
        val detail = result.detail!!
        assertEquals("main", detail.branch)
        assertFalse(detail.detached)
        assertEquals("447f6cc", detail.head)
        assertEquals(3, detail.files)
        assertEquals(42, detail.additions)
        assertEquals(9, detail.deletions)
        assertFalse(detail.truncated)
        assertEquals(WorkspaceGitStatus(files = 3, additions = 42, deletions = 9), detail.summary)
        assertEquals(3, detail.entries.size)
        assertEquals("src/main.rs", detail.entries[0].id)
        assertEquals(WorkspaceGitFileStatus.MODIFIED, detail.entries[0].status)
        assertEquals(WorkspaceGitFileStatus.ADDED, detail.entries[1].status)
        assertTrue(detail.entries[2].isBinary)
        assertEquals(WorkspaceGitFileStatus.UNTRACKED, detail.entries[2].status)
    }

    @Test
    fun `empty change list and null or absent detail decode`() {
        val empty = WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
            """{"sessionId":"s-1","detail":{"branch":"trunk","detached":false,"head":"abc1234","files":0,"additions":0,"deletions":0,"truncated":false,"entries":[]}}""",
        )
        assertTrue(empty.detail!!.entries.isEmpty())
        assertEquals(0, empty.detail!!.files)

        val noRepo = WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
            """{"sessionId":"s-1","detail":null}""",
        )
        assertEquals("s-1", noRepo.sessionId)
        assertNull(noRepo.detail)

        val absent = WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
            """{"sessionId":"s-1"}""",
        )
        assertNull(absent.detail)
    }

    @Test
    fun `unknown statuses fall back to modified and missing fields default safely`() {
        val result = WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
            """
            {
              "sessionId": "s-1",
              "detail": {
                "branch": null,
                "detached": true,
                "head": null,
                "files": 1,
                "additions": 1,
                "deletions": 1,
                "truncated": true,
                "entries": [
                  {
                    "path": "future.txt",
                    "oldPath": null,
                    "status": "typechanged",
                    "additions": 1,
                    "deletions": 1,
                    "isBinary": false,
                    "futureField": {"ignored": true}
                  }
                ]
              }
            }
            """.trimIndent(),
        )
        val detail = result.detail!!
        assertNull(detail.branch)
        assertTrue(detail.detached)
        assertNull(detail.head)
        assertTrue(detail.truncated)
        assertEquals(WorkspaceGitFileStatus.MODIFIED, detail.entries.first().status)

        val minimal = WIRE_JSON.decodeFromString<WorkspaceGitDetail>("""{"entries":[{"path":"a"},42]}""")
        assertEquals(0, minimal.files)
        assertFalse(minimal.detached)
        assertFalse(minimal.truncated)
        val entry = minimal.entries.single()
        assertEquals("a", entry.path)
        assertNull(entry.oldPath)
        assertEquals(WorkspaceGitFileStatus.MODIFIED, entry.status)
        assertEquals(0, entry.additions)
        assertEquals(0, entry.deletions)
        assertFalse(entry.isBinary)
    }

    @Test
    fun `rename carries old path and all known statuses decode`() {
        val result = WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
            """
            {
              "sessionId": "s-1",
              "detail": {
                "branch": "feature/diff",
                "detached": false,
                "head": "deadbee",
                "files": 1,
                "additions": 0,
                "deletions": 0,
                "truncated": false,
                "entries": [
                  {
                    "path": "Sources/New.swift",
                    "oldPath": "Sources/Old.swift",
                    "status": "renamed",
                    "additions": 0,
                    "deletions": 0,
                    "isBinary": false
                  }
                ]
              }
            }
            """.trimIndent(),
        )
        val entry = result.detail!!.entries.first()
        assertEquals("Sources/Old.swift", entry.oldPath)
        assertEquals(WorkspaceGitFileStatus.RENAMED, entry.status)

        val statuses = mapOf(
            "modified" to WorkspaceGitFileStatus.MODIFIED,
            "added" to WorkspaceGitFileStatus.ADDED,
            "deleted" to WorkspaceGitFileStatus.DELETED,
            "renamed" to WorkspaceGitFileStatus.RENAMED,
            "copied" to WorkspaceGitFileStatus.COPIED,
            "untracked" to WorkspaceGitFileStatus.UNTRACKED,
        )
        for ((wire, status) in statuses) {
            val decoded = WIRE_JSON.decodeFromString<WorkspaceGitFileEntry>(
                """{"path":"a","status":"$wire"}""",
            )
            assertEquals(status, decoded.status, wire)
        }
    }

    @Test
    fun `decodes a normal file diff`() {
        val result = WIRE_JSON.decodeFromString<SessionWorkspaceGitDiffResult>(
            """
            {
              "sessionId": "dsh:session-1",
              "diff": {
                "path": "src/main.rs",
                "status": "modified",
                "additions": 30,
                "deletions": 9,
                "isBinary": false,
                "truncated": false,
                "patch": "diff --git a/src/main.rs b/src/main.rs\n--- a/src/main.rs\n+++ b/src/main.rs\n@@ -1 +1 @@\n-old\n+new\n"
              }
            }
            """.trimIndent(),
        )
        assertEquals("dsh:session-1", result.sessionId)
        val diff = result.diff!!
        assertEquals("src/main.rs", diff.path)
        assertEquals(WorkspaceGitFileStatus.MODIFIED, diff.status)
        assertEquals(30, diff.additions)
        assertEquals(9, diff.deletions)
        assertFalse(diff.isBinary)
        assertFalse(diff.truncated)
        assertTrue(diff.patch.contains("@@ -1 +1 @@"))
    }

    @Test
    fun `null binary and truncated diffs decode`() {
        val none = WIRE_JSON.decodeFromString<SessionWorkspaceGitDiffResult>(
            """{"sessionId":"s-1","diff":null}""",
        )
        assertEquals("s-1", none.sessionId)
        assertNull(none.diff)

        val absent = WIRE_JSON.decodeFromString<SessionWorkspaceGitDiffResult>("""{}""")
        assertEquals("", absent.sessionId)
        assertNull(absent.diff)

        val binary = WIRE_JSON.decodeFromString<SessionWorkspaceGitDiffResult>(
            """
            {
              "sessionId": "s-1",
              "diff": {
                "path": "logo.png",
                "status": "added",
                "additions": 0,
                "deletions": 0,
                "isBinary": true,
                "truncated": false,
                "patch": ""
              }
            }
            """.trimIndent(),
        )
        assertTrue(binary.diff!!.isBinary)
        assertTrue(binary.diff!!.patch.isEmpty())

        val truncated = WIRE_JSON.decodeFromString<SessionWorkspaceGitDiffResult>(
            """
            {
              "sessionId": "s-1",
              "diff": {
                "path": "big.txt",
                "status": "modified",
                "additions": 5000,
                "deletions": 20,
                "isBinary": false,
                "truncated": true,
                "patch": "@@ -1 +1 @@\n-a\n+b"
              }
            }
            """.trimIndent(),
        )
        assertTrue(truncated.diff!!.truncated)
        assertEquals(5000, truncated.diff!!.additions)

        val minimal = WIRE_JSON.decodeFromString<WorkspaceGitFileDiff>("""{"path":"x","status":"future"}""")
        assertEquals("x", minimal.path)
        assertEquals(WorkspaceGitFileStatus.MODIFIED, minimal.status)
        assertEquals("", minimal.patch)
        assertFalse(minimal.isBinary)
        assertFalse(minimal.truncated)
    }

    @Test
    fun `detail and diff models round-trip through the wire codec`() {
        val detail = SessionWorkspaceGitDetailResult(
            sessionId = "s1",
            detail = WorkspaceGitDetail(
                branch = "main",
                detached = false,
                head = "abc1234",
                files = 1,
                additions = 2,
                deletions = 1,
                truncated = false,
                entries = listOf(
                    WorkspaceGitFileEntry(
                        path = "a.txt",
                        oldPath = "b.txt",
                        status = WorkspaceGitFileStatus.RENAMED,
                        additions = 2,
                        deletions = 1,
                        isBinary = false,
                    ),
                ),
            ),
        )
        assertEquals(
            detail,
            WIRE_JSON.decodeFromString<SessionWorkspaceGitDetailResult>(
                WIRE_JSON.encodeToString(detail),
            ),
        )

        val diff = SessionWorkspaceGitDiffResult(
            sessionId = "s1",
            diff = WorkspaceGitFileDiff(
                path = "a.txt",
                status = WorkspaceGitFileStatus.DELETED,
                additions = 0,
                deletions = 3,
                isBinary = true,
                truncated = true,
                patch = "@@ -1 +0,0 @@\n-a",
            ),
        )
        assertEquals(
            diff,
            WIRE_JSON.decodeFromString<SessionWorkspaceGitDiffResult>(WIRE_JSON.encodeToString(diff)),
        )
    }

    @Test
    fun `workspace git detail gate matches the iOS truth table`() {
        for (isLocalAgent in listOf(false, true)) {
            for (isPaid in listOf(false, true)) {
                for (isLocalNetwork in listOf(false, true)) {
                    for (isSelfHosted in listOf(false, true)) {
                        val expected = !isLocalAgent && (isPaid || isLocalNetwork || isSelfHosted)
                        assertEquals(
                            expected,
                            workspaceGitDetailUnlocked(isLocalAgent, isPaid, isLocalNetwork, isSelfHosted),
                            "localAgent=$isLocalAgent paid=$isPaid lan=$isLocalNetwork selfHosted=$isSelfHosted",
                        )
                    }
                }
            }
        }

        // Pinned cases from the iOS entitlement tests.
        assertFalse(workspaceGitDetailUnlocked(isLocalAgent = false, isPaid = false, isLocalNetwork = false, isSelfHosted = false))
        assertFalse(workspaceGitDetailUnlocked(isLocalAgent = true, isPaid = true, isLocalNetwork = true, isSelfHosted = true))
        assertTrue(workspaceGitDetailUnlocked(isLocalAgent = false, isPaid = true, isLocalNetwork = false, isSelfHosted = false))
        assertTrue(workspaceGitDetailUnlocked(isLocalAgent = false, isPaid = false, isLocalNetwork = true, isSelfHosted = false))
        assertTrue(workspaceGitDetailUnlocked(isLocalAgent = false, isPaid = false, isLocalNetwork = false, isSelfHosted = true))
    }

    @Test
    fun `host info recognises the workspace git detail capability`() {
        assertEquals("workspace.gitDetail.v1", HostInfo.PLUGIN_CAPABILITY_WORKSPACE_GIT_DETAIL)
        val info = HostInfo(
            hostId = "h1",
            hostName = "Mac",
            home = "/Users/x",
            protocolVersion = 1,
            plugin = HostPlugin(id = "agi-mizar", capabilities = listOf("workspace.git.v1", "workspace.gitDetail.v1")),
        )
        assertTrue(info.supportsWorkspaceGitDetail)
        val old = HostInfo(
            hostId = "h1",
            hostName = "Mac",
            home = "/Users/x",
            protocolVersion = 1,
            plugin = HostPlugin(id = "agi-mizar", capabilities = listOf("workspace.git.v1")),
        )
        assertFalse(old.supportsWorkspaceGitDetail)
    }
}
