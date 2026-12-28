package me.shirazu.dshmizar.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.shirazu.dshmizar.DraftAttachment
import me.shirazu.dshmizar.UiState
import me.shirazu.mizar.kit.AcceptanceResult
import me.shirazu.mizar.kit.ConversationItem
import me.shirazu.mizar.kit.PromptResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Sending a prompt, and stopping a turn.
 *
 * Everything here happens in the two seconds after a tap, and every failure looks the
 * same from the outside: the message does not appear. The difference is whether the
 * host never got it (a refused attachment), got it and dropped it (a reused request
 * id), or got it and the phone read the log too early -- three causes that need three
 * different answers, and only one of which is worth retrying.
 */
class SendCoordinatorTest {

    private class Fixture(
        sessionId: String? = "s1",
        connected: Boolean = true,
    ) {
        val server = FakeLink()
        /** The send's own coroutine: a test joins it instead of guessing at timing. */
        private val job = Job()
        val state = MutableStateFlow(UiState(selectedSessionId = sessionId, isLocalNetwork = true))
        var clears = 0
        var hides = 0
        var reloads = 0
        var reads = 0
        val archived = mutableListOf<Triple<String, String, List<DraftAttachment>>>()
        val events = mutableListOf<String>()
        var archiveFailure: Throwable? = null

        /** What a read puts into the transcript, given which read it is. */
        var onRead: ((Int) -> Unit)? = null

        val coordinator = SendCoordinator(
            store = FlowStateStore(state),
            // Unconfined: a send has finished by the time it returns, so a test only has
            // to say what the host answers.
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            strings = MarkerText(),
            describe = { error -> "described:${error.message}" },
            link = { if (connected) server else null },
            reload = { reloads += 1 },
            readOnce = {
                reads += 1
                onRead?.invoke(reads)
            },
            clearAttachments = {
                clears += 1
                events += "clear"
            },
            hideCard = { hides += 1 },
            io = Dispatchers.Unconfined,
            archive = { sessionId, promptText, attachments ->
                events += "archive"
                archived += Triple(sessionId, promptText, attachments)
                archiveFailure?.let { throw it }
            },
        )

        val ui get() = state.value

        /** Run the send to completion, including the wait for the log to catch up. */
        fun settle() = runBlocking { job.children.toList().forEach { it.join() } }
    }

    private class MarkerText : Text {
        override fun get(id: Int): String = "res:$id"
        override fun get(id: Int, vararg args: Any): String = "res:$id:" + args.joinToString(",")
    }

    private class FakeLink : SendLink {
        val prompts = mutableListOf<JsonObject>()
        val cancels = mutableListOf<JsonObject>()
        var answer = PromptResult(accepted = true)
        var cancelFailure: Throwable? = null
        var promptFailure: Throwable? = null

        /** When set, the prompt waits here, so a send can be caught mid-flight. */
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun prompt(payload: JsonObject): PromptResult {
            prompts += payload
            gate?.await()
            promptFailure?.let { throw it }
            return answer
        }

        override suspend fun cancel(payload: JsonObject): AcceptanceResult {
            cancels += payload
            cancelFailure?.let { throw it }
            return AcceptanceResult(accepted = true)
        }
    }

    private companion object {
        fun draft(
            key: String,
            readyId: String? = "up-$key",
            error: String? = null,
            name: String = "$key.png",
            kind: String = "image",
            mediaType: String = "image/png",
            pixelWidth: Int? = null,
            pixelHeight: Int? = null,
        ): DraftAttachment = DraftAttachment(
            key = key,
            name = name,
            bytes = 10,
            kind = kind,
            mediaType = mediaType,
            file = File("staging/$name"),
            readyId = readyId,
            error = error,
            pixelWidth = pixelWidth,
            pixelHeight = pixelHeight,
        )

        fun userMessage(text: String): ConversationItem.Message =
            ConversationItem.Message("seq-1", ConversationItem.Role.USER, text, 1_000L)
    }

