package me.shirazu.dshmizar.store

import kotlinx.coroutines.runBlocking
import me.shirazu.mizar.kit.DelegationProvenance
import me.shirazu.mizar.kit.DelegationTarget
import me.shirazu.mizar.kit.NarrativeAction
import me.shirazu.mizar.kit.NarrativeActionKind
import me.shirazu.mizar.kit.NarrativeActionStatus
import me.shirazu.mizar.kit.NarrativePhase
import me.shirazu.mizar.kit.SessionMessagesResult
import me.shirazu.mizar.kit.SessionStatsFrame
import me.shirazu.mizar.kit.SessionStatsResult
import me.shirazu.mizar.kit.TurnNarrativeSegment
import me.shirazu.mizar.kit.jsonInt
import me.shirazu.mizar.kit.jsonLong
import me.shirazu.mizar.kit.jsonObjectOf
import me.shirazu.mizar.kit.jsonString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Narrative rows and delegation provenance survive the conversation cache, merge by
 * segment id (fresh wins, first-seen order kept), and a cache from before the 64-bit
 * seq fix asks for one full page instead of trusting a rounded watermark.
 */
class ConversationCacheNarrativeTest {

    private val target = DelegationTarget(
        delegationId = "d1",
        route = "local",
        targetHostId = null,
        targetHostName = "这台手机",
        targetEngine = "local",
        targetSessionId = "child",
    )

    private val provenance = DelegationProvenance(
        delegationId = "d1",
        route = "local",
        callerHostId = "h",
        callerHostName = "phone",
        callerEngine = "local",
        callerSessionId = "parent",
    )

    private fun segment(
        id: String,
        anchor: Long,
        phase: NarrativePhase = NarrativePhase.COMPLETED,
        focus: String = "查阅",
        items: List<NarrativeAction> = emptyList(),
    ): TurnNarrativeSegment = TurnNarrativeSegment(
        segmentId = id,
        turn = 3,
        anchorSeq = anchor,
        phase = phase,
        focus = focus,
        startedAt = 1,
        items = items,
    )

    private fun page(
        sessionId: String,
        seq: Long,
        narratives: List<TurnNarrativeSegment>? = null,
        provenance: DelegationProvenance? = null,
    ): SessionMessagesResult = SessionMessagesResult(
        sessionId = sessionId,
        asOfSeq = seq,
        records = listOf(
            jsonObjectOf(
                "type" to jsonString("assistant/message"),
                "seq" to jsonLong(seq),
                "time" to jsonInt(1),
                "text" to jsonString("text-$seq"),
            ),
        ),
        narratives = narratives,
        provenance = provenance,
    )

    private fun <T> present(value: T?): T {
        assertNotNull(value)
        return value!!
    }

