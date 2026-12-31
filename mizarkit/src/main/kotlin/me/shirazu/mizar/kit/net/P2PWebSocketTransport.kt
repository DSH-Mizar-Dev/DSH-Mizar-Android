package me.shirazu.mizar.kit.net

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
                for (incoming in created.incomingStreams()) {
                    // A dialer uses the stream it opened; an accepted stream is
                    // kept alive until close so the peer's close is observed.
                    if (closed) incoming.close()
                }
            }
            stream = created.dial(ticket)
        } catch (error: Throwable) {
            runCatching { created.shutdown() }
            engine = null
            throw error
        }
    }

    override suspend fun send(text: String) {
        val active = stream ?: throw MizarError("SOCKET_CLOSED", "the socket is not open", retryable = true)
        try {
            active.send(text.toByteArray(Charsets.UTF_8))
        } catch (error: Throwable) {
            throw MizarError("SOCKET_CLOSED", "the socket is not open", retryable = true)
        }
    }

    override suspend fun receiveMessage(): Incoming? {
        val active = stream ?: return null
        val bytes = runCatching { active.receive() }.getOrNull() ?: return null
        val text = runCatching { bytes.toString(Charsets.UTF_8) }.getOrNull()
        val first = text?.firstOrNull { !it.isWhitespace() }
        return if (first == '{') {
            Incoming.Text(text!!)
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
        runCatching { signalingSession?.close() }
        signalingSession = null
        runCatching { engine?.shutdown() }
        engine = null
        incomingScope?.cancel()
        incomingScope = null
    }
}