    @Test
    fun `a second press while the first is in flight does not send twice`() = runBlocking {
        val f = Fixture()
        val gate = CompletableDeferred<Unit>()
        f.server.gate = gate

        // The button and the keyboard's action both fire for one press.
        f.coordinator.send("hello")
        f.coordinator.send("hello")
        gate.complete(Unit)
        f.settle()

        // Two frames with two request ids are two messages to the host: one runs and
        // answers, the other is left with no turn and is drawn as 未完成 for ever.
        assertEquals("one press is one prompt, not two", 1, f.server.prompts.size)
    }

    @Test
    fun `a second message typed after the frame went out is a second prompt`() = runBlocking {
        val f = Fixture()
        val gate = CompletableDeferred<Unit>()
        f.server.gate = gate

        f.coordinator.send("first")
        gate.complete(Unit)
        f.settle()
        f.coordinator.send("second")
        f.settle()

        // The guard is released when the frame is away, not when the log catches up:
        // two messages typed quickly are two prompts.
        assertEquals(2, f.server.prompts.size)
    }

    @Test
    fun `nothing is sent when the composer is empty`() {        val f = Fixture()

        f.coordinator.send("   ")
        f.settle()

        assertEquals(0, f.server.prompts.size)
        assertNull(f.ui.problem)
    }

    @Test
    fun `a message that is still uploading is refused before it is sent`() {
        val f = Fixture()
        f.state.value = f.ui.copy(attachments = listOf(draft("a", readyId = null)))

        f.coordinator.send("hello")
        f.settle()

        assertEquals("the host must not receive a prompt whose file it cannot open", 0, f.server.prompts.size)
        assertTrue("the operator is told why: ${f.ui.problem}", f.ui.problem!!.startsWith("res:"))
    }

    @Test
    fun `a failed attachment is refused with its own words`() {
        val f = Fixture()
        f.state.value = f.ui.copy(attachments = listOf(draft("a", readyId = null, error = "too big")))

        f.coordinator.send("hello")
        f.settle()

        assertEquals(0, f.server.prompts.size)
        assertEquals("too big", f.ui.problem)
    }

    @Test
    fun `a plain message goes with its text and no attachments`() {
        val f = Fixture()

        f.coordinator.send("hello")
        f.settle()

        val sent = f.server.prompts.single()
        assertEquals(JsonPrimitive("hello"), sent["text"])
        assertEquals(JsonPrimitive("s1"), sent["sessionId"])
        assertFalse("no attachmentIds key at all, not an empty array", sent.containsKey("attachmentIds"))
    }

    @Test
    fun `an attachment-only message still carries an empty text`() {
        val f = Fixture()
        f.state.value = f.ui.copy(attachments = listOf(draft("a")))

        f.coordinator.send("")
        f.settle()

        val sent = f.server.prompts.single()
        assertEquals("an omitted text is a malformed frame, not 'no text'", JsonPrimitive(""), sent["text"])
        assertEquals(JsonArray(listOf(JsonPrimitive("up-a"))), sent["attachmentIds"])
    }

    @Test
    fun `every submission gets its own request id`() {
        val f = Fixture()

        f.coordinator.send("one")
        f.settle()
        f.coordinator.send("one")

        val ids = f.server.prompts.map { it["requestId"].toString() }
        assertEquals(2, ids.size)
        assertNotEquals("a reused id makes the second message look like a retry", ids[0], ids[1])
    }

    @Test
    fun `a refused prompt keeps the staged files and says so`() {
        val f = Fixture()
        f.server.answer = PromptResult(accepted = false)

        f.coordinator.send("hello")
        f.settle()

        assertEquals("the host did not accept the message", f.ui.problem)
        assertEquals("the files are still ours to retry with", 0, f.clears)
        assertEquals("and there is nothing new to read", 0, f.reloads)
    }