    @Test
    fun `narratives and provenance persist, merge by segment id, and survive stats and replace`() {
        runBlocking {
            val directory = Files.createTempDirectory("conversation-cache-narrative").toFile()
            try {
                val cache = ConversationCache(directory) {}
                val action = NarrativeAction(
                    id = "a",
                    kind = NarrativeActionKind.READ,
                    status = NarrativeActionStatus.DONE,
                    presentText = "正在分析",
                    pastText = "已分析",
                    target = "App.kt",
                    filePath = "src/App.kt",
                    children = listOf(
                        NarrativeAction(
                            id = "child",
                            kind = NarrativeActionKind.SUBAGENT,
                            status = NarrativeActionStatus.DONE,
                            presentText = "p",
                            pastText = "q",
                            delegation = target,
                        ),
                    ),
                )
                val first = segment("seg-a", anchor = 10, focus = "first", items = listOf(action))
                cache.record(
                    "host",
                    "s",
                    page("s", seq = 5, narratives = listOf(first), provenance = provenance),
                )

                val loaded = present(cache.load("host", "s"))
                assertEquals(listOf(first), loaded.narratives)
                assertEquals(provenance, loaded.provenance)
                assertNull(loaded.narratives?.first()?.items?.first()?.children?.first()?.delegation?.targetHostId)
                assertFalse(loaded.narratives!!.first().items.first().children.first().delegation!!.archived)
                assertEquals(true, loaded.seqPrecisionFixed)
                assertFalse(loaded.needsSeqPrecisionRepair)

                // Same segment id: fresh copy wins, order is first-seen (a stays before c).
                val freshA = first.copy(focus = "updated")
                val c = segment("seg-c", anchor = 30, phase = NarrativePhase.RUNNING)
                cache.record("host", "s", page("s", seq = 6, narratives = listOf(freshA, c)))

                val merged = present(cache.load("host", "s"))
                assertEquals(listOf("seg-a", "seg-c"), merged.narratives?.map { it.segmentId })
                assertEquals("updated", merged.narratives?.first()?.focus)
                // Provenance from the previous page survives a page without one.
                assertEquals(provenance, merged.provenance)
                assertEquals(listOf("text-5", "text-6"), merged.messages.records.map {
                    (it as kotlinx.serialization.json.JsonObject)["text"]?.let { t ->
                        (t as kotlinx.serialization.json.JsonPrimitive).content
                    }
                })

                cache.recordStats("host", "s", SessionStatsResult("s", stats = SessionStatsFrame()))
                val withStats = present(cache.load("host", "s"))
                assertEquals(listOf("seg-a", "seg-c"), withStats.narratives?.map { it.segmentId })
                assertEquals(provenance, withStats.provenance)
                assertNotNull(withStats.stats)

                // Replace keeps the union when fresh carries only a replacement for c.
                val replacedC = c.copy(focus = "replaced", phase = NarrativePhase.COMPLETED)
                val newProvenance = provenance.copy(callerSessionId = "other-parent")
                cache.replace(
                    "host",
                    "s",
                    page("s", seq = 7, narratives = listOf(replacedC), provenance = newProvenance),
                )
                val replaced = present(cache.load("host", "s"))
                assertEquals(listOf("seg-a", "seg-c"), replaced.narratives?.map { it.segmentId })
                assertEquals("replaced", replaced.narratives?.last()?.focus)
                assertEquals("updated", replaced.narratives?.first()?.focus)
                assertEquals(newProvenance, replaced.provenance)
                assertNull(replaced.stats)

                // A replacement page with no narratives does not wipe what was kept.
                cache.replace("host", "s", page("s", seq = 8, narratives = null))
                val preserved = present(cache.load("host", "s"))
                assertEquals(listOf("seg-a", "seg-c"), preserved.narratives?.map { it.segmentId })
                assertEquals(newProvenance, preserved.provenance)
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun `old cache files still open and a rounded seq asks for one repair`() {
        runBlocking {
            val directory = Files.createTempDirectory("conversation-cache-repair").toFile()
            try {
                val cache = ConversationCache(directory) {}
                val hostDir = File(directory, "host").also { it.mkdirs() }

                File(hostDir, "legacy.json").writeText(
                    """{"messages":{"sessionId":"legacy","asOfSeq":1798016797914000128,"records":[],"hasMore":false},"updatedAtMillis":0}""",
                )
                val legacy = present(cache.load("host", "legacy"))
                assertNull(legacy.narratives)
                assertNull(legacy.provenance)
                assertNull(legacy.seqPrecisionFixed)
                assertTrue(legacy.needsSeqPrecisionRepair)

                File(hostDir, "fixed.json").writeText(
                    """{"messages":{"sessionId":"fixed","asOfSeq":1798016797914000128,"records":[],"hasMore":false},"updatedAtMillis":0,"seqPrecisionFixed":true}""",
                )
                assertFalse(present(cache.load("host", "fixed")).needsSeqPrecisionRepair)

                File(hostDir, "small.json").writeText(
                    """{"messages":{"sessionId":"small","asOfSeq":42,"records":[],"hasMore":false},"updatedAtMillis":0}""",
                )
                assertFalse(present(cache.load("host", "small")).needsSeqPrecisionRepair)

                File(hostDir, "records.json").writeText(
                    """{"messages":{"sessionId":"records","asOfSeq":null,"records":[{"type":"event","event":{"type":"x","seq":1798016797914000001}}],"hasMore":false},"updatedAtMillis":0}""",
                )
                assertTrue(present(cache.load("host", "records")).needsSeqPrecisionRepair)

                // One ordinary record write after the fix replaces the suspect page
                // and marks the cache as exact.
                cache.record("host", "records", page("records", seq = 9))
                val repaired = present(cache.load("host", "records"))
                assertEquals(true, repaired.seqPrecisionFixed)
                assertFalse(repaired.needsSeqPrecisionRepair)
                assertEquals(1, repaired.messages.records.size)
                assertEquals(9L, me.shirazu.mizar.kit.SessionRecord(repaired.messages.records.single()).seq)
            } finally {
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun `replacingNarrative keeps the old value for absent arguments`() {
        val original = segment("a", anchor = 10)
        val entry = CachedConversation(
            messages = page("s", seq = 1),
            narratives = listOf(original),
            provenance = provenance,
        )
        val replaced = entry.replacingNarrative(segments = listOf(segment("b", anchor = 20)), provenance = null)
        assertEquals(listOf("b"), replaced.narratives?.map { it.segmentId })
        assertEquals(provenance, replaced.provenance)
        val kept = entry.replacingNarrative(segments = null, provenance = null)
        assertEquals(listOf(original), kept.narratives)
        assertEquals(provenance, kept.provenance)
    }
}
