package me.shirazu.mizar.kit.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException

/** One UDP datagram, with the address it came from or is going to. */
data class MizarNetDatagram(
    val host: String,
    val port: Int,
    val bytes: ByteArray,
)

/**
 * The UDP socket the punch engine moves bytes through.
 *
 * Pure socket I/O: binding, sending datagrams and a receive loop that hands each
 * datagram to the core-driven engine. The packet/protocol logic stays in
 * `Mizar-Core`.
 */
class MizarNetUdpSocket(
    private val bindHost: String = "0.0.0.0",
    bindPort: Int = 0,
) : AutoCloseable {
    private val socket = DatagramSocket(null).apply {
        reuseAddress = true
        bind(InetSocketAddress(bindHost, bindPort))
    }

    val localHost: String get() = socket.localAddress?.hostAddress ?: bindHost
    val localPort: Int get() = socket.localPort

    @Volatile
    private var closed = false

    fun send(host: String, port: Int, bytes: ByteArray) {
        if (closed) return
        runCatching {
            socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(host), port))
        }
    }

    fun send(datagram: MizarNetDatagram) = send(datagram.host, datagram.port, datagram.bytes)

    /**
     * Receive datagrams until [close] or cancellation. A socket that is closed
     * while blocking ends the loop cleanly rather than throwing.
     */
    fun receiveLoop(
        scope: CoroutineScope,
        onDatagram: (MizarNetDatagram) -> Unit,
    ): Job = scope.launch(Dispatchers.IO) {
        val buffer = ByteArray(65_535)
        while (isActive && !closed) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketException) {
                break
            }
            if (closed) break
            val copy = buffer.copyOfRange(0, packet.length)
            val address = packet.address
            onDatagram(
                MizarNetDatagram(
                    host = address?.hostAddress ?: "",
                    port = packet.port,
                    bytes = copy,
                ),
            )
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { socket.close() }
    }
}
