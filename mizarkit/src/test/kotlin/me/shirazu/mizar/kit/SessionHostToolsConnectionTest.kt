package me.shirazu.mizar.kit

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The P1-2 additive RPCs on [MizarConnection]: payload keys, tolerant decoding,
 * `NOT_IMPLEMENTED -> null`, and the locked gate making zero round trips.
 */
class SessionHostToolsConnectionTest {

    private fun connection(socket: WebSocketTransport): MizarConnection = MizarConnection(
        MizarConnection.Configuration(
            authority = "localhost:1234",
            token = "device-token",
            requestTimeoutMillis = 5_000,
        ),
    ) { socket }

    private val answeredRequests = java.util.IdentityHashMap<FakeSocket, Int>()

    private suspend fun nextRequest(socket: FakeSocket): String {
        val expected = (answeredRequests[socket] ?: 0) + 1
        withTimeout(3_000) { while (socket.requestIds().size < expected) delay(5) }
        answeredRequests[socket] = expected
        return socket.requestIds()[expected - 1]
    }

    private suspend fun <T> answered(
        socket: FakeSocket,
        result: String,
        call: suspend () -> T,
    ): T = coroutineScope {
        val pending = async { call() }
        val id = nextRequest(socket)
        socket.deliver(okFrame(id, WIRE_JSON.parseToJsonElement(result)))
        pending.await()
    }

    private suspend fun <T> refused(
        socket: FakeSocket,
        code: String,
        call: suspend () -> T,
    ): T = coroutineScope {
        val pending = async { call() }
        val id = nextRequest(socket)
        socket.deliver(errorFrame(code, id = id))
        pending.await()
    }

    private fun lastPayload(socket: FakeSocket): JsonObject? =
        (WIRE_JSON.parseToJsonElement(socket.sent.last()) as JsonObject)["payload"] as? JsonObject

    private fun lastMethod(socket: FakeSocket): String? =
        (WIRE_JSON.parseToJsonElement(socket.sent.last()) as JsonObject)["type"]?.jsonPrimitive?.content

    @Test
    fun `background tasks asks by session id tolerates aliases and returns reading order`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val frame = answered(
                socket,
                """
                {
                  "sessionId": "dsh:abc",
                  "tasks": [
                    {"id":"old","kind":"bash","label":"test","status":"complete","startedAt":1000,"finishedAt":5000,"exitCode":0},
                    {"id":"run","kind":"bash","label":"build","status":"in-progress","startedAt":2000},
                    {"id":"weird","kind":"bash","label":"future","status":"something-new","startedAt":500,"finishedAt":3000,"detail":"  why  "}
                  ]
                }
                """.trimIndent(),
            ) { connection.backgroundTasks("dsh:abc") }!!

            assertEquals("session.backgroundTasks", lastMethod(socket))
            assertEquals("dsh:abc", lastPayload(socket)?.get("sessionId")?.jsonPrimitive?.content)
            assertEquals("dsh:abc", frame.sessionId)
            assertEquals(listOf("run", "old", "weird"), frame.tasks.map { it.id })
            assertEquals(SessionBackgroundTaskStatus.RUNNING, frame.tasks[0].status)
            assertEquals(SessionBackgroundTaskStatus.COMPLETED, frame.tasks[1].status)
            assertEquals(SessionBackgroundTaskStatus.FAILED, frame.tasks[2].status)
            assertEquals("why", frame.tasks[2].detail)
            assertEquals(1_000L, frame.tasks[1].startedAt)
            assertEquals(5_000L, frame.tasks[1].finishedAt)
            assertEquals(0, frame.tasks[1].exitCode)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `workspace git detail asks by session id and decodes the change list`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val result = answered(
                socket,
                """
                {
                  "sessionId":"s1",
                  "detail":{
                    "branch":"main","detached":false,"head":"abc1234",
                    "files":2,"additions":5,"deletions":1,"truncated":true,
                    "entries":[
                      {"path":"src/Main.kt","oldPath":null,"status":"modified","additions":4,"deletions":1,"isBinary":false},
                      {"path":"src/New.kt","oldPath":null,"status":"added","additions":1,"deletions":0,"isBinary":false}
                    ]
                  }
                }
                """.trimIndent(),
            ) { connection.workspaceGitDetail("s1") }!!

