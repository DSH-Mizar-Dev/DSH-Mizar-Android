package me.shirazu.mizar.kit.net

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore
import uniffi.mizar_ffi.AcksInfo
import uniffi.mizar_ffi.CloseInfo
import uniffi.mizar_ffi.DataPacketInfo
import uniffi.mizar_ffi.PacketHeaderInfo
import uniffi.mizar_ffi.ParsedHello

/**
 * `MZP1` packet codecs for the MizarNet punch transport.
 *
 * The header, hello, data, ack, keepalive and close byte layouts live in
 * `Mizar-Core`; the shell never assembles or parses them by hand.
 */
object MizarNetPunchPacket {
    const val CLIENT_HELLO: Int = 1
    const val SERVER_HELLO: Int = 2
    const val DATA: Int = 3
    const val KEEPALIVE: Int = 4
    const val CLOSE: Int = 5
    const val ACK: Int = 6

    fun header(kind: Int, connectionId: ULong, payloadLength: Int): ByteArray? = runCatching {
        withCore { core ->
            core.mizarNetPacketHeader(kind.toUByte(), connectionId, payloadLength.toUInt())
        }
    }.getOrNull()

    fun parseHeader(data: ByteArray): PacketHeaderInfo? =
        withCore { core -> core.mizarNetParseHeader(data) }

    fun handshakeMessage(
        kind: Int,
        connectionId: ULong,
        ephemeralPublicKey: ByteArray,
        endpointId: String,
    ): ByteArray? = runCatching {
        withCore { core ->
            core.mizarNetHandshakeMessage(
                kind.toUByte(),
                connectionId,
                ephemeralPublicKey,
                endpointId,
            )
        }
    }.getOrNull()

    fun hello(
        kind: Int,
        connectionId: ULong,
        endpointId: String,
        ephemeralPublicKey: ByteArray,
        signature: ByteArray,
    ): ByteArray? = runCatching {
        withCore { core ->
            core.mizarNetHello(
                kind.toUByte(),
                connectionId,
                endpointId,
                ephemeralPublicKey,
                signature,
            )
        }
    }.getOrNull()

    fun parseHello(data: ByteArray): ParsedHello? =
        withCore { core -> core.mizarNetParseHello(data) }

    fun dataPacket(
        connectionId: ULong,
        packetNumber: Int,
        acks: List<Int>,
        messageLength: Int,
        sealed: ByteArray,
    ): ByteArray = withCore { core ->
        core.mizarNetDataPacket(
            connectionId,
            packetNumber.toUInt(),
            acks.map { it.toUInt() },
            messageLength.toUInt(),
            sealed,
        )
    }

    fun parseData(data: ByteArray): DataPacketInfo? =
        withCore { core -> core.mizarNetParseData(data) }

    fun ackPacket(connectionId: ULong, acks: List<Int>): ByteArray =
        withCore { core ->
            core.mizarNetAckPacket(connectionId, acks.map { it.toUInt() })
        }

    fun parseAcks(data: ByteArray): AcksInfo? =
        withCore { core -> core.mizarNetParseAcks(data) }

    fun keepalive(connectionId: ULong): ByteArray =
        withCore { core -> core.mizarNetKeepalive(connectionId) }

    fun closePacket(connectionId: ULong, reason: String): ByteArray =
        withCore { core -> core.mizarNetClosePacket(connectionId, reason) }

    fun parseClose(data: ByteArray): CloseInfo? =
        withCore { core -> core.mizarNetParseClose(data) }
}
