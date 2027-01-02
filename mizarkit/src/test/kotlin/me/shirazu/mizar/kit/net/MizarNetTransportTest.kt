package me.shirazu.mizar.kit.net

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import me.shirazu.mizar.kit.Incoming
import me.shirazu.mizar.kit.OkHttpWebSocketTransport
import uniffi.mizar_ffi.CandidateInfo
import uniffi.mizar_ffi.PunchHealthInfo
import uniffi.mizar_ffi.PunchIntentInfo
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The shell side of MizarNet: dial URLs, identities and the WebSocket adapter. */
class MizarNetTransportTest {

    private val identity = MizarNetIdentity.fromSeed(ByteArray(32) { (it + 1).toByte() })

    private class FakeStream : MizarNetStream {
        val sent = mutableListOf<ByteArray>()
        val incoming = Channel<ByteArray?>(Channel.UNLIMITED)
        var closed = false

        override suspend fun send(data: ByteArray) {
            sent += data
        }

        override suspend fun receive(): ByteArray? = incoming.receive()

        override suspend fun close() {
            closed = true
            incoming.close()
        }
    }

    private inner class FakeEngine : MizarNetEngine {
        override val identity = this@MizarNetTransportTest.identity
        val streams = Channel<MizarNetStream>(Channel.UNLIMITED)
        val accepted = Channel<MizarNetStream>(Channel.UNLIMITED)
        val stream = FakeStream()
        var started = false
        var shutDown = false
        var dialed: MizarNetTicket? = null
        var candidates: List<CandidateInfo> = emptyList()

        override suspend fun start() {
            started = true
        }

        override suspend fun shutdown() {
            shutDown = true
        }

        override suspend fun dial(ticket: MizarNetTicket, timeoutMillis: Long): MizarNetStream {
            dialed = ticket
            return stream
        }

        override fun incomingStreams(): Channel<MizarNetStream> = accepted
        override fun localCandidates(): List<CandidateInfo> = candidates
        override fun offerCandidates(candidates: List<CandidateInfo>) {
            this.candidates = candidates
        }
        override fun networkChanged() = Unit
        override fun health(): PunchHealthInfo = PunchHealthInfo.Unknown
        override fun noteIntent(intent: PunchIntentInfo) = Unit
    }

    @Test
    fun `dial URL carries the ticket and rejects other schemes`() {
        val ticket = MizarNetTicket(
            endpointId = "JmM5_sOYm8d-797r7zGoGszcvCTjo5xly2rgwYdVDxo",
            relays = listOf("https://relay.example/r/ROOM"),
            direct = listOf("10.0.0.2:19390"),
        )
        val url = MizarNetDialUrl.make(ticket)
        assertTrue(url.startsWith("mizar-net://dial?t="), url)
        assertEquals(ticket, MizarNetDialUrl.ticket(url))
        assertNull(MizarNetDialUrl.ticket("wss://host/mizar/v1/ws"))
        assertNull(MizarNetDialUrl.ticket("mizar-net://dial?t=not-a-ticket"))
    }

    @Test
    fun `normal WebSocket transport refuses a mizar-net ticket`() = runBlocking {
        val failure = assertFailsWith<me.shirazu.mizar.kit.MizarError> {
            OkHttpWebSocketTransport().connect("mizar-net://dial?t=abc")
        }
        assertEquals("BAD_AUTHORITY", failure.code)
    }

    @Test
    fun `p2p transport starts the engine sends JSON and binary frames`() = runBlocking {
        val engine = FakeEngine()
        val transport = P2PWebSocketTransport({ engine })
        val ticket = MizarNetTicket(endpointId = identity.endpointId, direct = listOf("127.0.0.1:1"))
        transport.connect(MizarNetDialUrl.make(ticket))

        assertTrue(engine.started)
        assertEquals(ticket, engine.dialed)
        transport.send("""{"type":"hello"}""")
        assertContentEquals("""{"type":"hello"}""".toByteArray(), engine.stream.sent.single())

        engine.stream.incoming.send("""{"type":"welcome","v":1}""".toByteArray())
        val text = assertIs<Incoming.Text>(assertNotNull(transport.receiveMessage()))
        assertEquals("""{"type":"welcome","v":1}""", text.text)

        engine.stream.incoming.send(byteArrayOf(0x53, 1, 2))
        val binary = assertIs<Incoming.Binary>(assertNotNull(transport.receiveMessage()))
        assertContentEquals(byteArrayOf(0x53, 1, 2), binary.bytes)

        transport.close()
        assertTrue(engine.shutDown)
        assertTrue(engine.stream.closed)
    }

    @Test
    fun `identity is deterministic and verifies its own signatures`() {
        val again = MizarNetIdentity.fromSeed(ByteArray(32) { (it + 1).toByte() })
        assertEquals(identity.endpointId, again.endpointId)
        assertContentEquals(identity.publicKey, again.publicKey)
        val message = "mizar-net".toByteArray()
        val signature = identity.sign(message)
        assertTrue(MizarNetIdentity.verify(signature, message, identity.endpointId))
        assertTrue(!MizarNetIdentity.verify(signature, "other".toByteArray(), identity.endpointId))

        val deviceA = MizarNetIdentity.device("mza_device_token")
        val deviceB = MizarNetIdentity.device("mza_device_token")
        assertEquals(deviceA.endpointId, deviceB.endpointId)
        assertTrue(deviceA.endpointId != identity.endpointId)
    }
}