            assertEquals("session.workspaceGitDetail", lastMethod(socket))
            assertEquals("s1", lastPayload(socket)?.get("sessionId")?.jsonPrimitive?.content)
            assertEquals("s1", result.sessionId)
            val detail = result.detail!!
            assertEquals("main", detail.branch)
            assertEquals("abc1234", detail.head)
            assertEquals(2, detail.entries.size)
            assertTrue(detail.truncated)
            assertEquals(WorkspaceGitStatus(2, 5, 1), detail.summary)

            val noRepo = answered(socket, """{"sessionId":"s1","detail":null}""") {
                connection.workspaceGitDetail("s1")
            }!!
            assertNull(noRepo.detail)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `workspace git diff carries the relative path and decodes the patch`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val result = answered(
                socket,
                """
                {
                  "sessionId":"s1",
                  "diff":{
                    "path":"src/Main.kt","status":"modified","additions":1,"deletions":1,
                    "isBinary":false,"truncated":true,
                    "patch":"@@ -1 +1 @@\n-old\n+new"
                  }
                }
                """.trimIndent(),
            ) { connection.workspaceGitDiff("s1", "src/Main.kt") }!!

            assertEquals("session.workspaceGitDiff", lastMethod(socket))
            val payload = lastPayload(socket)!!
            assertEquals("s1", payload["sessionId"]?.jsonPrimitive?.content)
            assertEquals("src/Main.kt", payload["path"]?.jsonPrimitive?.content)
            val diff = result.diff!!
            assertEquals("src/Main.kt", diff.path)
            assertEquals(WorkspaceGitFileStatus.MODIFIED, diff.status)
            assertTrue(diff.truncated)
            assertFalse(diff.isBinary)
            assertEquals("@@ -1 +1 @@\n-old\n+new", diff.patch)

            val binary = answered(
                socket,
                """{"sessionId":"s1","diff":{"path":"a.png","status":"untracked","isBinary":true,"patch":""}}""",
            ) { connection.workspaceGitDiff("s1", "a.png") }!!
            assertTrue(binary.diff!!.isBinary)
            assertEquals(WorkspaceGitFileStatus.UNTRACKED, binary.diff!!.status)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `an older host turns the new methods into null`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            assertNull(refused(socket, "NOT_IMPLEMENTED") { connection.backgroundTasks("s1") })
            assertNull(refused(socket, "NOT_IMPLEMENTED") { connection.workspaceGitDetail("s1") })
            assertNull(refused(socket, "NOT_IMPLEMENTED") { connection.workspaceGitDiff("s1", "a.txt") })
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `a real failure on the new methods is still thrown`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val error = assertThrows<MizarError> {
                runBlocking {
                    refused(socket, "REMOTE_ERROR") { connection.backgroundTasks("s1") }
                }
            }
            assertEquals("REMOTE_ERROR", error.code)
            assertFalse(error.isNotImplemented)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `a locked git detail gate makes zero round trips`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            // Free official relay: not local agent, not paid, not LAN, not self-hosted.
            assertNull(
                connection.workspaceGitDetailIfUnlocked(
                    sessionId = "s1",
                    isLocalAgent = false,
                    isPaid = false,
                    isLocalNetwork = false,
                    isSelfHosted = false,
                ),
            )
            assertNull(
                connection.workspaceGitDiffIfUnlocked(
                    sessionId = "s1",
                    path = "a.txt",
                    isLocalAgent = false,
                    isPaid = false,
                    isLocalNetwork = false,
                    isSelfHosted = false,
                ),
            )
            // Local agent stays locked even if a paid account is present.
            assertNull(
                connection.workspaceGitDetailIfUnlocked(
                    sessionId = "s1",
                    isLocalAgent = true,
                    isPaid = true,
                    isLocalNetwork = true,
                    isSelfHosted = true,
                ),
            )
            assertTrue(socket.requestIds().isEmpty(), "a locked gate must not send any request")
            assertEquals(1, socket.sent.size, "only hello went out")

            // Unlocked (self-hosted) does send the request and decode the answer.
            val result = answered(socket, """{"sessionId":"s1","detail":null}""") {
                connection.workspaceGitDetailIfUnlocked(
                    sessionId = "s1",
                    isLocalAgent = false,
                    isPaid = false,
                    isLocalNetwork = false,
                    isSelfHosted = true,
                )
            }!!
            assertEquals("s1", result.sessionId)
            assertEquals(1, socket.requestIds().size)
        } finally {
            connection.disconnect()
        }
    }
}
