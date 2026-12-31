package me.shirazu.dshmizar.e2e

import android.app.Application
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.shirazu.dshmizar.AppViewModel
import me.shirazu.dshmizar.BuildConfig
import me.shirazu.dshmizar.FilePreviewKind
import me.shirazu.dshmizar.Phase
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.domain.StashCoordinator
import me.shirazu.dshmizar.store.SentMediaStore
import me.shirazu.mizar.kit.ApprovalOutcome
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.NarrativeState
import me.shirazu.mizar.kit.OkHttpStashTransport
import me.shirazu.mizar.kit.PairedHost
import me.shirazu.mizar.kit.PairingTarget
import me.shirazu.mizar.kit.QuestionAnswer
import me.shirazu.mizar.kit.StashCredentials
import me.shirazu.mizar.kit.StashEnvelope
import me.shirazu.mizar.kit.StashFileStore
import me.shirazu.mizar.kit.WIRE_JSON
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The isolated device end-to-end walkthrough.
 *
 * `scripts/e2e-isolated.sh` starts the loopback mock account service and the
 * drivable mock host under a throwaway HOME, then runs this class on the emulator
 * with the mock endpoints as instrumentation arguments. Everything below goes
 * through the real Android client stack: the production [AppViewModel], encrypted
 * credential/account stores, OkHttp WebSocket and pairing clients, the vendored
 * Mizar-Core FFI, conversation/narrative reducers, preview cache, upload
 * sequencer, stash crypto and local mode. The only remote endpoints are the two
 * loopback mocks reached through `10.0.2.2`.
 *
 * The script additionally asserts the mock host log contains every protocol
 * method and that no golden or production relay was touched.
 */
@RunWith(AndroidJUnit4::class)
class IsolatedMockHostE2ETest {

    private val args = InstrumentationRegistry.getArguments()
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun requireArg(name: String): String =
        args.getString(name)?.takeIf { it.isNotBlank() }
            ?: throw AssertionError("missing instrumentation argument -e $name")

    private fun hostBaseUrl(): String = requireArg("hostBaseUrl").trimEnd('/')

