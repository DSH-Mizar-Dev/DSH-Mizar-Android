package me.shirazu.dshmizar

import me.shirazu.dshmizar.store.PreviewCacheStore
import me.shirazu.dshmizar.store.SentMediaSource
import me.shirazu.dshmizar.store.SentMediaStore
import me.shirazu.mizar.kit.DeliveredFile
import me.shirazu.mizar.kit.PreviewTarget
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The settings "Clear file cache" action owns previews, exports and upload
 * drafts under `cacheDir` (plus the conversation cache), never the private
 * sent-media archive under `filesDir`.
 */
class LocalFileCacheTest {

    private lateinit var appDir: File

    @Before
    fun setUp() {
        appDir = Files.createTempDirectory("mizar-file-cache").toFile()
    }

    @After
    fun tearDown() {
        appDir.deleteRecursively()
    }

    @Test
    fun `clearing file caches leaves recorded sent media intact`() {
        val filesDir = File(appDir, "files").apply { mkdirs() }
        val cacheDir = File(appDir, "cache").apply { mkdirs() }
        val staged = File(cacheDir, "attachments/pick.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes("staged-image".toByteArray())
        }
        val store = SentMediaStore(File(filesDir, "sent-media"))
        val bundle = store.record(
            sessionId = "s1",
            promptText = "look",
            sourceFiles = listOf(
                SentMediaSource(
                    file = staged,
                    name = "pick.jpg",
                    kind = "image",
                    mediaType = "image/jpeg",
                    isImage = true,
                    pixelWidth = 800,
                    pixelHeight = 600,
                ),
            ),
            nowMillis = 1L,
        )
        assertNotNull(bundle)
        assertFalse(LocalFileCaches.cacheSubdirectories.contains("sent-media"))

        val exportCopy = File(cacheDir, "exports/sent-media/export/pick.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes("export-copy".toByteArray())
        }
        val conversationCache = File(filesDir, "conversation-cache/session.json").apply {
            parentFile!!.mkdirs()
            writeText("{}")
        }
        File(cacheDir, LocalFileCaches.previewFileName).writeText("pdf")
        File(cacheDir, "file-previews/1/report.pdf").apply {
            parentFile!!.mkdirs()
            writeText("preview")
        }

        LocalFileCaches.clear(cacheDir)
        conversationCache.deleteRecursively()

        assertFalse(staged.exists())
        assertFalse(exportCopy.exists())
        assertFalse(File(cacheDir, "attachments").exists())
        assertFalse(File(cacheDir, "exports").exists())
        assertFalse(File(cacheDir, "file-previews").exists())
        assertFalse(File(cacheDir, LocalFileCaches.previewFileName).exists())
        assertFalse(conversationCache.exists())

        val reopened = SentMediaStore(File(filesDir, "sent-media"))
        val restored = reopened.bundle("s1", "look")
        assertNotNull(restored)
        assertEquals(bundle!!.id, restored!!.id)
        val stored = reopened.displayFile(restored.items.single(), "s1")
        assertNotNull(stored)
        assertEquals("staged-image", stored!!.readText())
        assertTrue(File(filesDir, "sent-media").isDirectory)
    }

    @Test
    fun `clearing file caches removes persistent preview cache and keeps sent media and history`() {
        val filesDir = File(appDir, "files").apply { mkdirs() }
        val cacheDir = File(appDir, "cache").apply { mkdirs() }
        val staged = File(cacheDir, "attachments/pick.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes("staged-image".toByteArray())
        }
        val sentStore = SentMediaStore(File(filesDir, "sent-media"))
        val bundle = sentStore.record(
            sessionId = "s1",
            promptText = "look",
            sourceFiles = listOf(
                SentMediaSource(file = staged, name = "pick.jpg", kind = "image", isImage = true),
            ),
            nowMillis = 1L,
        )
        assertNotNull(bundle)

        val previewDir = LocalFileCaches.previewCacheDir(filesDir)
        val previewStore = PreviewCacheStore(previewDir)
        val previewSource = File(cacheDir, "file-previews/1/report.md").apply {
            parentFile!!.mkdirs()
            writeText("report bytes")
        }
        val target = PreviewTarget(
            sessionId = "s1",
            hostId = "h1",
            file = DeliveredFile(path = "docs/report.md"),
        )
        assertTrue(previewStore.put(target, previewSource, "report.md"))
        assertTrue(previewDir.isDirectory)

        val historyFile = File(filesDir, "preview-history.json").apply { writeText("{}") }
        val conversationCache = File(LocalFileCaches.conversationCacheDir(filesDir), "s1.json").apply {
            parentFile!!.mkdirs()
            writeText("{}")
        }

        LocalFileCaches.clear(cacheDir, filesDir)

        assertFalse(previewDir.exists())
        assertFalse(previewSource.exists())
        assertFalse(conversationCache.exists())
        assertFalse(LocalFileCaches.conversationCacheDir(filesDir).exists())
        assertTrue("sent-media must survive clearing file caches", File(filesDir, "sent-media").isDirectory)
        val restored = SentMediaStore(File(filesDir, "sent-media")).bundle("s1", "look")
        assertNotNull(restored)
        assertEquals(bundle!!.id, restored!!.id)
        assertTrue(restored.items.isNotEmpty())
        assertTrue("preview history footprint stays independent", historyFile.isFile)
        assertEquals("{}", historyFile.readText())
    }
}
