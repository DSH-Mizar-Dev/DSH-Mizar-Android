package me.shirazu.dshmizar.store

import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.PreviewTarget
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Persistent preview cache: copies, persistence across instances, key isolation,
 * traversal safety, corrupt-index tolerance, LRU eviction, failed-write safety,
 * removal/clear semantics and thread safety.
 */
class PreviewCacheStoreTest {

    private lateinit var root: File
    private lateinit var sources: File
    private lateinit var filesDir: File
    private var now = 1_000L

    @Before
    fun setUp() {
        root = File(Files.createTempDirectory("preview-cache-root").toFile(), "preview-cache").apply {
            parentFile?.mkdirs()
            mkdirs()
        }
        sources = Files.createTempDirectory("preview-cache-sources").toFile()
        filesDir = root.parentFile!!
    }

    @After
    fun tearDown() {
        root.parentFile?.deleteRecursively()
        sources.deleteRecursively()
    }

    private fun target(
        hostId: String = "h1",
        sessionId: String = "s1",
        path: String = "docs/report.md",
    ): PreviewTarget = PreviewTarget(
        sessionId = sessionId,
        hostId = hostId,
        file = DeliveredFile(path = path),
    )

    private fun sourceFile(name: String, bytes: ByteArray): File {
        val file = File(sources, "${System.nanoTime()}-$name")
        file.writeBytes(bytes)
        return file
    }

    private fun newStore(cap: Long = 1024L): PreviewCacheStore =
        PreviewCacheStore(root, cap, clock = { now })

    @Test
    fun `put get persists across reopen and copies without touching the source`() {
        val store = newStore()
        val bytes = "cached report bytes".toByteArray()
        val source = sourceFile("report.md", bytes)
        val target = target()

        assertTrue(store.put(target, source, name = "report.md"))
        assertTrue("source file is copied, never moved/deleted", source.isFile)
        assertArrayEquals(bytes, source.readBytes())
        assertTrue(store.has(target))
        assertEquals(bytes.size.toLong(), store.totalBytes())
        assertTrue(store.revision > 0L)
        val metadata = store.entry(target)
        assertNotNull(metadata)
        assertEquals("h1", metadata!!.hostId)
        assertEquals("s1", metadata.sessionId)
        assertEquals("docs/report.md", metadata.path)
        assertEquals("report.md", metadata.name)
        assertEquals(bytes.size.toLong(), metadata.byteSize)
        assertEquals(1_000L, metadata.savedAt)

        val hit = store.get(target)
        assertNotNull(hit)
        assertArrayEquals(bytes, hit!!.readBytes())

        // The caller may delete its copy; the store still has its own.
        source.delete()
        now = 2_500L
        val reopened = PreviewCacheStore(root, 1024L, clock = { now })
        assertTrue(reopened.has(target))
        val restoredMetadata = reopened.entry(target)
        assertEquals(1_000L, restoredMetadata!!.savedAt)
        val restored = reopened.get(target)
        assertNotNull(restored)
        assertArrayEquals(bytes, restored!!.readBytes())
        assertEquals("hit refreshes lastUsed", 2_500L, reopened.entry(target)!!.lastUsedAt)
        assertEquals(bytes.size.toLong(), reopened.totalBytes())
    }

    @Test
    fun `same path on another host or session is a separate entry`() {
        val store = newStore()
        val h1s1 = target(hostId = "h1", sessionId = "s1", path = "src/App.kt")
        val h2s1 = target(hostId = "h2", sessionId = "s1", path = "src/App.kt")
        val h1s2 = target(hostId = "h1", sessionId = "s2", path = "src/App.kt")
        assertTrue(store.put(h1s1, sourceFile("a.kt", "host-one".toByteArray())))
        assertTrue(store.put(h2s1, sourceFile("b.kt", "host-two".toByteArray())))
        assertTrue(store.put(h1s2, sourceFile("c.kt", "session-two".toByteArray())))

        assertEquals("host-one", store.get(h1s1)!!.readText())
        assertEquals("host-two", store.get(h2s1)!!.readText())
        assertEquals("session-two", store.get(h1s2)!!.readText())
        assertEquals(
            "host-one".length + "host-two".length + "session-two".length.toLong(),
            store.totalBytes(),
        )

        assertTrue(store.remove(h2s1))
        assertFalse(store.has(h2s1))
        assertNull(store.get(h2s1))
        assertTrue(store.has(h1s1))
        assertTrue(store.has(h1s2))
        assertFalse(store.remove(h2s1))
    }

    @Test
    fun `path traversal components cannot escape the cache root`() {
        val store = newStore()
        val escaped = target(
            hostId = "../../escape",
            sessionId = "../outside-session",
            path = "../../../../tmp/preview-evil.txt",
        )
        val source = sourceFile("evil.txt", "contained".toByteArray())
        assertTrue(store.put(escaped, source))

        val hit = store.get(escaped)
        assertNotNull(hit)
        assertEquals("contained", hit!!.readText())
        val canonicalRoot = root.canonicalFile
        val prefix = canonicalRoot.path + File.separator
        val files = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty())
        assertTrue(files.all { it.canonicalFile.path.startsWith(prefix) })
        assertFalse(File(root.parentFile, "escape").exists())
        assertFalse(File(root.parentFile, "outside-session").exists())
        assertFalse(File(root.parentFile, "preview-evil.txt").exists())