    private fun http(method: String, url: String, body: String? = null): String {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 10_000
            if (body != null) {
                doOutput = true
                setRequestProperty("content-type", "application/json")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                throw AssertionError("$method $url answered $status: $text")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun health(): JsonObject =
        WIRE_JSON.parseToJsonElement(http("GET", "${hostBaseUrl()}/health")).jsonObject

    private fun rpcCount(method: String): Int {
        val rpc = health()["rpc"]?.jsonObject ?: return 0
        return rpc[method]?.jsonPrimitive?.intOrNull ?: 0
    }

    private fun healthCount(name: String): Int =
        health()[name]?.jsonPrimitive?.intOrNull ?: 0

    private fun awaitState(
        model: AppViewModel,
        timeoutMillis: Long,
        label: String,
        predicate: (UiState) -> Boolean,
    ): UiState {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var last = model.state.value
        while (SystemClock.elapsedRealtime() < deadline) {
            last = model.state.value
            if (predicate(last)) return last
            SystemClock.sleep(50)
        }
        throw AssertionError(
            "timed out after ${timeoutMillis}ms waiting for $label: " +
                "phase=${last.phase}, selected=${last.selectedSessionId}, problem=${last.problem}, " +
                "accountError=${last.account.error}, previewFailure=${last.filePreview.failure}, " +
                "cacheRebuild=${last.cacheRebuild}",
        )
    }

    private fun awaitCondition(timeoutMillis: Long, label: String, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var lastError: Throwable? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            try {
                if (predicate()) return
            } catch (error: Throwable) {
                lastError = error
            }
            SystemClock.sleep(100)
        }
        throw AssertionError(
            "timed out after ${timeoutMillis}ms waiting for $label" +
                (lastError?.let { " (last error: ${it.message})" } ?: ""),
        )
    }

    @Test
    fun deviceMainFlowsRunAgainstIsolatedLoopbackFixtures() = runBlocking(Dispatchers.IO) {
        val accountBase = requireArg("accountBase")
        assertEquals(
            "the APK must be built against the loopback account mock",
            accountBase,
            BuildConfig.ACCOUNT_BASE_URL,
        )
        val hostAuthority = requireArg("hostAuthority")
        val pairCode = args.getString("pairCode") ?: "MOCK-1234"
        val base = hostBaseUrl()

        val model = AppViewModel(app)

        // Sign in against the isolated account service. This is also what opens the
        // relay gate for pairing in the production state machine.
        model.loginAccount("shirazu", "mizar-test-password")
        awaitState(model, 20_000, "account sign-in against isolated account mock") { state ->
            state.account.session?.profile?.username == "shirazu"
        }

        // Pair through the production pairing client (hello + code exchange), then
        // dial the direct endpoint, complete the handshake, read host.info/catalogs
        // and the session directory.
        model.pair(
            PairingTarget(
                authority = hostAuthority,
                code = pairCode,
                hostName = "Mock Studio",
                protocolVersion = 1,
                baseUrl = null,
            ),
            "Android E2E",
        )
        val connected = awaitState(model, 30_000, "pair, connect and session directory") { state ->
            state.phase == Phase.READY &&
                state.host?.hostId == "mock-host-1" &&
                state.sessions.any { it.sessionId == "mock-session-1" } &&
                state.sessions.any { it.sessionId == "mock-session-2" } &&
                state.sessions.any { it.sessionId == "dsh:mock-narrative-1" }
        }
        assertTrue("the direct loopback link is treated as a LAN link", connected.isLocalNetwork)
        assertTrue("direct link unlocks attachments and git detail", connected.advancedFeaturesUnlocked)
        awaitCondition(10_000, "pairing reached the mock host") {
            healthCount("hellos") >= 1 && rpcCount("session.list") >= 1
        }

        // Session list -> open: read the catalog, session.messages and the turn.
        model.selectSession("mock-session-1")
        awaitState(model, 15_000, "open mock-session-1") { state ->
            state.selectedSessionId == "mock-session-1" &&
                state.conversation.any { item ->
                    item is ConversationItem.Message &&
                        item.role == ConversationItem.Role.ASSISTANT &&
                        item.text.contains("normalises")
                }
        }

        // Pending approvals/questions: refresh from interactions.pending, answer both.
        model.refreshInteractions()
        awaitState(model, 10_000, "pending approval and question") { state ->
            state.pending?.approvals?.any { it.requestId == "request-1" } == true &&
                state.pending?.questions?.any { it.callId == "call-2" } == true
        }
        model.answerApproval("request-1", ApprovalOutcome.ALLOWED_ONCE)
        awaitState(model, 10_000, "approval answered and re-read") { state ->
            state.pending?.approvals?.none { it.requestId == "request-1" } == true
        }
        model.answerQuestions(
            "call-2",
            listOf(QuestionAnswer(id = "question-1", selected = listOf("Android"))),
        )
        awaitState(model, 10_000, "question answered and re-read") { state ->
            state.pending?.questions?.none { it.callId == "call-2" } == true
        }
        awaitCondition(10_000, "interaction answers reached the mock host") {
            rpcCount("approval.answer") >= 1 && rpcCount("question.answer") >= 1
        }

        // Delivered files: session files page + text and image previews via file.stat/file.read.
        model.openFilePreview("docs/notes.txt", "notes.txt")
        val textPreview = awaitState(model, 10_000, "text preview") { state ->
            val preview = state.filePreview
            preview.open && !preview.loading && preview.failure == null &&
                preview.kind == FilePreviewKind.TEXT &&
                preview.text?.contains("pairing code is normalised") == true
        }
        assertTrue("text preview source stays on disk", textPreview.filePreview.sourceFile?.isFile == true)

        model.openFilePreview("docs/report.png", "report.png")
        val imagePreview = awaitState(model, 10_000, "image preview") { state ->
            val preview = state.filePreview
            preview.open && !preview.loading && preview.failure == null &&
                preview.kind == FilePreviewKind.IMAGE &&
                preview.byteSize > 0 && (preview.sourceFile?.length() ?: 0L) > 0L
        }
        assertTrue("image preview source stays on disk", imagePreview.filePreview.sourceFile?.isFile == true)
        model.closeFilePreview()

        awaitState(model, 10_000, "session files page populated") { state ->
            val files = state.sessionFiles
            files.outputs.any { it.path == "docs/report.png" } &&
                files.previewHistory.any { it.item.target.file.path == "docs/notes.txt" }
        }

        // Git detail + unified diff through session.workspaceGitDetail / workspaceGitDiff.
        model.loadWorkspaceGitDetail(force = true)
        awaitState(model, 10_000, "git detail") { state ->
            state.workspaceGitDetail?.entries?.any { it.path == "src/PairingUri.kt" } == true
        }
        model.openPreviewDiff("src/PairingUri.kt")
        awaitState(model, 10_000, "git diff opened from preview") { state ->
            state.previewDiffOpen &&
                state.workspaceGitDiff?.path == "src/PairingUri.kt" &&
                state.workspaceGitDiff?.patch?.contains("+new value") == true
        }
        model.closePreviewDiff()
        awaitCondition(10_000, "preview and diff methods reached the mock host") {
            rpcCount("file.read") >= 2 &&
                rpcCount("session.workspaceGitDetail") >= 1 &&
                rpcCount("session.workspaceGitDiff") >= 1
        }

        // Attachment upload + prompt + sent-media archive. The mock host advertises a
        // 4-byte chunk size, so this exercises multiple upload.chunk calls, finish,
        // the prompt attachmentIds path, and the local archive copy that survives
        // cache clearing.
        val uploadFile = File(app.cacheDir, "e2e-notes-${System.currentTimeMillis()}.txt").apply {
            writeText("The E2E attachment travels through upload.begin/chunk/finish.\n")
        }
        model.addAttachment(uploadFile, "e2e-notes.txt", "file", null)
        val ready = awaitState(model, 15_000, "attachment uploaded") { state ->
            state.attachments.size == 1 &&
                state.attachments.single().readyId != null &&
                !state.attachmentBusy
        }
        assertTrue("upload capabilities came from the mock host", ready.attachmentCapabilities != null)

        val mediaPrompt = "E2E media prompt ${System.currentTimeMillis()}"
        model.sendPrompt(mediaPrompt)
        val archived = awaitState(model, 20_000, "sent media archived after accepted prompt") { state ->
            state.sentMediaRevision > 0 && state.attachments.isEmpty()
        }
        assertTrue("sent media revision advanced", archived.sentMediaRevision > 0)
        awaitState(model, 15_000, "prompt recorded in the open conversation") { state ->
            state.conversation.any { item ->
                item is ConversationItem.Message &&
                    item.role == ConversationItem.Role.USER &&
                    item.text.contains(mediaPrompt)
            }
        }
        val sentBundles = SentMediaStore(app).bundles("mock-session-1", mediaPrompt)
        assertTrue("sent media bundle persisted under its prompt", sentBundles.isNotEmpty())
        assertTrue(
            "sent media copies exist under filesDir/sent-media",
            sentBundles.any { bundle -> bundle.items.isNotEmpty() },
        )
        val sentMediaRoot = File(app.filesDir, "sent-media")
        assertTrue("sent-media directory holds archived bytes", sentMediaRoot.walkTopDown().any { it.isFile })
        awaitCondition(10_000, "upload and prompt methods reached the mock host") {
            rpcCount("upload.capabilities") >= 1 &&
                rpcCount("upload.begin") >= 1 &&
                rpcCount("upload.chunk") >= 2 &&
                rpcCount("upload.finish") >= 1 &&
                rpcCount("session.prompt") >= 1
        }

        // Narrative session: prompt triggers the mock host's narrative timeline
        // (updates + answer deltas). Watch the real reducer move through a running
        // segment to a final answer, not just reload a settled snapshot.
        model.selectSession("dsh:mock-narrative-1")
        awaitState(model, 15_000, "open narrative session") { state ->
            state.selectedSessionId == "dsh:mock-narrative-1" &&
                state.narrative?.segments?.any { it.segmentId == "turn-1-seg-0" } == true
        }
        val narrativePrompt = "E2E narrative prompt ${System.currentTimeMillis()}"
        model.sendPrompt(narrativePrompt)
        val deadline = SystemClock.elapsedRealtime() + 20_000
        var sawRunning = false
        var sawFinal = false
        var lastNarrative: NarrativeState? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val narrative = model.state.value.narrative
            lastNarrative = narrative
            val turn2 = narrative?.segments?.firstOrNull { it.segmentId == "turn-2-seg-0" }
            if (turn2?.phase == NarrativePhase.RUNNING) sawRunning = true
            val answer = narrative?.answers?.values?.firstOrNull { it.segmentId == "turn-2-seg-0" }
            if (turn2?.phase == NarrativePhase.COMPLETED &&
                answer?.final == true &&
                answer.text.contains("PairingUri.parse") &&
                answer.text.contains("回归测试")
            ) {
                sawFinal = true
                break
            }
            SystemClock.sleep(50)
        }
        assertTrue("narrative stream showed a running segment (last=$lastNarrative)", sawRunning)
        assertTrue("narrative stream reached the final answer (last=$lastNarrative)", sawFinal)
        awaitCondition(10_000, "second prompt and narrative stream calls reached the mock host") {
            rpcCount("session.prompt") >= 2 && rpcCount("session.narrative") >= 1
        }

        // Stop the turn through session.cancel.
        val cancelsBefore = rpcCount("session.cancel")
        model.cancelTurn()
        awaitCondition(10_000, "stop reached the mock host") {
            rpcCount("session.cancel") > cancelsBefore
        }

        // Reconnect: drop the live socket on the host, let the production reconnect
        // loop redial, handshake again and re-read the directory.
        val connectedAtBefore = model.state.value.connectedAtMillis
        val hellosBefore = healthCount("hellos")
        http("POST", "${hostBaseUrl()}/ctl/drop", "{}")
        awaitCondition(20_000, "mock host saw a second hello after reconnect") {
            healthCount("hellos") >= hellosBefore + 1
        }
        val reconnected = awaitState(model, 20_000, "app reconnected and READY") { state ->
            state.phase == Phase.READY &&
                !state.reconnecting &&
                state.connectedAtMillis != null &&
                state.connectedAtMillis != connectedAtBefore
        }
        assertEquals("mock-host-1", reconnected.host?.hostId)
        assertEquals(
            "one live client after reconnect",
            1,
            health()["clients"]?.jsonPrimitive?.intOrNull ?: -1,
        )

        // Archive through session.archive; the row leaves the list and refresh.
        model.archiveSession("mock-session-2")
        awaitState(model, 15_000, "archive removed mock-session-2") { state ->
            state.sessions.none { it.sessionId == "mock-session-2" }
        }
        awaitCondition(10_000, "archive reached the mock host") {
            rpcCount("session.archive") >= 1
        }

        // Clear cache: rebuild every transcript from the host, then clear file caches
        // and prove the locally sent media archive survived both.
        val cacheRoot = File(app.filesDir, "conversation-cache")
        assertTrue("conversation cache exists before clearing", cacheRoot.exists())
        val messagesBefore = rpcCount("session.messages")
        var rebuiltSessions = -1
        var rebuildReached = false
        val rebuilt = CountDownLatch(1)
        model.clearSessionDataAndReload { sessions, reached ->
            rebuiltSessions = sessions
            rebuildReached = reached
            rebuilt.countDown()
        }
        assertTrue("cache rebuild callback arrived", rebuilt.await(30, TimeUnit.SECONDS))
        assertTrue("cache rebuild reached the host", rebuildReached)
        assertTrue("cache rebuild confirmed at least one session", rebuiltSessions >= 1)
        awaitState(model, 10_000, "cache rebuild state completed") { state ->
            state.cacheRebuild.completed && !state.cacheRebuild.running
        }
        assertTrue(
            "clear cache re-read session pages",
            rpcCount("session.messages") > messagesBefore,
        )
        assertTrue(
            "sent media bundle survived conversation cache rebuild",
            SentMediaStore(app).bundles("mock-session-1", mediaPrompt).isNotEmpty(),
        )

        model.clearFileCache()
        awaitCondition(15_000, "file preview cache cleared") {
            val previewCache = File(app.filesDir, "preview-cache")
            !previewCache.exists() || previewCache.walkTopDown().none { entry -> entry.isFile }
        }
        assertTrue(
            "sent media copies survived clearFileCache",
            sentMediaRoot.walkTopDown().any { it.isFile },
        )
        assertTrue(
            "sent media index survived clearFileCache",
            SentMediaStore(app).bundles("mock-session-1", mediaPrompt).isNotEmpty(),
        )

        // Stash: seal a valid bundle locally, serve it through the loopback relay
        // route, then run the production coordinator (HTTP pull, decrypt, persist,
        // ACK). This uses the same crypto and file store as the relay pairing path.
        val room = "X43A3N64Q9FE"
        val deviceToken = "mz_fixture000000000000000000000000000000000000000000"
        val stashHostId = "mock-host-1"
        val stashDeviceId = "mock-device-1"
        val bundleId = "e2e-bundle-1"
        val createdAt = 1_800_000_000_000L
        val creds = requireNotNull(StashCredentials.from(deviceToken, room)) {
            "stash credentials could not be derived"
        }
        val plaintext = """
            {"v":1,"bundleId":"$bundleId","room":"$room","hostId":"$stashHostId","deviceId":"$stashDeviceId","epoch":7,"createdAt":$createdAt,"turns":[{"sessionId":"mock-session-1","turn":9,"startedAt":1700000000000,"endedAt":1700000005000,"state":11,"interval":3,"textSeq":4,"truncated":false,"entries":[{"interval":1,"state":1,"text":"","final":false},{"interval":3,"state":6,"text":"stashed result","final":true}]}]}
        """.trimIndent()
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val envelope = StashEnvelope.seal(
            plaintext.toByteArray(Charsets.UTF_8),
            creds.key,
            nonce,
            StashEnvelope.aad(room, stashHostId, stashDeviceId, bundleId, createdAt),
        )
        val stashBase = "$base/r/$room"
        http(
            "POST",
            "$base/ctl/stash",
            buildJsonObject {
                putJsonArray("bundles") {
                    add(
                        buildJsonObject {
                            put("bundleId", bundleId)
                            put("sessionId", "mock-session-1")
                            put("createdAt", createdAt)
                            put("bytes", plaintext.toByteArray(Charsets.UTF_8).size)
                            put("envelope", Base64.getEncoder().encodeToString(envelope))
                        },
                    )
                }
            }.toString(),
        )
        val stashDir = File(app.filesDir, "MizarStash-e2e-${System.currentTimeMillis()}")
        val stashStore = StashFileStore(stashDir)
        val stashNotes = mutableListOf<String>()
        val stash = StashCoordinator(
            store = stashStore,
            sessionHeaders = { emptyMap() },
            note = { stashNotes += it },
            transport = OkHttpStashTransport(),
        )
        val stashHost = PairedHost(
            hostId = stashHostId,
            hostName = "Mock Studio",
            baseUrl = stashBase,
            deviceId = stashDeviceId,
            deviceToken = deviceToken,
            pairedAtMillis = createdAt,
            serverScope = "selfhost:$stashBase",
        )
        val stashResult = stash.pull(stashHost, emptySet(), force = true)
        assertNotNull("stash pull returned a result (notes=$stashNotes)", stashResult)
        assertEquals("pulled bundle count (notes=$stashNotes)", 1, stashResult!!.pulled)
        assertEquals("opened bundle count (notes=$stashNotes)", 1, stashResult.opened)
        assertNull("stash pull was not deferred", stashResult.deferred)
        assertFalse("stash ACK was delivered", stashResult.ackPending)
        assertNotNull("stash state committed", stashResult.state)
        val stashState = stashResult.state!!
        assertTrue(
            "stashed replay kept its bundle and final answer",
            stashState.replays.any { replay ->
                replay.bundleId == bundleId &&
                    replay.sessionId == "mock-session-1" &&
                    replay.entries.any { entry -> entry.text == "stashed result" }
            },
        )
        assertTrue("stashed index row inferred", stashState.sessionIndex.any { it.sessionId == "mock-session-1" })
        assertTrue("stash file persisted on device", stashDir.walkTopDown().any { it.isFile })
        assertEquals(
            "ACK drained the durable pending queue",
            emptyList<String>(),
            stashStore.pendingAckIds(stashHost.storageKey, creds.credentialEpoch),
        )
        awaitCondition(10_000, "stash pull and ACK reached the loopback relay route") {
            healthCount("stashPulls") >= 1 && healthCount("stashAcks") >= 1
        }
    }
}
