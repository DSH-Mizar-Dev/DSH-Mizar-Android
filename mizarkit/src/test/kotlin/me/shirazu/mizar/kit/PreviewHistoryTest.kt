package me.shirazu.mizar.kit

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Preview history ordering, deduplication, persistence, migration and the rule
 * that clearing history never touches cached preview bytes.
 */
class PreviewHistoryTest {

    @Test
    fun `history is newest first and opening the same path again moves it to the front`() {
        val store = PreviewHistoryStore()
        val opened = 1_700_000_000_000L
        val again = opened + 90_000L

        store.remember(target("s", "notes.md"), opened)
        store.remember(target("s", "docs/a.md", detail = "first"), opened + 10_000L)
        store.remember(target("s", "./docs/a.md", detail = "again"), again)
        store.remember(target("other", "elsewhere.md"), opened)

        val list = store.list("s")
        assertEquals(listOf("./docs/a.md", "notes.md"), list.map { it.target.path })
        assertEquals(again, list[0].viewedAt)
        assertEquals("again", list[0].target.detail)
        assertEquals("s", list[0].target.sessionId)
        assertEquals("./docs/a.md", store.last("s")?.path)
        assertEquals(listOf("elsewhere.md"), store.list("other").map { it.target.path })

        // Reopening by the same id (same raw path) updates the row rather than adding one.
        store.remember(target("s", "notes.md", detail = "updated"), again + 10_000L)
        val reopened = store.list("s")
        assertEquals(listOf("notes.md", "./docs/a.md"), reopened.map { it.target.path })
        assertEquals("updated", reopened[0].target.detail)
        assertEquals(again + 10_000L, reopened[0].viewedAt)
    }

    @Test
    fun `list is ordered by viewedAt newest first even when remembers arrive out of order`() {
        val store = PreviewHistoryStore()
        store.remember(target("s", "a.md"), 500L)
        store.remember(target("s", "b.md"), 100L)
        store.remember(target("s", "c.md"), 300L)

        assertEquals(listOf("a.md", "c.md", "b.md"), store.list("s").map { it.target.path })
    }

    @Test
    fun `one session remembers at most 50 opens`() {
        val store = PreviewHistoryStore()
        assertEquals(50, PreviewHistoryStore.LIMIT)
        for (index in 0 until 51) {
            store.remember(
                target("s", "f$index.txt"),
                at = 1_700_000_000_000L + index * 1_000L,
            )
        }

        val list = store.list("s")
        assertEquals(50, list.size)
        assertEquals("f50.txt", list.first().target.path)
        assertEquals("f1.txt", list.last().target.path)
        assertFalse(list.any { it.target.path == "f0.txt" })
    }

