package me.shirazu.mizar.kit.net

import me.shirazu.mizar.kit.core.withCore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.long
import me.shirazu.mizar.kit.WIRE_JSON
import me.shirazu.mizar.kit.core.MizarCore
import uniffi.mizar_ffi.CandidateInfo
import uniffi.mizar_ffi.CandidateKindInfo
import uniffi.mizar_ffi.SignalMessageInfo
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MizarNet wire codecs against the shared Rust fixture (`p2p-wire.json`).
 *
 * The same fixture drives Mizar-Core's Rust tests; these cases prove the
 * Android UniFFI binding produces and accepts the exact same bytes.
 */
class MizarNetCodecTest {

    private val fixture: JsonObject by lazy {
        val text = javaClass.classLoader.getResourceAsStream("p2p-wire.json")!!
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        WIRE_JSON.parseToJsonElement(text).jsonObject
    }

    private fun String.hex(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun JsonObject.text(key: String): String = (getValue(key) as JsonPrimitive).content

    @Test
    fun `identity derivation signing and verification match the fixture`() {
        val identityFixture = fixture.getValue("identity").jsonObject
        val secret = identityFixture.text("secretHex").hex()
        val identity = MizarNetIdentity.derived(secret, MizarNetIdentity.Purpose.HOST)
        assertEquals(identityFixture.text("endpointId"), identity.endpointId)
        assertEquals(identityFixture.text("shortId"), identity.shortId)

        val message = identityFixture.text("messageHex").hex()
        val signature = identityFixture.text("signatureHex").hex()
        assertTrue(MizarNetIdentity.verify(signature, message, identity.endpointId))
        assertTrue(identity.sign(message).isNotEmpty())
    }

    @Test
    fun `x25519 session salt keys and sealed data match the fixture`() {
        val agreement = fixture.getValue("agreement").jsonObject
        val secret = agreement.text("localSecretHex").hex()
        val remotePublic = agreement.text("remotePublicKeyHex").hex()
        withCore { core ->
            assertEquals(
                agreement.text("localPublicKeyHex"),
                core.mizarNetX25519Public(secret).hex(),
            )
            assertEquals(
                agreement.text("sharedSecretHex"),
                core.mizarNetX25519Shared(secret, remotePublic).hex(),
            )
        }
        val session = fixture.getValue("session").jsonObject
        withCore { core ->
            assertEquals(
                session.text("saltHex"),
                core.mizarNetSessionSalt(
                    session.text("localEndpointId"),
                    session.text("remoteEndpointId"),
                ).hex(),
            )
            val keys = core.mizarNetSessionKeys(
                session.text("sharedSecretHex").hex(),
                session.text("saltHex").hex(),
                localIsDialer = true,
            )
            assertEquals(session.text("dialerToAcceptorKeyHex"), keys.seal.hex())
            assertEquals(session.text("acceptorToDialerKeyHex"), keys.open.hex())
        }
        val data = fixture.getValue("data").jsonObject
        val key = session.text("dialerToAcceptorKeyHex").hex()
        withCore { core ->
            val sealed = core.mizarNetSealData(
                key = key,
                packetNumber = data.text("packetNumber").toUInt(),
                authenticatedData = data.text("authenticatedDataHex").hex(),
                plaintext = data.text("plaintextHex").hex(),
            )
            assertEquals(data.text("sealedHex"), sealed.hex())
            val opened = core.mizarNetOpenData(
                key = key,
                packetNumber = data.text("packetNumber").toUInt(),
                authenticatedData = data.text("authenticatedDataHex").hex(),
                sealed = sealed,
            )
            assertNotNull(opened)
            assertContentEquals(data.text("plaintextHex").hex(), opened)
        }
    }

    @Test
    fun `punch packet codecs reproduce fixture frames`() {
        val hello = fixture.getValue("clientHello").jsonObject
        val connectionId = hello.text("connectionId").toULong()
        val handshake = MizarNetPunchPacket.handshakeMessage(
            kind = MizarNetPunchPacket.CLIENT_HELLO,
            connectionId = connectionId,
            ephemeralPublicKey = hello.text("ephemeralPublicKeyHex").hex(),
            endpointId = hello.text("endpointId"),
        )
        assertEquals(hello.text("handshakeMessageHex"), handshake?.hex())

        val packet = hello.text("packetHex").hex()
        val parsed = assertNotNull(MizarNetPunchPacket.parseHello(packet))
        assertEquals(hello.text("endpointId"), parsed.handshake.endpointId)
        assertEquals(hello.text("ephemeralPublicKeyHex"), parsed.handshake.ephemeralPublicKey.hex())
        assertEquals(connectionId, parsed.header.connectionId)

        val control = fixture.getValue("control").jsonObject
        assertEquals(
            control.text("ackHex"),
            MizarNetPunchPacket.ackPacket(connectionId, listOf(3, 4, 5)).hex(),
        )
        assertEquals(control.text("keepaliveHex"), MizarNetPunchPacket.keepalive(connectionId).hex())
        assertEquals(
            control.text("closeHex"),
            MizarNetPunchPacket.closePacket(connectionId, "bye").hex(),
        )

        val data = fixture.getValue("data").jsonObject
        val dataPacket = MizarNetPunchPacket.dataPacket(
            connectionId = data.text("connectionId").toULong(),
            packetNumber = data.text("packetNumber").toInt(),
            acks = (data.getValue("acks") as JsonArray).map { it.toString().toInt() },
            messageLength = data.text("messageLength").toInt(),
            sealed = data.text("sealedHex").hex(),
        )
        assertEquals(data.text("packetHex"), dataPacket.hex())
        val parsedData = assertNotNull(MizarNetPunchPacket.parseData(dataPacket))
        assertEquals(data.text("packetNumber").toInt().toUInt(), parsedData.packetNumber)
        assertEquals(data.text("sealedHex"), parsedData.sealed.hex())
    }

    @Test
    fun `stun ticket and signaling codecs round-trip`() {
        val transaction = MizarNetStun.randomTransactionId()
        assertEquals(12, transaction.size)
        val request = MizarNetStun.bindingRequest(transaction)
        assertEquals(20, request.size)
        assertTrue(MizarNetStun.looksLikeStun(request))
        assertContentEquals(transaction, MizarNetStun.transactionId(request))
        assertNull(MizarNetStun.parseBindingResponse(request, transaction))

        val ticket = MizarNetTicket(
            endpointId = "JmM5_sOYm8d-797r7zGoGszcvCTjo5xly2rgwYdVDxo",
            relays = listOf("https://relay.example/r/ROOM"),
            direct = listOf("10.0.0.1:1234"),
        )
        val encoded = ticket.encode()
        val decoded = assertNotNull(MizarNetTicket.decode(encoded))
        assertEquals(ticket, decoded)
        assertNull(MizarNetTicket.decode("!!!!"))

        val message = SignalMessageInfo.Hello(
            endpointId = ticket.endpointId,
            candidates = listOf(
                CandidateInfo(CandidateKindInfo.HOST, "10.0.0.1", 1234u.toUShort(), 100L),
                CandidateInfo(CandidateKindInfo.RELAY, "relay.example", 443u.toUShort(), 300L),
            ),
            token = null,
        )
        val signal = MizarNetSignal.encode(message)
        val parsed = assertNotNull(MizarNetSignal.decode(signal))
        assertTrue(parsed is SignalMessageInfo.Hello)
        val sorted = MizarNetSignal.sortCandidates(
            listOf(
                CandidateInfo(CandidateKindInfo.HOST, "10.0.0.1", 1234u.toUShort(), 100L),
                CandidateInfo(CandidateKindInfo.RELAY, "relay.example", 443u.toUShort(), 300L),
            ),
        )
        assertEquals(300L, sorted.first().priority)

        val natpmp = MizarNetSignal.natpmpRequest(1234, 40000, 3600)
        assertEquals(12, natpmp.size)
        assertEquals("&lt;", MizarNetSignal.upnpEscape("<"))
        assertTrue(MizarNetSignal.upnpServiceTypes().isNotEmpty())
    }
}
