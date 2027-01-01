package me.shirazu.mizar.kit.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.shirazu.mizar.kit.Incoming
import me.shirazu.mizar.kit.MizarError
import me.shirazu.mizar.kit.WebSocketTransport
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** The `mizar-net://dial?t=<ticket>` URL form. */
object MizarNetDialUrl {
    const val SCHEME: String = "mizar-net"
    const val HOST: String = "dial"

    fun make(ticket: MizarNetTicket): String {
        val encoded = URLEncoder.encode(ticket.encode(), "UTF-8").replace("+", "%20")
        return "$SCHEME://$HOST?t=$encoded"
    }

    fun ticket(url: String): MizarNetTicket? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals(SCHEME, ignoreCase = true)) return null
        val host = uri.host ?: uri.path?.trimStart('/') ?: return null
        if (!host.equals(HOST, ignoreCase = true)) return null
        val query = uri.rawQuery ?: return null
        val encoded = query.split('&')
            .mapNotNull { part ->
                val index = part.indexOf('=')
                if (index <= 0) null else part.substring(0, index) to part.substring(index + 1)
            }
            .firstOrNull { it.first == "t" }
            ?.second
            ?: return null
        val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrNull() ?: return null
        return MizarNetTicket.decode(decoded)
    }
}

/**
 * Optional candidate/signaling exchange hooked into a dial.
 *
 * The transport starts the engine and opens the exchange before dialing; an
 * implementation sends/receives [MizarNetSignal] messages over its WebSocket.
 */
fun interface MizarNetSignaling {
    suspend fun exchange(ticket: MizarNetTicket, engine: MizarNetEngine): AutoCloseable?
}

/**
 * One punched MizarNet session wearing [WebSocketTransport].
 *
 * The normal WebSocket transport refuses `mizar-net:` URLs; this one accepts
 * only `mizar-net://dial?t=...`, drives the engine and carries the same JSON
 * and binary frames the host speaks over WebSocket.
 */
class P2PWebSocketTransport(
    private val makeEngine: () -> MizarNetEngine,
    private val signaling: MizarNetSignaling? = null,
) : WebSocketTransport {

    private var engine: MizarNetEngine? = null
    private var stream: MizarNetStream? = null
    private var signalingSession: AutoCloseable? = null
    private var incomingScope: CoroutineScope? = null
    private val acceptedStreams = ConcurrentHashMap.newKeySet<MizarNetStream>()

    @Volatile
    private var closed = false

    override suspend fun connect(url: String, headers: Map<String, String>) {
        if (closed) {
            throw MizarError("SOCKET_CLOSED", "the transport is already closed", retryable = true)
        }
        val ticket = MizarNetDialUrl.ticket(url)
            ?: throw MizarError("BAD_AUTHORITY", "the URL is not a MizarNet dial ticket")
        val created = makeEngine()
        engine = created
        try {
            created.start()
            signaling?.let { exchange ->
                signalingSession = exchange.exchange(ticket, created)
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            incomingScope = scope
            scope.launch {
                try {
                    for (incoming in created.incomingStreams()) {
                        if (closed) {
                            runCatching { incoming.close() }
                        } else {
                            acceptedStreams.add(incoming)
                            if (closed && acceptedStreams.remove(incoming)) {
                                runCatching { incoming.close() }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // The engine owns the channel; a closed channel ends the
                    // accept loop. Any real socket error is observed by dial or
                    // receive() on the stream this transport carries.
                }
            }
            stream = created.dial(ticket)
        } catch (error: Throwable) {
            cleanupFailedConnect(created)
            throw error
        }
    }

    private suspend fun cleanupFailedConnect(created: MizarNetEngine) {
        stream?.let { active -> runCatching { active.close() } }
        stream = null
        incomingScope?.cancel()
        incomingScope = null
        closeAcceptedStreams()
        signalingSession?.let { session -> runCatching { session.close() } }
        signalingSession = null
        drainAccepted(created)
        runCatching { created.shutdown() }
        engine = null
    }

    private suspend fun drainAccepted(source: MizarNetEngine) {
        val channel = source.incomingStreams()
        while (true) {
            val incoming = channel.tryReceive().getOrNull() ?: break
            runCatching { incoming.close() }
        }
    }

    private suspend fun closeAcceptedStreams() {
        val accepted = acceptedStreams.toList()
        acceptedStreams.clear()
        accepted.forEach { stream -> runCatching { stream.close() } }
    }

    override suspend fun send(text: String) {
        val active = stream ?: throw MizarError("SOCKET_CLOSED", "the socket is not open", retryable = true)
        active.send(text.toByteArray(Charsets.UTF_8))
    }

    override suspend fun receiveMessage(): Incoming? {
        val active = stream ?: return null
        val bytes = active.receive() ?: return null
        val text = bytes.toString(Charsets.UTF_8)
        val first = text.firstOrNull { !it.isWhitespace() }
        return if (first == '{') {
            Incoming.Text(text)
        } else {
            Incoming.Binary(bytes)
        }
    }

    override suspend fun receive(): String? {
        while (true) {
            when (val message = receiveMessage()) {
                null -> return null
                is Incoming.Text -> return message.text
                is Incoming.Binary -> continue
            }
        }
    }

    override suspend fun close() {
        if (closed) return
        closed = true
        runCatching { stream?.close() }
        stream = null
        closeAcceptedStreams()
        engine?.let { active -> drainAccepted(active) }
        runCatching { signalingSession?.close() }
        signalingSession = null
        runCatching { engine?.shutdown() }
        engine = null
        incomingScope?.cancel()
        incomingScope = null
    }
}
