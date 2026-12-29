package me.shirazu.dshmizar.store

import me.shirazu.dshmizar.DraftAttachment
import me.shirazu.dshmizar.StagedAttachment
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Local archive for sent media: persistence across restarts, copies in private
 * storage, placeholder matching, duplicate replacement, session isolation, LRU
 * accounting/eviction, leases and atomic index writes.
 */
class SentMediaStoreTest {

    private lateinit var root: File
    private lateinit var sourcesDir: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("sent-media-root").toFile()
        sourcesDir = Files.createTempDirectory("sent-media-sources").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        sourcesDir.deleteRecursively()
    }

    private fun makeFile(name: String, bytes: ByteArray): File {
        val file = File(sourcesDir, "${UUID.randomUUID()}-$name")
        file.writeBytes(bytes)
        return file
    }

    private fun imageSource(
        name: String = "photo.jpg",
        bytes: ByteArray = byteArrayOf(1, 2, 3, 4),
        width: Int? = 1600,
        height: Int? = 1200,
        displayBytes: ByteArray? = null,
        thumbnailBytes: ByteArray? = null,
    ): SentMediaSource {
        val file = makeFile(name, bytes)
        val display = displayBytes?.let { makeFile("display.jpg", it) }
        val thumbnail = thumbnailBytes?.let { makeFile("thumb.jpg", it) }
        return SentMediaSource(
            file = file,
            name = name,
            kind = "image",
            mediaType = "image/jpeg",
            isImage = true,
            pixelWidth = width,
            pixelHeight = height,
            displayFile = display,
            thumbnailFile = thumbnail,
        )
    }

    private fun fileSource(
        name: String = "report.pdf",
        bytes: ByteArray = "file-bytes".toByteArray(),
        mediaType: String = "application/pdf",
    ): SentMediaSource = SentMediaSource(
        file = makeFile(name, bytes),
        name = name,
        kind = "file",
        mediaType = mediaType,
        isImage = false,
    )

    @Test
    fun `record persists display thumbnail original and restores after reopen`() {
        val store = SentMediaStore(root)
        val uploadBytes = "upload-original".toByteArray()
        val displayBytes = "display-jpeg".toByteArray()
        val thumbnailBytes = "thumb-jpeg".toByteArray()
        val source = imageSource(
            bytes = uploadBytes,
            displayBytes = displayBytes,
            thumbnailBytes = thumbnailBytes,
        )

        val bundle = store.record("session-a", "look at this", listOf(source), nowMillis = 1234L)
        assertNotNull(bundle)
        bundle!!
        assertEquals("session-a", bundle.sessionId)
        assertEquals("look at this", bundle.promptKey)
        assertFalse(bundle.isMediaOnlyPlaceholder)
        assertEquals(1234L, bundle.createdAt)
        assertTrue(store.revision > 0L)

        val item = bundle.items.single()
        assertTrue(item.isImage)
        assertEquals("photo.jpg", item.name)
        assertEquals("image/jpeg", item.mediaType)
        assertEquals(uploadBytes.size.toLong(), item.byteSize)
        assertEquals(1600, item.pixelWidth ?: -1)
        assertEquals(1200, item.pixelHeight ?: -1)
        assertEquals(4f / 3f, item.aspectRatio, 0.0001f)
        assertEquals("jpg", item.fileExtension)
        assertEquals(64, item.sha256?.length ?: -1)
        assertNotNull(item.displayFileName)
        assertNotNull(item.thumbnailFileName)
        assertNotNull(item.originalFileName)
        assertNotEquals(item.displayFileName, item.originalFileName)
        assertNotEquals(item.thumbnailFileName, item.displayFileName)

        assertArrayEquals(uploadBytes, store.originalFile(item, "session-a")!!.readBytes())
        assertArrayEquals(displayBytes, store.displayFile(item, "session-a")!!.readBytes())
        assertArrayEquals(thumbnailBytes, store.thumbnailFile(item, "session-a")!!.readBytes())
        assertArrayEquals(uploadBytes, store.itemFile(item, "session-a")!!.readBytes())
        assertTrue(File(root, SentMediaStore.INDEX_FILE_NAME).isFile)

        // Copy, not move: the staging files are left for the uploader's own cleanup.
        assertTrue(source.file.isFile)
        assertTrue(source.displayFile!!.isFile)
        assertTrue(source.thumbnailFile!!.isFile)

        val reopened = SentMediaStore(root)
        val restored = reopened.bundle("session-a", "look at this")
        assertNotNull(restored)
        assertEquals(bundle.id, restored!!.id)
        assertEquals(bundle.items, restored.items)
        assertEquals(bundle.isMediaOnlyPlaceholder, restored.isMediaOnlyPlaceholder)
        val restoredItem = restored.items.single()
        assertArrayEquals(uploadBytes, reopened.originalFile(restoredItem, "session-a")!!.readBytes())
        assertArrayEquals(displayBytes, reopened.displayFile(restoredItem, "session-a")!!.readBytes())
        assertArrayEquals(thumbnailBytes, reopened.thumbnailFile(restoredItem, "session-a")!!.readBytes())

        val attachment = item.toConversationAttachment()
        assertEquals("image", attachment.kind)
        assertEquals("photo.jpg", attachment.name)
        assertEquals(uploadBytes.size.toLong(), attachment.bytes ?: -1L)
        assertEquals("image/jpeg", attachment.mediaType)
        assertNull(attachment.id)
    }

    @Test
    fun `image without separate display falls back to original and file keeps attachment metadata`() {
        val store = SentMediaStore(root)
        val imageBytes = "image-upload".toByteArray()
        val imageBundle = store.record(
            "s",
            "photo",
            listOf(imageSource(bytes = imageBytes, width = 800, height = 600)),
            nowMillis = 1L,
        )!!
        val imageItem = imageBundle.items.single()
        assertEquals(imageItem.originalFileName, imageItem.displayFileName)
        assertNull(imageItem.thumbnailFileName)
        assertArrayEquals(imageBytes, store.displayFile(imageItem, "s")!!.readBytes())
        assertNull(store.thumbnailFile(imageItem, "s"))

        val fileBytes = "document".toByteArray()
        val fileBundle = store.record(
            "s",
            "doc",
            listOf(fileSource(name = "report.pdf", bytes = fileBytes)),
            nowMillis = 2L,
        )!!
        val fileItem = fileBundle.items.single()
        assertFalse(fileItem.isImage)
        assertEquals("report.pdf", fileItem.name)
        assertEquals("application/pdf", fileItem.mediaType)
        assertEquals(fileItem.originalFileName, fileItem.displayFileName)
        assertNull(fileItem.thumbnailFileName)
        assertEquals("pdf", fileItem.fileExtension)
        assertEquals(fileBytes.size.toLong(), fileItem.byteSize)
        val attachment = fileItem.toConversationAttachment()
        assertEquals("file", attachment.kind)
        assertEquals("report.pdf", attachment.name)
        assertEquals(fileBytes.size.toLong(), attachment.bytes ?: -1L)
        assertEquals("application/pdf", attachment.mediaType)
    }

    @Test
    fun `stored copy survives source deletion and clearing cache directory`() {
        val appDir = File(root, "app").apply { mkdirs() }
        val filesDir = File(appDir, "files").apply { mkdirs() }
        val cacheDir = File(appDir, "cache").apply { mkdirs() }
        val staged = File(cacheDir, "attachments/pick.jpg").apply {
            parentFile!!.mkdirs()
            writeBytes("cached-source".toByteArray())
        }
        val store = SentMediaStore(File(filesDir, "sent-media"))
        val source = SentMediaSource(
            file = staged,
            name = "pick.jpg",
            kind = "image",
            mediaType = "image/jpeg",
            isImage = true,
            pixelWidth = 10,
            pixelHeight = 20,
        )
        val bundle = store.record("s1", "[Photo]", listOf(source), nowMillis = 50L)!!
        assertNotNull(bundle)

        cacheDir.deleteRecursively()
        assertFalse(staged.exists())
        assertFalse(cacheDir.exists())
        assertTrue(File(filesDir, "sent-media").isDirectory)

        val fresh = SentMediaStore(File(filesDir, "sent-media"))
        val restored = fresh.bundle("s1", "[Photo]")!!
        val file = fresh.displayFile(restored.items.single(), "s1")!!
        assertArrayEquals("cached-source".toByteArray(), file.readBytes())
    }

    @Test
    fun `bad index json loads empty and recovers on next record`() {
        root.mkdirs()
        File(root, SentMediaStore.INDEX_FILE_NAME).writeText("{ definitely not json")
        val store = SentMediaStore(root)
        assertTrue(store.bundles("s", "hi").isEmpty())
        assertTrue(store.allBundles().isEmpty())

        val bundle = store.record("s", "hi", listOf(fileSource()), nowMillis = 10L)
        assertNotNull(bundle)
        val reopened = SentMediaStore(root)
        assertEquals(bundle!!.id, reopened.bundle("s", "hi")!!.id)
    }

    @Test
    fun `duplicate same session prompt and attachments updates without growing`() {
        val store = SentMediaStore(root)
        val firstBytes = "first-version".toByteArray()
        val first = store.record(
            "s",
            "same prompt",
            listOf(fileSource(name = "doc.txt", bytes = firstBytes, mediaType = "text/plain")),
            nowMillis = 100L,
        )!!
        val oldFile = store.originalFile(first.items.single(), "s")!!
        assertTrue(oldFile.isFile)

        val second = store.record(
            "s",
            "same prompt",
            listOf(fileSource(name = "doc.txt", bytes = firstBytes, mediaType = "text/plain")),
            nowMillis = 200L,
        )
        assertNotNull(second)
        second!!
        assertEquals(first.id, second.id)
        assertEquals(200L, second.createdAt)
        assertEquals(1, store.bundles("s", "same prompt").size)
        assertFalse(oldFile.exists())
        val newFile = store.originalFile(second.items.single(), "s")!!
        assertTrue(newFile.isFile)
        assertArrayEquals(firstBytes, newFile.readBytes())
        assertEquals(1, SentMediaStore(root).bundles("s", "same prompt").size)

        // Same prompt with different attachment content is a distinct send.
        val third = store.record(
            "s",
            "same prompt",
            listOf(fileSource(name = "doc.txt", bytes = "other-version".toByteArray(), mediaType = "text/plain")),
            nowMillis = 300L,
        )!!
        assertEquals(2, store.bundles("s", "same prompt").size)
        assertEquals(third.id, store.bundle("s", "same prompt", occurrenceFromEnd = 0)!!.id)
        assertEquals(second.id, store.bundle("s", "same prompt", occurrenceFromEnd = 1)!!.id)
        assertNull(store.bundle("s", "same prompt", occurrenceFromEnd = 2))
        assertNull(store.bundle("s", "same prompt", occurrenceFromEnd = -1))
    }

    @Test
    fun `different sessions isolate and forgetSession or clear remove only their files`() {
        val store = SentMediaStore(root)
        val s1 = store.record(
            "s1",
            "shared words",
            listOf(fileSource(name = "a.txt", bytes = "a".toByteArray(), mediaType = "text/plain")),
            nowMillis = 1L,
        )!!
        val s2 = store.record(
            "s2",
            "shared words",
            listOf(fileSource(name = "a.txt", bytes = "a".toByteArray(), mediaType = "text/plain")),
            nowMillis = 2L,
        )!!
        val s1File = store.originalFile(s1.items.single(), "s1")!!
        val s2File = store.originalFile(s2.items.single(), "s2")!!
        assertNull(store.bundle("s2", "other"))
        assertEquals(listOf(s1.id), store.bundles("s1", "shared words").map { it.id })
        assertEquals(listOf(s2.id), store.bundles("s2", "shared words").map { it.id })

        assertTrue(store.forgetSession("s1"))
        assertTrue(store.bundles("s1", "shared words").isEmpty())
        assertNull(store.bundle("s1", "shared words"))
        assertFalse(s1File.exists())
        assertNotNull(store.bundle("s2", "shared words"))
        assertTrue(s2File.isFile)
        val reopened = SentMediaStore(root)
        assertNull(reopened.bundle("s1", "shared words"))
        assertEquals(s2.id, reopened.bundle("s2", "shared words")!!.id)

        assertTrue(reopened.clear())
        assertTrue(reopened.allBundles().isEmpty())
        assertFalse(s2File.exists())
        assertFalse(root.exists())
        assertTrue(SentMediaStore(root).allBundles().isEmpty())
    }

    @Test
    fun `media only placeholder matching and raw text rules`() {
        val store = SentMediaStore(root)
        val image = store.record("s", "", listOf(imageSource()), nowMillis = 100L)!!
        assertEquals("[Photo]", image.promptKey)
        assertTrue(image.isMediaOnlyPlaceholder)
        assertEquals(image.id, store.bundle("s", "[Photo]")!!.id)
        assertEquals(image.id, store.bundle("s", "  [Photo]\r\n")!!.id)
        assertEquals(image.id, store.bundle("s", "")!!.id)

        val file = store.record("s", "", listOf(fileSource(name = "report.pdf")), nowMillis = 200L)!!
        assertEquals("[File: report.pdf]", file.promptKey)
        assertTrue(file.isMediaOnlyPlaceholder)
        assertEquals(file.id, store.bundle("s", "[File: report.pdf]")!!.id)
        assertEquals(listOf(image.id, file.id), store.bundles("s", "").map { it.id })
        assertEquals(listOf(image.id), store.bundles("s", "[Photo]").map { it.id })

        val multi = store.record(
            "s",
            "",
            listOf(imageSource(), fileSource(name = "notes.txt", mediaType = "text/plain")),
            nowMillis = 300L,
        )!!
        assertEquals("[Photo]\n[File: notes.txt]", multi.promptKey)
        assertTrue(multi.isMediaOnlyPlaceholder)
        assertEquals(multi.id, store.bundle("s", "[Photo]\n[File: notes.txt]")!!.id)
        // A first-attachment-only optimistic placeholder still matches as a prefix.
        assertEquals(listOf(image.id, multi.id), store.bundles("s", "[Photo]").map { it.id })
        assertEquals(multi.id, store.bundle("s", "[Photo]")!!.id)

        val typed = store.record("s", "  look at this  ", listOf(imageSource()), nowMillis = 400L)!!
        assertEquals("look at this", typed.promptKey)
        assertFalse(typed.isMediaOnlyPlaceholder)
        assertEquals(typed.id, store.bundle("s", "look at this")!!.id)
        assertTrue(store.bundles("s", "[Photo]").none { it.id == typed.id })

        val literal = store.record(
            "literal",
            "[Photo]",
            listOf(imageSource()),
            nowMillis = 500L,
            rawUserText = "[Photo]",
        )!!
        assertEquals("[Photo]", literal.promptKey)
        assertFalse(literal.isMediaOnlyPlaceholder)

        val rawBlank = store.record(
            "blank",
            "[Photo]",
            listOf(imageSource()),
            nowMillis = 600L,
            rawUserText = "   ",
        )!!
        assertTrue(rawBlank.isMediaOnlyPlaceholder)
    }

    @Test
    fun `host file placeholder blocks still match the locally archived send`() {
        assertEquals(
            "e2e media send",
            stripHostFilePlaceholders(
                "e2e media send\n[File: e2e-doc.txt]\n/private/tmp/uploads/e2e-doc.txt",
            ),
        )
        assertEquals(
            "",
            stripHostFilePlaceholders(
                "[File: a.pdf]\n/Users/me/a.pdf\n[File: b.txt]\nC:\\tmp\\b.txt",
            ),
        )
        assertEquals(
            "keep my words",
            stripHostFilePlaceholders("keep my words"),
        )
        val store = SentMediaStore(root)
        val recorded = store.record(
            sessionId = "s",
            promptText = "e2e media send",
            sourceFiles = listOf(
                imageSource(name = "24.jpg"),
                fileSource(name = "e2e-doc.txt", bytes = ByteArray(64) { 1 }),
            ),
            rawUserText = "e2e media send",
        )!!
        val transcriptText = "e2e media send\n[File: e2e-doc.txt]\n/private/tmp/uploads/e2e-doc.txt"
        assertEquals(recorded.id, store.bundle("s", transcriptText)?.id)
        assertEquals(recorded.id, store.bundle("s", "e2e media send")?.id)
    }

    @Test
    fun `placeholder recognition follows host summary grammar`() {
        assertTrue(isAutoPlaceholderPrompt("[Photo]"))
        assertTrue(isAutoPlaceholderPrompt("  [Photo]\n"))
        assertTrue(isAutoPlaceholderPrompt("[File: report.pdf]"))
        assertTrue(isAutoPlaceholderPrompt("[File: scan.PNG]"))
        assertTrue(isAutoPlaceholderPrompt("[Photo]\n[File: a.pdf]"))
        assertTrue(isAutoPlaceholderPrompt("[File]"))
        assertFalse(isAutoPlaceholderPrompt(""))
        assertFalse(isAutoPlaceholderPrompt("hello"))
        assertFalse(isAutoPlaceholderPrompt("see [Photo]"))
        assertFalse(isAutoPlaceholderPrompt("[Photo] extra"))
        assertFalse(isAutoPlaceholderPrompt("[File: ]"))
        assertTrue(isMediaOnlyPrompt(""))
        assertTrue(isMediaOnlyPrompt(" \n "))
        assertTrue(isMediaOnlyPrompt("[Photo]"))
        assertFalse(isMediaOnlyPrompt("hello"))
        assertEquals("line1\nline2", normalizePromptKey("  line1\r\nline2 \n"))
    }

    @Test
    fun `lru eviction removes oldest bundle files and index entries`() {
        val store = SentMediaStore(root, maxStorageBytes = 15_000L)
        val tenK = ByteArray(10_000) { 0x41 }
        val first = store.record(
            "s",
            "first",
            listOf(fileSource(name = "first.bin", bytes = tenK, mediaType = "application/octet-stream")),
            nowMillis = 1000L,
        )!!
        val oldFile = store.originalFile(first.items.single(), "s")!!
        assertTrue(oldFile.isFile)

        val second = store.record(
            "s",
            "second",
            listOf(fileSource(name = "second.bin", bytes = ByteArray(10_000) { 0x42 }, mediaType = "application/octet-stream")),
            nowMillis = 2000L,
        )!!
        val newFile = store.originalFile(second.items.single(), "s")!!
        assertTrue(newFile.isFile)
        assertFalse(oldFile.exists())
        assertNull(store.bundle("s", "first"))
        assertEquals(second.id, store.bundle("s", "second")!!.id)
        assertTrue(store.storedBytes() <= 15_000L)

        val indexText = File(root, SentMediaStore.INDEX_FILE_NAME).readText()
        assertFalse(indexText.contains(first.id))
        assertTrue(indexText.contains(second.id))
        val reopened = SentMediaStore(root)
        assertNull(reopened.bundle("s", "first"))
        assertEquals(second.id, reopened.bundle("s", "second")!!.id)
    }

    @Test
    fun `lru favors recently touched and leased bundles`() {
        fun tenK(byte: Int) = ByteArray(10_000) { byte.toByte() }

        val recencyRoot = File(root, "recency").apply { mkdirs() }
        val store = SentMediaStore(recencyRoot, maxStorageBytes = 25_000L)
        val a = store.record(
            "s",
            "a",
            listOf(fileSource(name = "a.bin", bytes = tenK(1), mediaType = "application/octet-stream")),
            nowMillis = 1000L,
        )!!
        store.record(
            "s",
            "b",
            listOf(fileSource(name = "b.bin", bytes = tenK(2), mediaType = "application/octet-stream")),
            nowMillis = 2000L,
        )
        assertTrue(store.touch(a.id, nowMillis = 3000L))
        store.record(
            "s",
            "c",
            listOf(fileSource(name = "c.bin", bytes = tenK(3), mediaType = "application/octet-stream")),
            nowMillis = 4000L,
        )
        assertNotNull(store.bundle("s", "a"))
        assertNull(store.bundle("s", "b"))
        assertNotNull(store.bundle("s", "c"))

        val reopened = SentMediaStore(recencyRoot)
        assertNotNull(reopened.bundle("s", "a"))
        assertNull(reopened.bundle("s", "b"))
        assertNotNull(reopened.bundle("s", "c"))

        val leaseRoot = File(root, "lease").apply { mkdirs() }
        val leaseStore = SentMediaStore(leaseRoot, maxStorageBytes = 25_000L)
        val pinned = leaseStore.record(
            "s",
            "pinned",
            listOf(fileSource(name = "pinned.bin", bytes = tenK(4), mediaType = "application/octet-stream")),
            nowMillis = 1000L,
        )!!
        val pinnedFile = leaseStore.originalFile(pinned.items.single(), "s")!!
        val middle = leaseStore.record(
            "s",
            "middle",
            listOf(fileSource(name = "middle.bin", bytes = tenK(5), mediaType = "application/octet-stream")),
            nowMillis = 2000L,
        )!!
        val lease = leaseStore.lease(pinned.id)
        assertNotNull(lease)
        val newest = leaseStore.record(
            "s",
            "newest",
            listOf(fileSource(name = "newest.bin", bytes = tenK(6), mediaType = "application/octet-stream")),
            nowMillis = 3000L,
        )
        assertNotNull(newest)
        // The pinned oldest bundle survives; the unpinned middle bundle is evicted.
        assertNotNull(leaseStore.bundle("s", "pinned"))
        assertNull(leaseStore.bundle("s", "middle"))
        assertNotNull(leaseStore.bundle("s", "newest"))
        assertTrue(pinnedFile.isFile)
        assertNull(leaseStore.originalFile(middle.items.single(), "s"))
        lease!!.close()
    }

    @Test
    fun `atomic index write failure preserves previous index and removes staged files`() {
        var failMoves = false
        val store = SentMediaStore(
            rootDirectory = root,
            moveAtomically = { source, target ->
                if (failMoves) throw IOException("simulated atomic move failure")
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            },
        )
        val firstBytes = "first".toByteArray()
        val first = store.record(
            "s",
            "first",
            listOf(fileSource(name = "first.txt", bytes = firstBytes, mediaType = "text/plain")),
            nowMillis = 10L,
        )!!
        val firstFile = store.originalFile(first.items.single(), "s")!!
        val filesBefore = root.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).path }
            .toSet()

        failMoves = true
        val failed = store.record(
            "s",
            "second",
            listOf(fileSource(name = "second.txt", bytes = "second".toByteArray(), mediaType = "text/plain")),
            nowMillis = 20L,
        )
        assertNull(failed)
        // Replacing an existing bundle must also leave the confirmed copy untouched.
        val failedUpdate = store.record(
            "s",
            "first",
            listOf(fileSource(name = "first.txt", bytes = "new-bytes".toByteArray(), mediaType = "text/plain")),
            nowMillis = 30L,
        )
        assertNull(failedUpdate)

        val stillThere = store.bundle("s", "first")!!
        assertEquals(first.id, stillThere.id)
        assertArrayEquals(firstBytes, store.originalFile(stillThere.items.single(), "s")!!.readBytes())
        assertNull(store.bundle("s", "second"))
        assertEquals(firstFile.canonicalPath, store.originalFile(first.items.single(), "s")!!.canonicalPath)
        assertEquals(
            filesBefore,
            root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).path }.toSet(),
        )
        assertTrue(root.walkTopDown().none { it.isFile && it.name.endsWith(".tmp") })

        failMoves = false
        val third = store.record(
            "s",
            "third",
            listOf(fileSource(name = "third.txt", bytes = "third".toByteArray(), mediaType = "text/plain")),
            nowMillis = 40L,
        )
        assertNotNull(third)
        val reopened = SentMediaStore(root)
        assertEquals(setOf(first.id, third!!.id), reopened.allBundles().map { it.id }.toSet())
    }

    @Test
    fun `zero byte missing and invalid display sources are rejected without residue`() {
        val store = SentMediaStore(root)
        val empty = File(sourcesDir, "empty.txt").apply { createNewFile() }
        assertNull(store.record("s", "zero", listOf(SentMediaSource(empty, "empty.txt", "file", "text/plain", false))))

        val missing = File(sourcesDir, "missing.txt")
        assertNull(store.record("s", "missing", listOf(SentMediaSource(missing, "missing.txt", "file", "text/plain", false))))

        val validFile = makeFile("valid.txt", "valid".toByteArray())
        val missingDisplay = SentMediaSource(
            file = validFile,
            name = "valid.txt",
            kind = "image",
            mediaType = "image/jpeg",
            isImage = true,
            displayFile = File(sourcesDir, "no-display.jpg"),
        )
        assertNull(store.record("s", "invalid-display", listOf(missingDisplay)))
        assertTrue(store.allBundles().isEmpty())
        assertTrue(root.walkTopDown().none { it.isFile })
        assertTrue(validFile.isFile)

        val oversizedRoot = File(root, "oversized").apply { mkdirs() }
        val smallStore = SentMediaStore(oversizedRoot, maxStorageBytes = 100L)
        assertNull(
            smallStore.record(
                "s",
                "too-big",
                listOf(fileSource(name = "big.bin", bytes = ByteArray(1000) { 1 }, mediaType = "application/octet-stream")),
                nowMillis = 1L,
            ),
        )
        assertTrue(smallStore.allBundles().isEmpty())
        assertEquals(0L, smallStore.storedBytes())
        assertTrue(oversizedRoot.walkTopDown().none { it.isFile && it.name != SentMediaStore.INDEX_FILE_NAME })
    }

    @Test
    fun `illegal session and source names stay contained and sanitized`() {
        val store = SentMediaStore(root)
        val source = SentMediaSource(
            file = makeFile("upload.txt", "payload".toByteArray()),
            name = "../../evil/../report\u0000.txt",
            kind = "file",
            mediaType = "text/plain",
            isImage = false,
        )
        val bundle = store.record("../../escape/session?x=1", "hi", listOf(source), nowMillis = 5L)
        assertNotNull(bundle)
        bundle!!
        val item = bundle.items.single()
        assertEquals("report_.txt", item.name)
        assertFalse(item.name.contains('/'))
        assertFalse(item.name.contains('\u0000'))
        assertArrayEquals("payload".toByteArray(), store.originalFile(item, bundle.sessionId)!!.readBytes())

        val rootCanonical = root.canonicalFile
        val files = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty())
        assertTrue(files.all { it.canonicalFile.path.startsWith(rootCanonical.path + File.separator) })
        assertFalse(File(root.parentFile, "escape").exists())
        val reopened = SentMediaStore(root)
        assertEquals(bundle.id, reopened.bundle(bundle.sessionId, "hi")!!.id)
    }

    @Test
    fun `large file streams into the copy and remains readable after reopen`() {
        val store = SentMediaStore(root)
        val large = ByteArray(2 * 1024 * 1024) { index -> (index % 251).toByte() }
        val source = SentMediaSource(
            file = makeFile("large.bin", large),
            name = "large.bin",
            kind = "file",
            mediaType = "application/octet-stream",
            isImage = false,
        )
        val bundle = store.record("s", "[File: large.bin]", listOf(source), nowMillis = 1L)!!
        val item = bundle.items.single()
        assertEquals(large.size.toLong(), item.byteSize)
        val stored = store.originalFile(item, "s")!!
        assertEquals(large.size.toLong(), stored.length())
        val reopened = SentMediaStore(root)
        val restored = reopened.bundle("s", "[File: large.bin]")!!
        assertArrayEquals(large, reopened.originalFile(restored.items.single(), "s")!!.readBytes())
    }

    @Test
    fun `staged and draft adapters preserve metadata and legacy constructors`() {
        val file = makeFile("shot.jpg", byteArrayOf(1, 2, 3))
        val legacy = StagedAttachment(file, "shot.jpg", "image", "image/jpeg")
        assertNull(legacy.pixelWidth)
        assertNull(legacy.pixelHeight)
        assertNull(legacy.displayFile)
        assertNull(legacy.thumbnailFile)
        val enriched = legacy.copy(pixelWidth = 800, pixelHeight = 600)
        val source = enriched.toSentMediaSource()
        assertEquals(file, source.file)
        assertEquals("shot.jpg", source.name)
        assertEquals("image", source.kind)
        assertEquals("image/jpeg", source.mediaType)
        assertTrue(source.isImage)
        assertEquals(800, source.pixelWidth ?: -1)
        assertEquals(600, source.pixelHeight ?: -1)

        val draft = DraftAttachment(
            key = "k",
            name = "notes.txt",
            bytes = 5L,
            kind = "file",
            mediaType = "text/plain",
            file = file,
        )
        val draftSource = draft.toSentMediaSource()
        assertEquals(file, draftSource.file)
        assertEquals("notes.txt", draftSource.name)
        assertFalse(draftSource.isImage)
        assertEquals("text/plain", draftSource.mediaType)
    }

    @Test
    fun `draft attachment pixel size and derived files reach the recorded bundle`() {
        val file = makeFile("photo.jpg", byteArrayOf(1, 2, 3))
        val display = makeFile("display.jpg", byteArrayOf(4, 5, 6, 7))
        val thumbnail = makeFile("thumb.jpg", byteArrayOf(8, 9))
        val draft = DraftAttachment(
            key = "photo",
            name = "photo.jpg",
            bytes = 3L,
            kind = "image",
            mediaType = "image/jpeg",
            file = file,
            pixelWidth = 1600,
            pixelHeight = 900,
            displayFile = display,
            thumbnailFile = thumbnail,
        )

        val source = draft.toSentMediaSource()
        assertEquals(1600, source.pixelWidth)
        assertEquals(900, source.pixelHeight)
        assertEquals(display, source.displayFile)
        assertEquals(thumbnail, source.thumbnailFile)

        val store = SentMediaStore(root)
        val bundle = store.record("s", "look", listOf(source), nowMillis = 1L)!!
        val item = bundle.items.single()
        assertEquals(1600, item.pixelWidth)
        assertEquals(900, item.pixelHeight)
        assertArrayEquals(display.readBytes(), store.displayFile(item, "s")!!.readBytes())
        assertArrayEquals(thumbnail.readBytes(), store.thumbnailFile(item, "s")!!.readBytes())
    }

    @Test
    fun `concurrent records keep the index valid`() {
        val store = SentMediaStore(root, maxStorageBytes = 50L * 1024 * 1024)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0 until 4).map { thread ->
                Callable {
                    (0 until 3).count { index ->
                        val bytes = ByteArray(1024) { offset -> (thread + index + offset).toByte() }
                        val file = File(sourcesDir, "t$thread-$index.bin").apply { writeBytes(bytes) }
                        val source = SentMediaSource(
                            file = file,
                            name = "t$thread-$index.bin",
                            kind = "file",
                            mediaType = "application/octet-stream",
                            isImage = false,
                        )
                        store.record(
                            "session-$thread",
                            "prompt-$index",
                            listOf(source),
                            nowMillis = 1000L * index + thread + 1,
                        ) != null
                    }
                }
            }
            val counts = pool.invokeAll(tasks).map { it.get() }
            assertEquals(listOf(3, 3, 3, 3), counts)
            val reopened = SentMediaStore(root)
            assertEquals(12, reopened.allBundles().size)
            for (thread in 0 until 4) {
                assertEquals(3, reopened.bundles("session-$thread").size)
            }
            val indexText = File(root, SentMediaStore.INDEX_FILE_NAME).readText()
            assertTrue(indexText.startsWith("{"))
        } finally {
            pool.shutdownNow()
        }
    }
}
