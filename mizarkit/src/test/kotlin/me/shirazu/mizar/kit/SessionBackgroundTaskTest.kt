package me.shirazu.mizar.kit

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Wire contract for `session.backgroundTasks` and the pure ordering/merge helpers. */
class SessionBackgroundTaskTest {

    @Test
    fun `a frame decodes epoch milliseconds and optional endings`() {
        val frame = WIRE_JSON.decodeFromString<SessionBackgroundTasksFrame>(
            """
            {
              "sessionId": "s1",
              "tasks": [
                {
                  "id": "t1",
                  "kind": "shell",
                  "label": "npm test",
                  "status": "running",
                  "startedAt": 1700000000000
                },
                {
                  "id": "t2",
                  "kind": "shell",
                  "label": "build",
                  "status": "completed",
                  "startedAt": 1700000000000,
                  "finishedAt": 1700000005000,
                  "detail": "ok",
                  "exitCode": 0
                }
              ]
            }
            """.trimIndent(),
        )
        assertEquals("s1", frame.sessionId)
        val running = frame.tasks.first { it.id == "t1" }
        assertTrue(running.isRunning)
        assertEquals(1_700_000_000_000L, running.startedAt)
        assertEquals(1_700_000_000_000L, running.startedAtMillis)
        assertNull(running.finishedAt)
        assertNull(running.detail)
        assertNull(running.exitCode)

        val settled = frame.tasks.first { it.id == "t2" }
        assertEquals(SessionBackgroundTaskStatus.COMPLETED, settled.status)
        assertEquals(1_700_000_005_000L, settled.finishedAt)
        assertEquals(1_700_000_005_000L, settled.finishedAtMillis)
        assertEquals("ok", settled.detail)
        assertEquals(0, settled.exitCode)
    }