    @Test
    fun `a custom file store limit still truncates newest-first like the old store`() {
        val directory = Files.createTempDirectory("mizar-preview-history-limit").toFile()
        try {
            val indexFile = File(directory, "index.json")
            val store = PreviewHistoryStore.file(indexFile, limit = 2)
            store.remember(target("s", "a.md"), 100L)
            store.remember(target("s", "b.md"), 200L)
            store.remember(target("s", "c.md"), 300L)
            assertEquals(listOf("c.md", "b.md"), store.list("s").map { it.target.path })
            assertEquals("c.md", store.last("s")?.path)

            val reopened = PreviewHistoryStore.file(indexFile, limit = 2)
            assertEquals(listOf("c.md", "b.md"), reopened.list("s").map { it.target.path })

            val zero = PreviewHistoryStore.file(indexFile, limit = 0)
            assertTrue(zero.list("s").isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `removing one id leaves the rest of the session`() {
        val store = PreviewHistoryStore()
        store.remember(target("s", "a.md"), 1L)
        store.remember(target("s", "b.md"), 2L)
        store.remember(target("kept", "c.md"), 3L)
        val removed = store.list("s").first { it.target.path == "a.md" }

        assertTrue(store.remove(removed.id, "s"))
        assertFalse(store.remove("missing", "s"))

        assertEquals(listOf("b.md"), store.list("s").map { it.target.path })
        assertEquals(listOf("c.md"), store.list("kept").map { it.target.path })
    }

    @Test
    fun `clearing one session leaves every other session and never touches cached bytes`() {
        val storage = InMemoryPreviewHistoryStorage()
        val store = PreviewHistoryStore(storage)
        val cache = FakePreviewCache()
        val a = target("s", "a.md")
        val b = target("s", "b.md")
        val c = target("kept", "c.md")
        cache.put(a.cacheKey, byteArrayOf(1, 2, 3))
        cache.put(b.cacheKey, byteArrayOf(4, 5))
        cache.put(c.cacheKey, byteArrayOf(6))
        store.remember(a, 1L)
        store.remember(b, 2L)
        store.remember(c, 3L)

        store.clear("s")
        store.clear("missing")

        assertTrue(store.list("s").isEmpty())
        assertNull(store.last("s"))
        assertEquals(listOf("c.md"), store.list("kept").map { it.target.path })
        assertContentEquals(byteArrayOf(1, 2, 3), cache.get(a.cacheKey))
        assertContentEquals(byteArrayOf(4, 5), cache.get(b.cacheKey))
        assertContentEquals(byteArrayOf(6), cache.get(c.cacheKey))

        // A new store sees the cleared session and the kept one from the same index.
        val reloaded = PreviewHistoryStore(storage)
        assertTrue(reloaded.list("s").isEmpty())
        assertEquals(listOf("c.md"), reloaded.list("kept").map { it.target.path })

        store.forgetAll()
        assertTrue(store.list("kept").isEmpty())
        assertEquals(3, cache.size)
        assertContentEquals(byteArrayOf(1, 2, 3), cache.get(a.cacheKey))
    }

    @Test
    fun `history survives a relaunch through shared storage and callback storage`() {
        val storage = InMemoryPreviewHistoryStorage()
        val first = PreviewHistoryStore(storage)
        first.remember(target("s1", "docs/report.md", detail = "报告"), 1_700_000_000_000L)

        val second = PreviewHistoryStore(storage)
        val restored = second.last("s1")
        assertNotNull(restored)
        assertEquals("docs/report.md", restored.path)
        assertEquals("报告", restored.detail)
        assertEquals(PreviewKind.MARKDOWN, restored.kind)
        assertEquals("h|s1|docs/report.md", restored.id)
        assertEquals(1_700_000_000_000L, second.list("s1").single().viewedAt)

        var saved: String? = null
        val callbacks = PreviewHistoryStore(load = { saved }, save = { saved = it })
        callbacks.remember(target("s2", "notes.md", detail = "A"), 10L)
        assertNotNull(saved)
        val relaunched = PreviewHistoryStore(load = { saved }, save = { saved = it })
        assertEquals("notes.md", relaunched.last("s2")?.path)
        assertEquals("A", relaunched.last("s2")?.detail)
    }

    @Test
    fun `file storage persists across instances and clearing leaves cache files alone`() {
        val directory = Files.createTempDirectory("mizar-preview-history-test").toFile()
        try {
            val indexFile = File(directory, "index.json")
            val cacheFile = File(directory, "cache.bin").apply { writeBytes(byteArrayOf(7, 8, 9)) }
            val first = PreviewHistoryStore(FilePreviewHistoryStorage(indexFile))
            first.remember(target("s", "a.md", detail = "A"), 1_000L)

            val second = PreviewHistoryStore.file(indexFile)
            assertEquals("a.md", second.last("s")?.path)
            assertTrue(indexFile.isFile)

            second.clear("s")
            val third = PreviewHistoryStore.file(indexFile)
            assertNull(third.last("s"))
            assertTrue(cacheFile.isFile)
            assertContentEquals(byteArrayOf(7, 8, 9), cacheFile.readBytes())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a legacy single-entry index still opens as one history row and migrates`() {
        val storage = InMemoryPreviewHistoryStorage(
            """{"legacy":{"sessionId":"legacy","hostId":"h","file":{"path":"old.md","description":"旧"}}}""",
        )
        val store = PreviewHistoryStore(storage)
        val items = store.list("legacy")

        assertEquals(1, items.size)
        assertEquals("old.md", items[0].target.path)
        assertEquals("旧", items[0].target.detail)
        assertEquals(PreviewHistoryItem.DISTANT_PAST, items[0].viewedAt)
        assertEquals("old.md", store.last("legacy")?.path)

        // The legacy shape is rewritten as the current per-session array shape.
        val persisted = assertNotNull(storage.read())
        val root = WIRE_JSON.parseToJsonElement(persisted) as JsonObject
        assertTrue(root["legacy"] is JsonArray)

        val reloaded = PreviewHistoryStore(storage)
        assertEquals(1, reloaded.list("legacy").size)
        assertEquals("旧", reloaded.last("legacy")?.detail)
    }

    @Test
    fun `malformed index is empty and unknown fields or bad entries are tolerated`() {
        val broken = PreviewHistoryStore(InMemoryPreviewHistoryStorage("{not json"))
        assertTrue(broken.list("s").isEmpty())
        assertNull(broken.last("s"))

        val storage = InMemoryPreviewHistoryStorage(
            """
            {"s":[
              {"target":{"sessionId":"s","hostId":"h","file":{"path":"ok.md","description":"ok"},"future":true},
               "viewedAt":500,"future":1},
              {"nonsense":true},
              "bad"
            ]}
            """.trimIndent(),
        )
        val loaded = PreviewHistoryStore(storage)
        val items = loaded.list("s")
        assertEquals(1, items.size)
        assertEquals("ok.md", items.single().target.path)
        assertEquals(500L, items.single().viewedAt)
        assertEquals("ok", items.single().target.detail)
    }

    private class FakePreviewCache {
        private val bytes = LinkedHashMap<PreviewCacheKey, ByteArray>()

        val size: Int get() = bytes.size

        fun put(key: PreviewCacheKey, value: ByteArray) {
            bytes[key] = value
        }

        fun get(key: PreviewCacheKey): ByteArray? = bytes[key]
    }

    private fun target(sessionId: String, path: String, detail: String? = null): PreviewTarget =
        PreviewTarget(
            sessionId = sessionId,
            hostId = "h",
            file = DeliveredFile(path = path, description = detail),
        )
}