    @Test
    fun `an accepted prompt hands the files over and reads until the message appears`() {
        val f = Fixture()
        // The first read misses it -- the log is written asynchronously -- and the
        // second one has it.
        f.onRead = { attempt ->
            if (attempt >= 2) f.state.value = f.ui.copy(conversation = listOf(userMessage("hello")))
        }

        f.coordinator.send("hello")
        f.settle()

        assertEquals(1, f.clears)
        assertEquals("the read that found it ends the wait", 2, f.reads)
        assertEquals("then the screen is reloaded properly", 1, f.reloads)
    }

    @Test
    fun `the wait stops at the first read that sees the message`() {
        val f = Fixture()
        f.onRead = { f.state.value = f.ui.copy(conversation = listOf(userMessage("hello"))) }

        f.coordinator.send("hello")
        f.settle()

        assertEquals("a host that wrote it at once costs one read, not eight", 1, f.reads)
    }

    @Test
    fun `an attachment-only prompt does not wait for a message`() {
        val f = Fixture()
        f.state.value = f.ui.copy(attachments = listOf(draft("a")))

        f.coordinator.send("")
        f.settle()

        assertEquals("there is no text to look for", 0, f.reads)
        assertEquals("but the screen is still reloaded", 1, f.reloads)
    }

    @Test
    fun `a failed send says why and reads nothing`() {
        val f = Fixture()
        f.server.promptFailure = IllegalStateException("socket gone")

        f.coordinator.send("hello")
        f.settle()

        assertEquals("described:socket gone", f.ui.problem)
        assertEquals(0, f.reads)
        assertEquals(0, f.reloads)
        assertEquals("the files are still ours", 0, f.clears)
    }

    @Test
    fun `the result callback reports acceptance after the frame is away`() = runBlocking {
        val f = Fixture()
        val results = mutableListOf<Boolean>()

        f.coordinator.send("hello", onResult = results::add)
        f.settle()

        assertEquals(listOf(true), results)
    }

    @Test
    fun `the result callback reports refusal so the caller can keep the draft`() = runBlocking {
        val f = Fixture()
        f.server.answer = PromptResult(accepted = false)
        val results = mutableListOf<Boolean>()

        f.coordinator.send("hello", onResult = results::add)
        f.settle()

        assertEquals(listOf(false), results)
    }

    @Test
    fun `a refresh failure after acceptance is not reported as a send failure`() = runBlocking {
        val f = Fixture()
        f.onRead = { throw IllegalStateException("refresh failed") }
        val results = mutableListOf<Boolean>()

        f.coordinator.send("hello", onResult = results::add)
        f.settle()

        assertEquals(listOf(true), results)
        assertEquals("described:refresh failed", f.ui.problem)
        assertEquals(1, f.clears)
    }

    @Test
    fun `sending without a connection does nothing`() {
        val f = Fixture(connected = false)

        f.coordinator.send("hello")
        f.settle()

        assertEquals(0, f.server.prompts.size)
        assertNull(f.ui.problem)
    }

    @Test
    fun `cancelling another session does not read this one again`() {
        val f = Fixture(sessionId = "s1")

        f.coordinator.cancel("s2")
        f.settle()

        assertEquals("the stop still goes out", JsonPrimitive("s2"), f.server.cancels.single()["sessionId"])
        assertEquals("but s1 is not the session that changed", 0, f.reloads)
        assertEquals(1, f.hides)
    }

    @Test
    fun `cancelling the open session reads it again`() {
        val f = Fixture(sessionId = "s1")

        f.coordinator.cancel("s1")
        f.settle()

        assertEquals(1, f.reloads)
    }

    @Test
    fun `a stop takes the card down even when the host refuses`() {
        val f = Fixture(sessionId = "s1")
        f.server.cancelFailure = IllegalStateException("turn already over")

        f.coordinator.cancel("s1")
        f.settle()

        assertEquals("the card is about the stop, not about the acknowledgement", 1, f.hides)
        assertEquals("the screen is still read again", 1, f.reloads)
    }