    @Test
    fun `status aliases normalise and unknown values degrade to failed`() {
        val expected = mapOf(
            "running" to SessionBackgroundTaskStatus.RUNNING,
            "in_progress" to SessionBackgroundTaskStatus.RUNNING,
            "in-progress" to SessionBackgroundTaskStatus.RUNNING,
            "pending" to SessionBackgroundTaskStatus.RUNNING,
            "started" to SessionBackgroundTaskStatus.RUNNING,
            "  STARTED  " to SessionBackgroundTaskStatus.RUNNING,
            "completed" to SessionBackgroundTaskStatus.COMPLETED,
            "complete" to SessionBackgroundTaskStatus.COMPLETED,
            "done" to SessionBackgroundTaskStatus.COMPLETED,
            "success" to SessionBackgroundTaskStatus.COMPLETED,
            "succeeded" to SessionBackgroundTaskStatus.COMPLETED,
            "killed" to SessionBackgroundTaskStatus.KILLED,
            "cancelled" to SessionBackgroundTaskStatus.KILLED,
            "canceled" to SessionBackgroundTaskStatus.KILLED,
            "stopped" to SessionBackgroundTaskStatus.KILLED,
            "terminated" to SessionBackgroundTaskStatus.KILLED,
            "failed" to SessionBackgroundTaskStatus.FAILED,
            "error" to SessionBackgroundTaskStatus.FAILED,
            "failure" to SessionBackgroundTaskStatus.FAILED,
            "banana" to SessionBackgroundTaskStatus.FAILED,
            "" to SessionBackgroundTaskStatus.FAILED,
        )
        for ((raw, status) in expected) {
            assertEquals(status, SessionBackgroundTaskStatus.fromWire(raw), raw)
        }
        assertEquals(SessionBackgroundTaskStatus.FAILED, SessionBackgroundTaskStatus.fromWire(null))

        val task = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"t","kind":"x","label":"odd","status":"banana","startedAt":10}""",
        )
        assertEquals(SessionBackgroundTaskStatus.FAILED, task.status)
        assertFalse(task.isRunning)

        val missing = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"t","kind":"x","label":"odd","startedAt":10}""",
        )
        assertEquals(SessionBackgroundTaskStatus.FAILED, missing.status)

        val numeric = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"t","status":3,"startedAt":10}""",
        )
        assertEquals(SessionBackgroundTaskStatus.FAILED, numeric.status)
    }

    @Test
    fun `detail is trimmed and blank details read as absent`() {
        val trimmed = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"a","status":"failed","startedAt":1,"detail":"  boom  "}""",
        )
        assertEquals("boom", trimmed.detail)

        val blank = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"b","status":"failed","startedAt":1,"detail":"   "}""",
        )
        assertNull(blank.detail)

        val absent = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"c","status":"failed","startedAt":1,"detail":null}""",
        )
        assertNull(absent.detail)
    }

    @Test
    fun `timestamps accept integral and fractional JSON numbers`() {
        val task = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"a","status":"running","startedAt":1700000000000,"finishedAt":1700000000500.0}""",
        )
        assertEquals(1_700_000_000_000L, task.startedAt)
        assertEquals(1_700_000_000_500L, task.finishedAt)

        val fractional = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"b","status":"running","startedAt":1700000000000.5}""",
        )
        assertEquals(1_700_000_000_000L, fractional.startedAt)

        val noStart = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"c","status":"running"}""",
        )
        assertEquals(0L, noStart.startedAt)
        assertNull(noStart.finishedAt)

        val code = WIRE_JSON.decodeFromString<SessionBackgroundTask>(
            """{"id":"d","status":"failed","startedAt":1,"exitCode":127.0}""",
        )
        assertEquals(127, code.exitCode)
    }

    @Test
    fun `frame decoding tolerates missing fields and bad task entries`() {
        val empty = WIRE_JSON.decodeFromString<SessionBackgroundTasksFrame>("""{}""")
        assertEquals("", empty.sessionId)
        assertTrue(empty.tasks.isEmpty())

        val mixed = WIRE_JSON.decodeFromString<SessionBackgroundTasksFrame>(
            """
            {
              "sessionId": "s1",
              "tasks": [
                {"kind": "no-id"},
                {"id": "ok", "status": "running", "startedAt": 5, "future": {"x": 1}}
              ]
            }
            """.trimIndent(),
        )
        assertEquals(listOf("ok"), mixed.tasks.map { it.id })

        val wrong = WIRE_JSON.decodeFromString<SessionBackgroundTasksFrame>(
            """{"sessionId":"s1","tasks":42}""",
        )
        assertTrue(wrong.tasks.isEmpty())
    }

    @Test
    fun `frame decoding orders running first then finished by end or start`() {
        val frame = WIRE_JSON.decodeFromString<SessionBackgroundTasksFrame>(
            """
            {
              "sessionId": "s1",
              "tasks": [
                {"id":"old","status":"completed","startedAt":1,"finishedAt":5},
                {"id":"new","status":"killed","startedAt":2,"finishedAt":30},
                {"id":"run","status":"running","startedAt":20},
                {"id":"run-newer","status":"pending","startedAt":40},
                {"id":"no-finish","status":"failed","startedAt":25}
              ]
            }
            """.trimIndent(),
        )
        assertEquals(
            listOf("run-newer", "run", "new", "no-finish", "old"),
            frame.tasks.map { it.id },
        )
    }

    @Test
    fun `ordered sorts running newest first and finished by time descending`() {
        fun task(id: String, status: SessionBackgroundTaskStatus, start: Long, finish: Long? = null) =
            SessionBackgroundTask(
                id = id,
                kind = "shell",
                label = id,
                status = status,
                startedAt = start,
                finishedAt = finish,
            )

        val running = task("r", SessionBackgroundTaskStatus.RUNNING, 20)
        val older = task("a", SessionBackgroundTaskStatus.COMPLETED, 1, 5)
        val newer = task("b", SessionBackgroundTaskStatus.KILLED, 2, 30)
        assertEquals(listOf("r", "b", "a"), SessionBackgroundTask.ordered(listOf(older, newer, running)).map { it.id })
    }

    @Test
    fun `merge never walks a terminal status back to running`() {
        val settled = SessionBackgroundTask(
            id = "j1",
            kind = "bash",
            label = "npm test",
            status = SessionBackgroundTaskStatus.COMPLETED,
            startedAt = 1_000,
            finishedAt = 5_000,
            detail = "ok",
            exitCode = 0,
        )
        val lateRegister = SessionBackgroundTask(
            id = "j1",
            status = SessionBackgroundTaskStatus.RUNNING,
            startedAt = 2_000,
            finishedAt = null,
            detail = "running again?",
        )
        val merged = SessionBackgroundTask.merge(listOf(settled), listOf(lateRegister)).single()
        assertEquals(SessionBackgroundTaskStatus.COMPLETED, merged.status)
        assertEquals(5_000L, merged.finishedAt)
        assertEquals("ok", merged.detail)
        assertEquals(0, merged.exitCode)
        assertEquals(1_000L, merged.startedAt)
        assertEquals("npm test", merged.label)
        assertEquals("bash", merged.kind)
    }

    @Test
    fun `merge folds settlements forward and fills missing labels`() {
        val running = SessionBackgroundTask(
            id = "j1",
            status = SessionBackgroundTaskStatus.RUNNING,
            startedAt = 0,
        )
        val settled = SessionBackgroundTask(
            id = "j1",
            kind = "bash",
            label = "build",
            status = SessionBackgroundTaskStatus.KILLED,
            startedAt = 1_000,
            finishedAt = 5_000,
            detail = "cancelled",
            exitCode = 130,
        )
        val merged = SessionBackgroundTask.merge(listOf(running), listOf(settled)).single()
        assertEquals("bash", merged.kind)
        assertEquals("build", merged.label)
        assertEquals(1_000L, merged.startedAt)
        assertEquals(SessionBackgroundTaskStatus.KILLED, merged.status)
        assertEquals(5_000L, merged.finishedAt)
        assertEquals("cancelled", merged.detail)
        assertEquals(130, merged.exitCode)

        val olderSettle = settled.copy(status = SessionBackgroundTaskStatus.FAILED, finishedAt = 4_000)
        assertEquals(
            SessionBackgroundTaskStatus.KILLED,
            SessionBackgroundTask.merge(listOf(merged), listOf(olderSettle)).single().status,
        )

        val newerSettle = settled.copy(status = SessionBackgroundTaskStatus.FAILED, finishedAt = 6_000, detail = "boom")
        val newer = SessionBackgroundTask.merge(listOf(merged), listOf(newerSettle)).single()
        assertEquals(SessionBackgroundTaskStatus.FAILED, newer.status)
        assertEquals(6_000L, newer.finishedAt)
        assertEquals("boom", newer.detail)
    }

    @Test
    fun `merge adds new tasks and orders the result`() {
        val first = SessionBackgroundTask(
            id = "a",
            status = SessionBackgroundTaskStatus.COMPLETED,
            startedAt = 1,
            finishedAt = 10,
        )
        val second = SessionBackgroundTask(
            id = "b",
            status = SessionBackgroundTaskStatus.RUNNING,
            startedAt = 5,
        )
        assertEquals(
            listOf("b", "a"),
            SessionBackgroundTask.merge(listOf(first), listOf(second)).map { it.id },
        )
    }

    @Test
    fun `background task models encode back to the wire shape`() {
        val frame = SessionBackgroundTasksFrame(
            sessionId = "s1",
            tasks = listOf(
                SessionBackgroundTask(
                    id = "t1",
                    kind = "shell",
                    label = "npm test",
                    status = SessionBackgroundTaskStatus.RUNNING,
                    startedAt = 1_700_000_000_000L,
                ),
                SessionBackgroundTask(
                    id = "t2",
                    kind = "shell",
                    label = "build",
                    status = SessionBackgroundTaskStatus.COMPLETED,
                    startedAt = 1_700_000_000_000L,
                    finishedAt = 1_700_000_005_000L,
                    detail = "ok",
                    exitCode = 0,
                ),
            ),
        )
        val json = WIRE_JSON.encodeToString(frame)
        assertTrue(json.contains("\"status\":\"running\""))
        assertTrue(!json.contains("\"finishedAt\":null"))
        val roundTrip = WIRE_JSON.decodeFromString<SessionBackgroundTasksFrame>(json)
        assertEquals(frame, roundTrip)
    }
}
