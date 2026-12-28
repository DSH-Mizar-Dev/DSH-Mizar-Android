package me.shirazu.dshmizar.ui.conversation

import me.shirazu.dshmizar.store.SentMediaBundle
import me.shirazu.dshmizar.store.SentMediaItem
import me.shirazu.dshmizar.store.SentMediaSource
import me.shirazu.dshmizar.store.SentMediaStore
import me.shirazu.mizar.kit.ConversationAttachment
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.ConversationTurn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Mapping user messages onto the phone-local sent-media archive.
 *
 * The host transcript carries only prompt text and attachment metadata, while
 * the archive is keyed by session + normalized prompt text + occurrence from the
 * end. These tests pin that mapping, the image/file split and the fallback when
 * no local copy exists.
 */
class SentMediaPresentationTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("sent-media-presentation").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun user(id: String, text: String): ConversationItem.Message =
        ConversationItem.Message(id, ConversationItem.Role.USER, text, 1L)

    private fun assistant(id: String, text: String): ConversationItem.Message =
        ConversationItem.Message(id, ConversationItem.Role.ASSISTANT, text, 2L)

    private fun item(
        id: String = "item-1",
        isImage: Boolean = true,
        name: String = "photo.jpg",
        mediaType: String = "image/jpeg",
        bytes: Long = 1234L,
        width: Int? = 1600,
        height: Int? = 900,
    ): SentMediaItem = SentMediaItem(
        id = id,
        isImage = isImage,
        name = name,
        mediaType = mediaType,
        byteSize = bytes,
        pixelWidth = width,
        pixelHeight = height,
    )

    private fun bundle(
        id: String = "bundle-1",
        promptKey: String = "[Photo]",
        mediaOnly: Boolean = true,
        items: List<SentMediaItem> = listOf(item()),
    ): SentMediaBundle = SentMediaBundle(
        id = id,
        sessionId = "s1",
        promptKey = promptKey,
        isMediaOnlyPlaceholder = mediaOnly,
        createdAt = 1L,
        items = items,
    )

    @Test
    fun `occurrences count repeated user prompts from the end`() {
        val items = listOf(
            user("a", "hello"),
            assistant("a-answer", "hello"),
            user("b", "hello\r\n"),
            user("c", " [Photo] "),
            user("d", "[Photo]"),
            user("e", "other"),
        )

        val occurrences = SentMediaPresentation.occurrences(items)

        assertEquals(1, occurrences["a"])
        assertEquals(0, occurrences["b"])
        assertEquals(1, occurrences["c"])
        assertEquals(0, occurrences["d"])
        assertEquals(0, occurrences["e"])
        assertFalse("assistant text must not affect prompt occurrences", occurrences.containsKey("a-answer"))
    }

    @Test
    fun `occurrences from turns follow the log order of all turn items`() {
        val turns = listOf(
            ConversationTurn(
                turn = 1,
                prompts = listOf(user("first", "repeat")),
                steps = listOf(assistant("a1", "repeat")),
                startedAtMillis = 1L,
                endedAtMillis = 2L,
                endedReason = "completed",
            ),
            ConversationTurn(
                turn = 2,
                prompts = listOf(user("second", "repeat")),
                steps = emptyList(),
                startedAtMillis = 3L,
                endedAtMillis = null,
                endedReason = null,
            ),
        )

        val occurrences = SentMediaPresentation.occurrencesFromTurns(turns)

        assertEquals(1, occurrences["first"])
        assertEquals(0, occurrences["second"])
    }

    @Test
    fun `bubble model prefers the local bundle and resolves image and file copies`() {
        val thumbnail = File(tempDir, "thumb.jpg")
        val display = File(tempDir, "display.jpg")
        val original = File(tempDir, "original.jpg")
        val file = File(tempDir, "report.pdf")
        val image = item()
        val document = item(
            id = "item-2",
            isImage = false,
            name = "report.pdf",
            mediaType = "application/pdf",
            bytes = 2048L,
            width = null,
            height = null,
        )
        val hostAttachments = listOf(
            ConversationAttachment("image", "photo.jpg", 1234L, "image/jpeg", "host-image"),
            ConversationAttachment("file", "report.pdf", 2048L, "application/pdf", "host-file"),
        )

        val model = SentMediaPresentation.bubbleModel(
            text = "look at this",
            attachments = hostAttachments,
            bundle = bundle(promptKey = "look at this", mediaOnly = false, items = listOf(image, document)),
            thumbnailFile = { if (it.id == image.id) thumbnail else null },
            displayFile = { if (it.id == image.id) display else null },
            itemFile = { if (it.id == image.id) original else file },
        ) as SentMediaBubbleModel.Local

        val content = model.content
        assertEquals("bundle-1", content.bundleId)
        assertFalse(content.hideText)
        assertEquals(1, content.images.size)
        assertEquals(thumbnail, content.images.single().previewFile)
        assertEquals(display, content.images.single().fullFile)
        assertEquals(1, content.files.size)
        assertEquals(file, content.files.single().file)
        assertEquals("report.pdf", content.files.single().item.toConversationAttachment().name)
        assertEquals(2048L, content.files.single().item.toConversationAttachment().bytes)
    }

    @Test
    fun `image falls back from thumbnail to display to original and media-only hides placeholder text`() {
        val display = File(tempDir, "display.jpg")
        val original = File(tempDir, "original.jpg")
        val image = item()

        val noThumb = SentMediaPresentation.bubbleModel(
            text = "[Photo]",
            attachments = listOf(ConversationAttachment("image", "photo.jpg", 1234L)),
            bundle = bundle(items = listOf(image)),
            displayFile = { display },
            itemFile = { original },
        ) as SentMediaBubbleModel.Local
        assertEquals(display, noThumb.content.images.single().previewFile)
        assertEquals(display, noThumb.content.images.single().fullFile)
        assertTrue("a media-only placeholder is replaced by the image card", noThumb.content.hideText)

        val onlyOriginal = SentMediaPresentation.bubbleModel(
            text = "[Photo]",
            attachments = emptyList(),
            bundle = bundle(items = listOf(image)),
            itemFile = { original },
        ) as SentMediaBubbleModel.Local
        assertEquals(original, onlyOriginal.content.images.single().previewFile)
        assertEquals(original, onlyOriginal.content.images.single().fullFile)
    }

    @Test
    fun `missing or empty local bundles keep the existing attachment chips`() {
        val hostAttachments = listOf(
            ConversationAttachment("image", "photo.jpg", 4096L, "image/jpeg", "host-id"),
        )

        val missing = SentMediaPresentation.bubbleModel(
            text = "old message",
            attachments = hostAttachments,
            bundle = null,
        )
        assertEquals(SentMediaBubbleModel.Fallback(hostAttachments), missing)

        val empty = SentMediaPresentation.bubbleModel(
            text = "old message",
            attachments = hostAttachments,
            bundle = bundle(items = emptyList()),
        )
        assertEquals(SentMediaBubbleModel.Fallback(hostAttachments), empty)
    }

    @Test
    fun `repeated placeholder messages resolve their own occurrence bundle from the store`() {
        val sourceDir = File(tempDir, "sources").apply { mkdirs() }
        val firstFile = File(sourceDir, "first.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val secondFile = File(sourceDir, "second.jpg").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val store = SentMediaStore(File(tempDir, "store"))

        val first = store.record(
            sessionId = "s1",
            promptText = "",
            sourceFiles = listOf(
                SentMediaSource(
                    file = firstFile,
                    name = "first.jpg",
                    kind = "image",
                    mediaType = "image/jpeg",
                    isImage = true,
                    pixelWidth = 900,
                    pixelHeight = 600,
                ),
            ),
            nowMillis = 1L,
            rawUserText = "",
        )!!
        val second = store.record(
            sessionId = "s1",
            promptText = "",
            sourceFiles = listOf(
                SentMediaSource(
                    file = secondFile,
                    name = "second.jpg",
                    kind = "image",
                    mediaType = "image/jpeg",
                    isImage = true,
                    pixelWidth = 600,
                    pixelHeight = 600,
                ),
            ),
            nowMillis = 2L,
            rawUserText = "",
        )!!

        val messages = listOf(user("m1", "[Photo]"), user("m2", "[Photo]"))
        val occurrences = SentMediaPresentation.occurrences(messages)
        val firstBundle = store.bundle("s1", messages[0].text, occurrences.getValue("m1"))
        val secondBundle = store.bundle("s1", messages[1].text, occurrences.getValue("m2"))

        assertEquals(first.id, firstBundle!!.id)
        assertEquals(second.id, secondBundle!!.id)
        assertEquals(900, firstBundle.items.single().pixelWidth)
        assertEquals(600, secondBundle.items.single().pixelWidth)
    }
}
