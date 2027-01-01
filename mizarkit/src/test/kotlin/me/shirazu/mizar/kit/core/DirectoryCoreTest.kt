package me.shirazu.mizar.kit.core

import me.shirazu.mizar.kit.SessionIndex
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.WorkspaceRow
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** The directory adapter preserves the shell's millisecond dates and format. */
class DirectoryCoreTest {

    @Test
    fun `epoch milliseconds round-trip through the Swift reference date exactly`() {
        val samples = listOf(
            0L,
            1L,
            978_307_200_000L,
            978_307_200_001L,
            1_700_000_000_000L,
            1_700_000_000_001L,
            1_791_089_167_121L,
            2_000_000_000_999L,
        )
        for (millis in samples) {
            val reference = DirectoryCore.coreReferenceSeconds(millis)
            assertEquals(millis, DirectoryCore.epochMillis(reference), "round trip $millis")
        }
    }

    @Test
    fun `adoptAndReadIndex keeps storage key and exact timestamp`() {
        DirectoryCore().use { directory ->
            val index = SessionIndex(
                hostId = "host-1",
                storageKey = "host-1.agent.dsh",
                sessions = listOf(
                    SessionRow("dsh:a", 1_700_000_000_001.0, false, false, true, "/work"),
                ),
                titles = mapOf("dsh:a" to "Alpha"),
                workspacePaths = listOf("/work"),
                updatedAtMillis = 1_790_000_000_007L,
            )
            val read = directory.adoptAndReadIndex(index, index.updatedAtMillis)
            assertEquals(index.hostId, read.hostId)
            assertEquals(index.storageKey, read.storageKey)
            assertEquals(index.updatedAtMillis, read.updatedAtMillis)
            assertEquals(listOf("dsh:a"), read.sessions.map { it.sessionId })
            assertEquals(mapOf("dsh:a" to "Alpha"), read.titles)
            assertEquals(listOf("/work"), read.workspacePaths)
            val snapshot = directory.snapshot()
            assertEquals("host-1", snapshot.hostId)
            assertEquals(2uL, snapshot.revision)
        }
    }
}
