package me.shirazu.dshmizar.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import me.shirazu.dshmizar.FilePreviewFailure
import me.shirazu.dshmizar.FilePreviewKind
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.store.PreviewCacheStore
import me.shirazu.mizar.kit.ConversationTurn
import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.DelegationTarget
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.PreviewHistoryItem
import me.shirazu.mizar.kit.PreviewHistoryStore
import me.shirazu.mizar.kit.PreviewTarget
import me.shirazu.mizar.kit.RemoteDelegationDecision
import me.shirazu.mizar.kit.RemoteDelegationEndpoint
import me.shirazu.mizar.kit.RemoteDelegationPortal
import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionBackgroundTaskStatus
import me.shirazu.mizar.kit.SessionBackgroundTasksFrame
import me.shirazu.mizar.kit.SessionWorkspaceGitDetailResult
import me.shirazu.mizar.kit.SessionWorkspaceGitDiffResult
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.WorkspaceGitDetail
import me.shirazu.mizar.kit.WorkspaceGitFileDiff
import me.shirazu.mizar.kit.WorkspaceGitFileEntry
import me.shirazu.mizar.kit.WorkspaceGitFileStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SessionIntegrationTest {

    private fun turn(number: Int, deliverables: List<DeliveredFile>): ConversationTurn =
        ConversationTurn(
            turn = number,
            prompts = emptyList(),
            steps = emptyList(),
            startedAtMillis = null,
            endedAtMillis = null,
            endedReason = null,
            deliverables = deliverables,
        )

    private fun edit(
        id: String,
        path: String,
        added: Int = 0,
        deleted: Int = 0,
    ): NarrativeAction = NarrativeAction(
        id = id,
        kind = NarrativeActionKind.EDIT,
        status = NarrativeActionStatus.DONE,
        presentText = "",
        pastText = "",
        filePath = path,
        addedLines = added,
        deletedLines = deleted,
    )

    private fun narrative(vararg actions: NarrativeAction): NarrativeState =
        NarrativeState(
            sessionId = "s1",
            segments = listOf(
                TurnNarrativeSegment(
                    segmentId = "seg-1",
                    turn = 2,
                    anchorSeq = 1L,
                    phase = NarrativePhase.COMPLETED,
                    focus = "",
                    summary = null,
                    startedAt = 1_000L,
                    endedAt = 2_000L,
                    items = actions.toList(),
                ),
            ),
        )

    private fun historyItem(
        sessionId: String,
        hostId: String,
        path: String,
        viewedAt: Long,
    ): PreviewHistoryItem = PreviewHistoryItem(
        target = PreviewTarget(
            sessionId = sessionId,
            hostId = hostId,
            file = DeliveredFile(path = path),
        ),
        viewedAt = viewedAt,
    )

    @Test
    fun `session files snapshot folds delivery edits and scoped preview history`() {
        val cached = historyItem("s1", "h1", "docs/report.md", 300L)
        val wrongSession = historyItem("s2", "h1", "other.md", 200L)
        val wrongHost = historyItem("s1", "h2", "docs/report.md", 100L)

        val snapshot = SessionAttachmentPreview.aggregateSessionFiles(
            turns = listOf(turn(2, listOf(DeliveredFile("docs/report.md", "root cause")))),
            narrative = narrative(
                edit("e1", "docs/report.md", added = 5, deleted = 2),
                edit("e2", "src/App.kt", added = 7, deleted = 1),
            ),
            history = listOf(cached, wrongSession, wrongHost),
            sessionId = "s1",
            hostId = "h1",
            cachedIds = setOf(cached.id),
            workspaceRoot = "/repo",
            gitPaths = listOf("src/App.kt"),
        )

        assertEquals(listOf("docs/report.md", "src/App.kt"), snapshot.outputs.map { it.path })
        val delivered = snapshot.outputs.first()
        assertTrue(delivered.isDelivered)
        assertTrue(delivered.isModified)
        assertEquals(5, delivered.addedLines)
        assertEquals(2, delivered.deletedLines)
        assertEquals("src/App.kt", snapshot.outputs[1].id)
        assertTrue(snapshot.outputs[1].isModified)

        assertEquals(1, snapshot.previewHistory.size)
        assertEquals("docs/report.md", snapshot.previewHistory.single().item.target.path)
        assertTrue(snapshot.previewHistory.single().isCachedOffline)
        assertEquals("h1", snapshot.previewHistory.single().item.target.hostId)
    }

    @Test
    fun `preview history remove and clear leave cached bytes untouched`() {
        val root = Files.createTempDirectory("mizar-preview-history-test").toFile()
        try {
            val cacheBytes = File(root, "preview-cache/report.md").apply {
                parentFile?.mkdirs()
                writeText("cached preview bytes")
            }
            val store = PreviewHistoryStore.file(File(root, "preview-history.json"))

            store.remember(PreviewTarget("s1", "h1", DeliveredFile("docs/report.md")), at = 100L)
            store.remember(PreviewTarget("s1", "h1", DeliveredFile("src/App.kt")), at = 200L)
            assertEquals(listOf("src/App.kt", "docs/report.md"), store.list("s1").map { it.target.path })

            val report = store.list("s1").first { it.target.path == "docs/report.md" }
            assertTrue(store.remove(report.id, "s1"))
            assertEquals(listOf("src/App.kt"), store.list("s1").map { it.target.path })
            assertTrue(cacheBytes.isFile)
            assertEquals("cached preview bytes", cacheBytes.readText())

            store.clear("s1")
            assertTrue(store.list("s1").isEmpty())
            assertTrue("clearing history must not delete cached bytes", cacheBytes.isFile)
            assertEquals("cached preview bytes", cacheBytes.readText())

            // History persists across store instances until explicitly cleared.
            store.remember(PreviewTarget("s1", "h1", DeliveredFile("persisted.txt")), at = 300L)
            val reloaded = PreviewHistoryStore.file(File(root, "preview-history.json"))
            assertEquals(listOf("persisted.txt"), reloaded.list("s1").map { it.target.path })
            assertTrue(cacheBytes.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `preview cache policy persists supported kinds and falls back only on network failures`() {
        for (kind in listOf(
            FilePreviewKind.MARKDOWN,
            FilePreviewKind.TEXT,
            FilePreviewKind.IMAGE,
            FilePreviewKind.PDF,
            FilePreviewKind.DOCX,
        )) {
            assertTrue(kind.name, SessionAttachmentPreview.shouldPersistPreview(kind))
        }
        assertFalse(SessionAttachmentPreview.shouldPersistPreview(FilePreviewKind.OTHER))

        // No host answer (network/connection failure), READ or local working-cache setup failure.
        assertTrue(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.TEXT, null))
        assertTrue(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.PDF, FilePreviewFailure.READ))
        assertTrue(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.IMAGE, FilePreviewFailure.CACHE))
        assertTrue(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.DOCX, FilePreviewFailure.READ))

        // Explicit host/parse answers and unsupported files never masquerade as cache hits.
        assertFalse(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.TEXT, FilePreviewFailure.TOO_LARGE))
        assertFalse(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.PDF, FilePreviewFailure.PDF))
        assertFalse(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.DOCX, FilePreviewFailure.DOCX))
        assertFalse(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.TEXT, FilePreviewFailure.SHARE))
        assertFalse(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.OTHER, null))
        assertFalse(SessionAttachmentPreview.shouldFallbackToCache(FilePreviewKind.OTHER, FilePreviewFailure.READ))
    }

    @Test
    fun `cached preview ids follow scoped history and persistent store hits`() {
        val root = Files.createTempDirectory("mizar-preview-cache-ids").toFile()
        try {
            val sources = Files.createTempDirectory("mizar-preview-cache-sources").toFile()
            try {
                val store = PreviewCacheStore(File(root, "preview-cache"))
                val sourceA = File(sources, "a.md").apply { writeText("a") }
                val sourceOtherHost = File(sources, "other-host.md").apply { writeText("other host") }
                val sourceOtherSession = File(sources, "other-session.md").apply { writeText("other session") }
                assertTrue(
                    store.put(
                        PreviewTarget("s1", "h1", DeliveredFile("docs/a.md")),
                        sourceA,
                    ),
                )
                assertTrue(
                    store.put(
                        PreviewTarget("s1", "h2", DeliveredFile("docs/a.md")),
                        sourceOtherHost,
                    ),
                )
                assertTrue(
                    store.put(
                        PreviewTarget("s2", "h1", DeliveredFile("docs/a.md")),
                        sourceOtherSession,
                    ),
                )

                val cached = historyItem("s1", "h1", "docs/a.md", 300L)
                val uncached = historyItem("s1", "h1", "docs/b.md", 200L)
                val otherHost = historyItem("s1", "h2", "docs/a.md", 100L)
                val otherSession = historyItem("s2", "h1", "docs/a.md", 400L)
                val history = listOf(cached, uncached, otherHost, otherSession)

                val ids = SessionAttachmentPreview.cachedPreviewCacheIds(
                    history = history,
                    sessionId = "s1",
                    hostId = "h1",
                    isCached = store::has,
                )
                assertEquals(setOf(cached.id), ids)

                // A file cached only under another host/session does not leak into this scope.
                assertTrue(
                    SessionAttachmentPreview.cachedPreviewCacheIds(
                        history = listOf(uncached, otherHost, otherSession),
                        sessionId = "s1",
                        hostId = "h1",
                        isCached = store::has,
                    ).isEmpty(),
                )

                assertTrue(store.remove(PreviewTarget("s1", "h1", DeliveredFile("docs/a.md"))))
                assertTrue(
                    SessionAttachmentPreview.cachedPreviewCacheIds(
                        history = history,
                        sessionId = "s1",
                        hostId = "h1",
                        isCached = store::has,
                    ).isEmpty(),
                )
            } finally {
                sources.deleteRecursively()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `preview target requires complete host session and path scope`() {
        assertEquals(
            PreviewTarget("s1", "h1", DeliveredFile("docs/a.md")),
            SessionAttachmentPreview.previewTargetFor("h1", "s1", "docs/a.md"),
        )
        assertNull(SessionAttachmentPreview.previewTargetFor(null, "s1", "docs/a.md"))
        assertNull(SessionAttachmentPreview.previewTargetFor("", "s1", "docs/a.md"))
        assertNull(SessionAttachmentPreview.previewTargetFor("h1", null, "docs/a.md"))
        assertNull(SessionAttachmentPreview.previewTargetFor("h1", "", "docs/a.md"))
        assertNull(SessionAttachmentPreview.previewTargetFor("h1", "s1", "  "))
    }

    @Test
    fun `preview diff path only matches normalized workspace git entries when unlocked`() {
        val detail = WorkspaceGitDetail(
            branch = "main",
            files = 1,
            additions = 2,
            deletions = 1,
            entries = listOf(
                WorkspaceGitFileEntry(
                    path = "src/App.kt",
                    status = WorkspaceGitFileStatus.MODIFIED,
                    additions = 2,
                    deletions = 1,
                ),
            ),
        )
        assertEquals(
            "src/App.kt",
            SessionAttachmentPreview.previewDiffPath(
                previewPath = "/repo/src/App.kt",
                detail = detail,
                unlocked = true,
                workspaceRoot = "/repo",
            ),
        )
        assertNull(
            SessionAttachmentPreview.previewDiffPath(
                previewPath = "/repo/src/App.kt",
                detail = detail,
                unlocked = false,
                workspaceRoot = "/repo",
            ),
        )
        assertNull(
            SessionAttachmentPreview.previewDiffPath(
                previewPath = "/repo/README.md",
                detail = detail,
                unlocked = true,
                workspaceRoot = "/repo",
            ),
        )
        assertNull(
            SessionAttachmentPreview.previewDiffPath(
                previewPath = "/repo/src/App.kt",
                detail = null,
                unlocked = true,
                workspaceRoot = "/repo",
            ),
        )
    }

    private class FakeGitLink : SessionGitLink {
        val detailCalls = mutableListOf<String>()
        val diffCalls = mutableListOf<Pair<String, String>>()
        var detailResult: SessionWorkspaceGitDetailResult? = null
        var diffResult: SessionWorkspaceGitDiffResult? = null

        override suspend fun workspaceGitDetail(sessionId: String): SessionWorkspaceGitDetailResult? {
            detailCalls += sessionId
            return detailResult
        }

        override suspend fun workspaceGitDiff(sessionId: String, path: String): SessionWorkspaceGitDiffResult? {
            diffCalls += sessionId to path
            return diffResult
        }
    }

    private class GitFixture {
        var unlocked = false
        var sessionId: String? = "s1"
        val link = FakeGitLink()
        val state = MutableStateFlow(
            UiState(
                selectedSessionId = "s1",
                account = me.shirazu.dshmizar.AccountUiState(
                    phase = me.shirazu.dshmizar.AccountPhase.READY,
                ),
            ),
        )
        val coordinator = SessionGitCoordinator(
            store = FlowStateStore(state),
            scope = CoroutineScope(Dispatchers.Unconfined),
            epoch = { 1 },
            link = { link },
            unlocked = { unlocked },
            describe = { it.message ?: "error" },
        )
        val ui get() = state.value
    }

    @Test
    fun `git coordinator locked gate makes zero requests and clears stale state`() {
        val f = GitFixture()
        f.unlocked = false
        f.coordinator.loadDetail()
        f.coordinator.loadDetail(force = true)
        f.coordinator.loadDiff("src/App.kt")
        f.coordinator.openPreviewDiff("src/App.kt")
        f.coordinator.retryDiff()

        assertTrue(f.link.detailCalls.isEmpty())
        assertTrue(f.link.diffCalls.isEmpty())
        assertNull(f.ui.workspaceGitDetail)
        assertFalse(f.ui.workspaceGitDetailLoading)
        assertNull(f.ui.workspaceGitDiff)
        assertFalse(f.ui.previewDiffOpen)
    }

    @Test
    fun `git coordinator loads detail and diff when unlocked and clears on session change`() {
        val f = GitFixture()
        f.unlocked = true
        assertTrue(
            me.shirazu.mizar.kit.workspaceGitDetailUnlocked(
                isLocalAgent = false,
                isPaid = true,
                isLocalNetwork = false,
                isSelfHosted = false,
            ),
        )
        val detail = WorkspaceGitDetail(
            branch = "feature",
            files = 1,
            additions = 3,
            deletions = 1,
            entries = listOf(WorkspaceGitFileEntry(path = "src/App.kt")),
        )
        val diff = WorkspaceGitFileDiff(
            path = "src/App.kt",
            status = WorkspaceGitFileStatus.MODIFIED,
            additions = 3,
            deletions = 1,
            patch = "@@ -1 +1 @@\n-old\n+new",
        )
        f.link.detailResult = SessionWorkspaceGitDetailResult(sessionId = "s1", detail = detail)
        f.link.diffResult = SessionWorkspaceGitDiffResult(sessionId = "s1", diff = diff)

        f.coordinator.loadDetail()
        assertEquals(listOf("s1"), f.link.detailCalls)
        assertEquals(detail, f.ui.workspaceGitDetail)
        assertFalse(f.ui.workspaceGitDetailLoading)
        assertNull(f.ui.workspaceGitDetailError)

        f.coordinator.openPreviewDiff("src/App.kt")
        assertEquals(listOf("s1" to "src/App.kt"), f.link.diffCalls)
        assertEquals(diff, f.ui.workspaceGitDiff)
        assertEquals("src/App.kt", f.ui.workspaceGitDiffPath)
        assertTrue(f.ui.previewDiffOpen)
        assertFalse(f.ui.workspaceGitDiffLoading)

        // A repeated non-forced load does not ask again; a forced refresh does.
        f.coordinator.loadDetail()
        assertEquals(1, f.link.detailCalls.size)
        f.coordinator.loadDetail(force = true)
        assertEquals(2, f.link.detailCalls.size)

        // Losing the entitlement clears every loaded value with zero further calls.
        f.unlocked = false
        f.coordinator.loadDetail()
        f.coordinator.loadDiff("src/App.kt")
        assertEquals(2, f.link.detailCalls.size)
        assertEquals(1, f.link.diffCalls.size)
        assertNull(f.ui.workspaceGitDetail)
        assertNull(f.ui.workspaceGitDiff)
        assertFalse(f.ui.previewDiffOpen)

        // Reload after becoming unlocked again, then verify session switch clears all.
        f.unlocked = true
        f.coordinator.loadDetail()
        f.coordinator.openPreviewDiff("src/App.kt")
        assertNotNull(f.ui.workspaceGitDetail)
        assertNotNull(f.ui.workspaceGitDiff)
        assertTrue(f.ui.previewDiffOpen)

        f.state.value = f.ui.copy(selectedSessionId = "s2")
        f.coordinator.sessionChanged()
        assertNull(f.ui.workspaceGitDetail)
        assertNull(f.ui.workspaceGitDiff)
        assertNull(f.ui.workspaceGitDiffPath)
        assertFalse(f.ui.previewDiffOpen)
    }

    @Test
    fun `old host null git answers do not error`() {
        val f = GitFixture()
        f.unlocked = true
        f.link.detailResult = null
        f.link.diffResult = null
        f.coordinator.loadDetail()
        f.coordinator.loadDiff("src/App.kt")

        assertNull(f.ui.workspaceGitDetail)
        assertNull(f.ui.workspaceGitDetailError)
        assertFalse(f.ui.workspaceGitDetailLoading)
        assertNull(f.ui.workspaceGitDiff)
        assertNull(f.ui.workspaceGitDiffError)
        assertFalse(f.ui.workspaceGitDiffLoading)

        // Once the host said NOT_IMPLEMENTED, a non-forced reload stays quiet.
        f.coordinator.loadDetail()
        assertEquals(1, f.link.detailCalls.size)
    }

    @Test
    fun `background task cache merges frames without regressing terminal state`() {
        val cache = SessionBackgroundTaskCache()
        val running = SessionBackgroundTask(
            id = "job-1",
            kind = "shell",
            label = "build",
            status = SessionBackgroundTaskStatus.RUNNING,
            startedAt = 1_000L,
        )
        val settled = running.copy(
            status = SessionBackgroundTaskStatus.COMPLETED,
            finishedAt = 5_000L,
            exitCode = 0,
        )
        val staleRunning = running.copy(status = SessionBackgroundTaskStatus.RUNNING)

        var tasks = cache.apply(
            "s1",
            SessionBackgroundTasksFrame(sessionId = "s1", tasks = listOf(running)),
        )
        assertEquals(SessionBackgroundTaskStatus.RUNNING, tasks.single().status)

        tasks = cache.apply(
            "s1",
            SessionBackgroundTasksFrame(sessionId = "s1", tasks = listOf(settled)),
        )
        assertEquals(SessionBackgroundTaskStatus.COMPLETED, tasks.single().status)
        assertEquals(5_000L, tasks.single().finishedAt)

        // A stale poll must not walk the settled task back to running.
        tasks = cache.apply(
            "s1",
            SessionBackgroundTasksFrame(sessionId = "s1", tasks = listOf(staleRunning)),
        )
        assertEquals(SessionBackgroundTaskStatus.COMPLETED, tasks.single().status)
        assertEquals(5_000L, tasks.single().finishedAt)
        assertEquals(0, tasks.single().exitCode)

        // A frame for another session cannot overwrite this one's list.
        val beforeOther = cache.tasksFor("s1")
        assertEquals(
            beforeOther,
            cache.apply(
                "s1",
                SessionBackgroundTasksFrame(
                    sessionId = "other",
                    tasks = listOf(running.copy(id = "job-2")),
                ),
            ),
        )
        assertTrue(cache.tasksFor("s2").isEmpty())

        // Another session keeps its own list.
        val other = cache.apply(
            "s2",
            SessionBackgroundTasksFrame(sessionId = "s2", tasks = listOf(running.copy(id = "job-3"))),
        )
        assertEquals(1, other.size)
        assertEquals(listOf("job-1"), cache.tasksFor("s1").map { it.id })

        // An older host's null frame hides the card for that session only.
        assertTrue(cache.apply("s1", null).isEmpty())
        assertTrue(cache.tasksFor("s1").isEmpty())
        assertEquals(listOf("job-3"), cache.tasksFor("s2").map { it.id })

        cache.clear()
        assertTrue(cache.tasksFor("s2").isEmpty())
    }

    @Test
    fun `remote delegation decision matrix and pending switch transitions`() {
        val localSame = RemoteDelegationEndpoint(
            hostId = "h1",
            hostName = "Studio",
            engine = "dsh",
            sessionId = "caller",
            archived = false,
        )
        val decisionSame = RemoteDelegationPortal.decide(
            currentHostId = "h1",
            currentEngine = "dsh",
            destination = localSame,
            hostOnline = true,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.SelectSession("caller", false), decisionSame)

        val crossEngine = RemoteDelegationPortal.decide(
            currentHostId = "h1",
            currentEngine = "dsh",
            destination = localSame.copy(engine = "codex", archived = true),
            hostOnline = true,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.SwitchEngine("codex", "caller", true), crossEngine)

        val remoteOnline = RemoteDelegationPortal.decide(
            currentHostId = "h1",
            currentEngine = "dsh",
            destination = localSame.copy(hostId = "h2", hostName = "Lab", engine = "claude"),
            hostOnline = true,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.SwitchHost("h2", "claude", "caller", false), remoteOnline)

        val remoteOfflineCached = RemoteDelegationPortal.decide(
            currentHostId = "h1",
            currentEngine = "dsh",
            destination = localSame.copy(hostId = "h2", hostName = "Lab", engine = "claude"),
            hostOnline = false,
            cacheAvailable = true,
        )
        assertEquals(
            RemoteDelegationDecision.OpenOfflineCache("h2", "claude", "caller", "Lab"),
            remoteOfflineCached,
        )

        val remoteOfflineEmpty = RemoteDelegationPortal.decide(
            currentHostId = "h1",
            currentEngine = "dsh",
            destination = localSame.copy(hostId = "h2", hostName = "Lab", engine = "claude"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.StayOffline("Lab"), remoteOfflineEmpty)
        assertTrue(RemoteDelegationPortal.offlineNotice("Lab").isNotBlank())
        assertFalse(RemoteDelegationPortal.offlineNotice("Lab", "zh-CN").isBlank())
        assertFalse(RemoteDelegationPortal.offlineNotice("Lab", "en-US").isBlank())

        // Pending hop survives a successful engine switch and clears on failure.
        val pending = PendingDelegationSelection(
            hostId = "h1",
            engine = "codex",
            sessionId = "caller",
            archived = true,
        )
        assertTrue(DelegationRouting.shouldSelectAfterSwitch(pending, "h1", "codex"))
        assertFalse(DelegationRouting.shouldSelectAfterSwitch(pending, "h1", "dsh"))
        assertFalse(DelegationRouting.shouldSelectAfterSwitch(pending, "h2", "codex"))
        assertEquals(pending, DelegationRouting.pendingAfterSwitchResult(pending, true))
        assertNull(DelegationRouting.pendingAfterSwitchResult(pending, false))

        // Unknown wire engines cannot be routed; same-engine targets keep their surface.
        assertNull(DelegationRouting.agentTargetFor("unknown", null))
        val cli = AgentTarget(AgentEngine.CLAUDE, AgentSurface.CLI)
        assertEquals(cli, DelegationRouting.agentTargetFor("claude", cli))
        assertEquals(
            AgentTarget(AgentEngine.CLAUDE, AgentSurface.CLI),
            DelegationRouting.agentTargetFor("claude", AgentTarget(AgentEngine.DSH)),
        )

        val provenance = DelegationProvenance(
            delegationId = "d1",
            route = "wan",
            callerHostId = "h1",
            callerHostName = "Studio",
            callerEngine = "codex",
            callerSessionId = "caller",
        )
        val pendingFromProvenance = PendingDelegationSelection.fromProvenance(provenance)
        assertEquals("h1", pendingFromProvenance.hostId)
        assertEquals("codex", pendingFromProvenance.engine)
        assertEquals("caller", pendingFromProvenance.sessionId)
        assertFalse(pendingFromProvenance.archived)
    }

    @Test
    fun `ui state git gate matches the kit unlock matrix`() {
        val base = UiState(selectedSessionId = "s1")
        assertFalse(base.gitDetailUnlocked)

        val paid = base.copy(
            account = me.shirazu.dshmizar.AccountUiState(
                phase = me.shirazu.dshmizar.AccountPhase.READY,
                session = me.shirazu.mizar.kit.account.AccountSession(
                    token = "token",
                    profile = me.shirazu.mizar.kit.account.AccountUser(
                        id = "a1",
                        username = "operator",
                        email = "operator@example.com",
                        plan = "paid",
                    ),
                ),
            ),
        )
        assertTrue(paid.gitDetailUnlocked)
        assertFalse("local kernel is always locked", paid.copy(localAgentActive = true).gitDetailUnlocked)
        assertTrue(base.copy(isLocalNetwork = true).gitDetailUnlocked)
        assertTrue(
            base.copy(
                serverSelection = me.shirazu.mizar.kit.ServerSelection(
                    mode = me.shirazu.mizar.kit.ServerMode.SELF_HOSTED,
                    origin = "https://relay.example",
                ),
            ).gitDetailUnlocked,
        )
        assertTrue(
            me.shirazu.mizar.kit.workspaceGitDetailUnlocked(
                isLocalAgent = false,
                isPaid = true,
                isLocalNetwork = false,
                isSelfHosted = false,
            ),
        )
        assertFalse(
            me.shirazu.mizar.kit.workspaceGitDetailUnlocked(
                isLocalAgent = true,
                isPaid = true,
                isLocalNetwork = true,
                isSelfHosted = true,
            ),
        )
    }

    @Test
    fun `cached transcript path mirrors the conversation cache naming`() {
        val root = Files.createTempDirectory("mizar-delegation-cache-test").toFile()
        try {
            val file = cachedTranscriptFile(root, "host/one", "session:two")
            assertEquals("host_one", file.parentFile?.name)
            assertEquals("session_two.json", file.name)
            assertFalse(file.exists())
            file.parentFile?.mkdirs()
            file.writeText("{}")
            assertTrue(
                cachedTranscriptFile(root, "host/one", "session:two").isFile,
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
