package me.shirazu.dshmizar.store

import kotlinx.coroutines.runBlocking
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.SessionMessagesResult
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.jsonInt
import me.shirazu.mizar.kit.jsonObjectOf
import me.shirazu.mizar.kit.jsonString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Live narrative writes stay beside the cached records without wiping them. */
class ConversationCacheNarrativePersistTest {

    private fun page(sessionId: String, text: String) = SessionMessagesResult(
        sessionId = sessionId,
        asOfSeq = 7,
        records = listOf(
            jsonObjectOf(
                "type" to jsonString("assistant/message"),
                "seq" to jsonInt(7),
                "time" to jsonInt(1),
                "text" to jsonString(text),
            ),
        ),
    )

    private fun segment(id: String, focus: String) = TurnNarrativeSegment(
        segmentId = id,
        turn = 1,
        anchorSeq = 7,
        phase = NarrativePhase.RUNNING,
        focus = focus,
        startedAt = 10,
    )

    private fun provenance(caller: String) = DelegationProvenance(
        delegationId = "d1",
        route = "local",
        callerHostId = "h",
        callerHostName = "Studio",
        callerEngine = "dsh",
        callerSessionId = caller,
    )

    @Test
    fun `recordNarrative replaces rows and provenance while keeping records and stats`() {
        runBlocking {
            val directory = Files.createTempDirectory("conversation-cache-live-narrative").toFile()
            try {
                val cache = ConversationCache(directory) {}
                cache.record("host", "s", page("s", "kept"))
                cache.recordNarrative(
                    "host",
                    "s",
                    listOf(segment("seg-1", "运行中")),
                    provenance("parent-a"),
                )
                val loaded = cache.load("host", "s")
                assertEquals(listOf("seg-1"), loaded?.narratives?.map { it.segmentId })
                assertEquals("parent-a", loaded?.provenance?.callerSessionId)
                assertTrue(loaded?.messages?.records?.single()?.toString()?.contains("kept") == true)

                // A page write with no narratives preserves what the live push wrote.
                cache.record("host", "s", page("s", "more"))
                val afterPage = cache.load("host", "s")
                assertEquals(listOf("seg-1"), afterPage?.narratives?.map { it.segmentId })
                assertEquals("parent-a", afterPage?.provenance?.callerSessionId)

                // A newer live snapshot replaces the rows.
                cache.recordNarrative(
                    "host",
                    "s",
                    listOf(segment("seg-2", "完成")),
                    provenance("parent-b"),
                )
                val replaced = cache.load("host", "s")
                assertEquals(listOf("seg-2"), replaced?.narratives?.map { it.segmentId })
                assertEquals("parent-b", replaced?.provenance?.callerSessionId)
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun `recordNarrative does not create a cache file for an unknown session`() {
        runBlocking {
            val directory = Files.createTempDirectory("conversation-cache-live-missing").toFile()
            try {
                val cache = ConversationCache(directory) {}
                cache.recordNarrative("host", "missing", listOf(segment("seg", "x")), null)
                assertNull(cache.load("host", "missing"))
            } finally {
                directory.deleteRecursively()
            }
        }
    }
}