    @Test
    fun `stopping without a connection leaves the card alone`() {
        val f = Fixture(connected = false)

        f.coordinator.cancel("s1")
        f.settle()

        assertEquals(0, f.hides)
        assertEquals(0, f.reloads)
    }

    @Test
    fun `stopping with no session open does nothing`() {
        val f = Fixture(sessionId = null)

        f.coordinator.cancelTurn()
        f.settle()

        assertEquals(0, f.server.cancels.size)
        assertEquals(0, f.hides)
    }

    @Test
    fun `an accepted attachment send archives before clearing the drafts`() {
        val f = Fixture()
        f.state.value = f.ui.copy(
            attachments = listOf(draft("photo", pixelWidth = 1600, pixelHeight = 1200)),
        )

        f.coordinator.send("", steer = false)
        f.settle()

        assertEquals(1, f.archived.size)
        val (sessionId, promptText, attachments) = f.archived.single()
        assertEquals("s1", sessionId)
        assertEquals("media-only send keeps the original blank prompt text", "", promptText)
        assertEquals(1, attachments.size)
        assertEquals(1600, attachments.single().pixelWidth)
        assertEquals(1200, attachments.single().pixelHeight)
        assertEquals("the copy must happen before the staged files are deleted", listOf("archive", "clear"), f.events)
        assertEquals(1, f.clears)
    }

    @Test
    fun `an accepted typed prompt archives its original text`() {
        val f = Fixture()
        f.state.value = f.ui.copy(attachments = listOf(draft("photo")))

        f.coordinator.send("look at this")
        f.settle()

        assertEquals("look at this", f.archived.single().second)
        assertEquals(listOf("archive", "clear"), f.events)
    }

    @Test
    fun `a refused prompt keeps the drafts and never archives them`() {
        val f = Fixture()
        f.server.answer = PromptResult(accepted = false)
        f.state.value = f.ui.copy(attachments = listOf(draft("photo")))

        f.coordinator.send("hello")
        f.settle()

        assertTrue(f.archived.isEmpty())
        assertEquals(0, f.clears)
        assertTrue(f.events.isEmpty())
    }

    @Test
    fun `a failed or disconnected send never archives the drafts`() {
        val failed = Fixture()
        failed.server.promptFailure = IllegalStateException("socket gone")
        failed.state.value = failed.ui.copy(attachments = listOf(draft("photo")))
        failed.coordinator.send("hello")
        failed.settle()
        assertTrue(failed.archived.isEmpty())
        assertEquals(0, failed.clears)

        val offline = Fixture(connected = false)
        offline.state.value = offline.ui.copy(attachments = listOf(draft("photo")))
        offline.coordinator.send("hello")
        offline.settle()
        assertTrue(offline.archived.isEmpty())
        assertEquals(0, offline.clears)
    }

    @Test
    fun `plain messages and svg-only attachments are never archived`() {
        val plain = Fixture()
        plain.coordinator.send("hello")
        plain.settle()
        assertTrue(plain.archived.isEmpty())

        val svg = Fixture()
        svg.state.value = svg.ui.copy(
            attachments = listOf(
                draft("vector", name = "icon.svg", kind = "file", mediaType = "image/svg+xml"),
            ),
        )
        svg.coordinator.send("look")
        svg.settle()
        assertTrue("SVG has no local raster preview to archive", svg.archived.isEmpty())
        assertEquals(1, svg.clears)
    }

    @Test
    fun `an archive failure does not undo an accepted send or keep its drafts`() {
        val f = Fixture()
        f.archiveFailure = IllegalStateException("disk full")
        f.state.value = f.ui.copy(attachments = listOf(draft("photo")))
        val results = mutableListOf<Boolean>()

        f.coordinator.send("hello", onResult = results::add)
        f.settle()

        assertEquals(listOf(true), results)
        assertEquals(1, f.clears)
        assertEquals(1, f.reloads)
        assertNull(f.ui.problem)
    }
}
