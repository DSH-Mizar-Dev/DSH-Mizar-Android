package me.shirazu.dshmizar.ui.conversation

import me.shirazu.mizar.kit.SessionBackgroundTask
import me.shirazu.mizar.kit.SessionBackgroundTaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundTasksProjectionTest {

    private fun task(
        id: String,
        status: SessionBackgroundTaskStatus = SessionBackgroundTaskStatus.RUNNING,
        label: String = "Task $id",
        kind: String = "shell",
        startedAt: Long = 1_000L,
        finishedAt: Long? = null,
        detail: String? = null,
        exitCode: Int? = null,
    ) = SessionBackgroundTask(
        id = id,
        kind = kind,
        label = label,
        status = status,
        startedAt = startedAt,
        finishedAt = finishedAt,
        detail = detail,
        exitCode = exitCode,
    )

    @Test
    fun summaryCountsEveryStatus() {
        val tasks = listOf(
            task("r1", SessionBackgroundTaskStatus.RUNNING),
            task("r2", SessionBackgroundTaskStatus.RUNNING),
            task("c1", SessionBackgroundTaskStatus.COMPLETED),
            task("f1", SessionBackgroundTaskStatus.FAILED),
            task("f2", SessionBackgroundTaskStatus.FAILED),
            task("k1", SessionBackgroundTaskStatus.KILLED),
        )
        val summary = BackgroundTasksProjection.summary(tasks)
        assertEquals(2, summary.running)
        assertEquals(1, summary.completed)
        assertEquals(2, summary.failed)
        assertEquals(1, summary.killed)
        assertEquals(4, summary.finished)
        assertEquals(6, summary.total)
        assertFalse(summary.isEmpty)

        val empty = BackgroundTasksProjection.summary(emptyList())
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.total)
    }

    @Test
    fun durationUsesNowForRunningAndFinishedAtForSettled() {
        val running = task("r", startedAt = 10_000L)
        assertEquals(5_000L, BackgroundTasksProjection.durationMillis(running, nowMillis = 15_000L))

        val completed = task(
            "c",
            status = SessionBackgroundTaskStatus.COMPLETED,
            startedAt = 10_000L,
            finishedAt = 12_500L,
        )
        assertEquals(2_500L, BackgroundTasksProjection.durationMillis(completed, nowMillis = 99_000L))

        val finishedWithoutEnd = task(
            "f",
            status = SessionBackgroundTaskStatus.FAILED,
            startedAt = 10_000L,
            finishedAt = null,
        )
        assertNull(BackgroundTasksProjection.durationMillis(finishedWithoutEnd, nowMillis = 99_000L))

        assertNull(BackgroundTasksProjection.durationMillis(task("n", startedAt = 0L), 99_000L))

        val backwards = task(
            "b",
            status = SessionBackgroundTaskStatus.COMPLETED,
            startedAt = 10_000L,
            finishedAt = 5_000L,
        )
        assertEquals(0L, BackgroundTasksProjection.durationMillis(backwards, 99_000L))
    }

    @Test
    fun rowsOrderRunningFirstThenFinishedByEndTime() {
        val tasks = listOf(
            task("c", SessionBackgroundTaskStatus.COMPLETED, startedAt = 10L, finishedAt = 500L),
            task("r-old", SessionBackgroundTaskStatus.RUNNING, startedAt = 100L),
            task("f", SessionBackgroundTaskStatus.FAILED, startedAt = 20L, finishedAt = 400L),
            task("k", SessionBackgroundTaskStatus.KILLED, startedAt = 30L, finishedAt = 700L),
            task("r-new", SessionBackgroundTaskStatus.RUNNING, startedAt = 300L),
        )
        val rows = BackgroundTasksProjection.rows(tasks, nowMillis = 1_000L)
        assertEquals(
            listOf("r-new", "r-old", "k", "c", "f"),
            rows.map { it.task.id },
        )
        assertTrue(rows[0].durationRunning)
        assertEquals(700L, rows[0].durationMillis)
        assertEquals(false, rows[2].durationRunning)
        assertEquals(670L, rows[2].durationMillis)
    }

    @Test
    fun rowFieldsUseFallbacksAndTrimmedDetail() {
        val labelled = task(
            id = "id-1",
            label = "  Build  ",
            kind = "shell",
            detail = "  compile output  ",
            exitCode = 2,
        )
        val labelledRow = BackgroundTasksProjection.rows(listOf(labelled), 5_000L).single()
        assertEquals("Build", labelledRow.title)
        assertEquals("shell", labelledRow.kind)
        assertEquals("compile output", labelledRow.detail)
        assertEquals(2, labelledRow.exitCode)
        assertEquals(4_000L, labelledRow.durationMillis)

        val kindFallback = task(id = "id-2", label = "   ", kind = "job")
        assertEquals("job", BackgroundTasksProjection.title(kindFallback))
        val idFallback = task(id = "id-3", label = "", kind = "  ", detail = "   ")
        val idRow = BackgroundTasksProjection.rows(listOf(idFallback), 5_000L).single()
        assertEquals("id-3", idRow.title)
        assertNull(idRow.detail)
        assertNull(idRow.exitCode)
    }

    @Test
    fun emptyListHasNoRows() {
        assertTrue(BackgroundTasksProjection.rows(emptyList(), 1_000L).isEmpty())
    }
}