        // Empty path components are rejected rather than collapsed together.
        assertFalse(store.put(target(hostId = "", path = "a.md"), source))
        assertFalse(store.put(target(sessionId = "", path = "a.md"), source))
        assertFalse(store.put(target(path = ""), source))
    }

    @Test
    fun `corrupt index is ignored and the store remains usable`() {
        root.mkdirs()
        File(root, PreviewCacheStore.INDEX_FILE_NAME).writeText("{not valid json")
        val store = newStore()
        assertFalse(store.has(target()))
        assertEquals(0L, store.totalBytes())

        val source = sourceFile("ok.md", "fresh".toByteArray())
        assertTrue(store.put(target(), source))
        assertEquals("fresh", store.get(target())!!.readText())

        val reopened = newStore()
        assertTrue(reopened.has(target()))
        assertEquals("fresh", reopened.get(target())!!.readText())
        assertEquals(5L, reopened.totalBytes())
    }

    @Test
    fun `LRU eviction keeps recently used files and the newest write`() {
        val store = newStore(cap = 10L)
        val a = target(path = "a.txt")
        val b = target(path = "b.txt")
        val c = target(path = "c.txt")
        now = 1_000L
        assertTrue(store.put(a, sourceFile("a.txt", "aaaa".toByteArray())))
        now = 2_000L
        assertTrue(store.put(b, sourceFile("b.txt", "bbbb".toByteArray())))
        now = 3_000L
        assertNotNull(store.get(a))
        now = 4_000L
        assertTrue(store.put(c, sourceFile("c.txt", "cccc".toByteArray())))

        // B is least recently used, so it is evicted; A (touched at 3000) and C stay.
        assertTrue(store.has(a))
        assertTrue(store.has(c))
        assertFalse(store.has(b))
        assertNull(store.get(b))
        assertEquals(8L, store.totalBytes())
        val storedFiles = root.walkTopDown().filter { it.isFile && it.name != PreviewCacheStore.INDEX_FILE_NAME }.toList()
        assertEquals(2, storedFiles.size)
    }

    @Test
    fun `oversized or failed put leaves previous entries intact`() {
        val store = newStore(cap = 10L)
        val a = target(path = "a.txt")
        assertTrue(store.put(a, sourceFile("a.txt", "aaaa".toByteArray())))
        val oldBytes = store.get(a)!!.readBytes()

        val hugeSource = sourceFile("huge.txt", ByteArray(20) { 'x'.code.toByte() })
        val another = target(path = "other.txt")
        assertFalse(store.put(another, hugeSource))
        assertFalse("failed replacement must not damage the old entry", store.put(a, hugeSource))
        assertTrue(store.has(a))
        assertArrayEquals(oldBytes, store.get(a)!!.readBytes())
        assertFalse(store.has(another))
        assertEquals(4L, store.totalBytes())
        assertTrue(hugeSource.isFile)

        assertFalse(store.put(a, File(sources, "missing.txt")))
        assertArrayEquals(oldBytes, store.get(a)!!.readBytes())
    }

    @Test
    fun `legacy host session sha256 layout stays readable and is what new writes use`() {
        val legacyTarget = target(hostId = "h1", sessionId = "s1", path = "docs/report.md")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("docs/report.md".toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
        val legacyFile = File(root, "h1/s1/$digest").apply {
            parentFile?.mkdirs()
            writeBytes("from an older install".toByteArray())
        }
        File(root, PreviewCacheStore.INDEX_FILE_NAME).writeText(
            """
            {"version":1,"entries":[{
              "hostId":"h1","sessionId":"s1","path":"docs/report.md","name":"report.md",
              "byteSize":${legacyFile.length()},"savedAt":100,"lastUsedAt":100
            }]}
            """.trimIndent(),
        )

        val store = newStore()
        assertTrue(store.has(legacyTarget))
        assertEquals("from an older install", store.get(legacyTarget)!!.readText())

        val freshBytes = "written now".toByteArray()
        assertTrue(store.put(target(hostId = "h2", sessionId = "s2", path = "src/Main.kt"), sourceFile("Main.kt", freshBytes)))
        val freshDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("src/Main.kt".toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
        val freshPath = File(root, "h2/s2/$freshDigest")
        assertTrue(freshPath.isFile)
        assertArrayEquals(freshBytes, freshPath.readBytes())
    }

    @Test
    fun `clear removes preview cache but leaves sent media beside it`() {
        val sentMedia = File(filesDir, "sent-media/s1/original.jpg").apply {
            parentFile?.mkdirs()
            writeText("sent bytes")
        }
        val store = newStore()
        assertTrue(store.put(target(), sourceFile("report.md", "cached".toByteArray())))
        assertTrue(store.has(target()))

        val beforeRevision = store.revision
        assertTrue(store.clear())
        assertFalse(store.has(target()))
        assertNull(store.get(target()))
        assertEquals(0L, store.totalBytes())
        assertTrue(store.revision > beforeRevision)
        assertFalse(File(filesDir, PreviewCacheStore.DIRECTORY_NAME).exists())
        assertTrue("sent-media must never be deleted", sentMedia.isFile)
        assertEquals("sent bytes", sentMedia.readText())
    }

    @Test
    fun `concurrent puts and reads stay consistent`() {
        val store = newStore(cap = 1024L * 1024L)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 16).map { index ->
                Callable {
                    val item = target(path = "docs/file-$index.txt")
                    val bytes = "contents-$index".toByteArray()
                    val source = sourceFile("file-$index.txt", bytes)
                    store.put(item, source) to Pair(item, bytes)
                }
            }
            val results = executor.invokeAll(tasks).map { it.get() }
            assertTrue(results.all { it.first })
            for ((_, pair) in results) {
                val (item, bytes) = pair
                assertTrue(store.has(item))
                assertArrayEquals(bytes, store.get(item)!!.readBytes())
            }
            assertTrue(store.revision >= 16L)
            assertTrue(store.totalBytes() > 0L)
        } finally {
            executor.shutdownNow()
        }
    }
}
