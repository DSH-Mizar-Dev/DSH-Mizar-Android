package me.shirazu.mizar.kit.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.MizarCoreException
import uniffi.mizar_ffi.CandidateInfo
import uniffi.mizar_ffi.DialOutcomeInfo
import uniffi.mizar_ffi.FfiException
import uniffi.mizar_ffi.HostPortInfo
import uniffi.mizar_ffi.PunchEngineCore
import uniffi.mizar_ffi.PunchHealthInfo
import uniffi.mizar_ffi.PunchIntentInfo
import uniffi.mizar_ffi.PunchPolicyInfo
import java.net.InetAddress
import java.net.NetworkInterface
import java.security.SecureRandom

/** One reliable byte stream carried by a punched MizarNet session. */
interface MizarNetStream {
    suspend fun send(data: ByteArray)
    suspend fun receive(): ByteArray?
    suspend fun close()
}

/** The engine surface a [P2PWebSocketTransport] drives. */
interface MizarNetEngine {
    val identity: MizarNetIdentity

    suspend fun start()
    suspend fun shutdown()

    suspend fun dial(ticket: MizarNetTicket, timeoutMillis: Long = 3_000L): MizarNetStream

    /** Streams the peer opened towards this endpoint. */
    fun incomingStreams(): Channel<MizarNetStream>

    fun localCandidates(): List<CandidateInfo>
    fun offerCandidates(candidates: List<CandidateInfo>)
    fun networkChanged()
    fun health(): PunchHealthInfo
    fun noteIntent(intent: PunchIntentInfo)
}

/** The path policy numbers sent to the kernel. */
object MizarNetPathPolicy {
    fun standard(): PunchPolicyInfo = PunchPolicyInfo(
        punchRounds = 8u,
        punchIntervalMs = 120uL,
        streamChunkBytes = 1024u,
        keepaliveMs = 22_000uL,
        stunBudgetMs = 700uL,
        acceptorPunchWindowMs = 4_000uL,
        punchAnswerGraceMs = 150uL,
        candidateGraceMs = 1_000uL,
    )
}

/**
 * UDP-backed MizarNet engine.
 *
 * Candidate gathering, STUN, hello signing/verification, punching, simultaneous
 * open, session reliability and health all run in `PunchEngineCore`. This class
 * only binds one UDP socket, receives datagrams, drains outbound datagrams and
 * pumps the kernel every 10 ms.
 */
class MizarNetUdpEngine(
    override val identity: MizarNetIdentity,
    private val policy: PunchPolicyInfo = MizarNetPathPolicy.standard(),
    private val stunServers: List<String> = listOf("dshmizar.shirazu-nagisa.com:3478"),
    private val bindHost: String = "0.0.0.0",
) : MizarNetEngine {

    private var core: PunchEngineCore = identity.makeEngine(policy)
    private var coreClosed = false
    private var scope: CoroutineScope? = null
    private val random = SecureRandom()
    private val incoming = Channel<MizarNetStream>(Channel.UNLIMITED)
    private val known = java.util.concurrent.ConcurrentHashMap.newKeySet<ULong>()
    private val closedStreams = java.util.concurrent.ConcurrentHashMap.newKeySet<ULong>()
    private val queues = java.util.concurrent.ConcurrentHashMap<ULong, ArrayDeque<ByteArray>>()
    private val waiters = java.util.concurrent.ConcurrentHashMap<ULong, ArrayDeque<CompletableDeferred<ByteArray?>>>()

    @Volatile
    private var started = false

    @Volatile
    private var socket: MizarNetUdpSocket? = null

    private val dialLock = Any()
    private var dialDeferred: CompletableDeferred<ULong>? = null
    private val dialMutex = Mutex()
    private val clockOrigin = System.nanoTime()

    private fun <T> coreCall(block: PunchEngineCore.() -> T): T = try {
        core.block()
    } catch (error: FfiException) {
        throw MizarCoreException(error, MizarCore.kindOf(error))
    }

    private fun nowMs(): ULong = ((System.nanoTime() - clockOrigin) / 1_000_000L).toULong()

    override suspend fun start() {
        if (started) return
        if (coreClosed) {
            core = identity.makeEngine(policy)
            coreClosed = false
        }
        val udp = MizarNetUdpSocket(bindHost, 0)
        socket = udp
        started = true
        val activeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = activeScope
        try {
            core.setLocalAddress(udp.localHost, udp.localPort.toUShort())
            val resolved = resolveStunServers(stunServers)
            core.setStunServers(resolved)
            pushRandomStunTransactions(resolved.size)
            val hosts = hostAddresses()
            coreCall { start(nowMs(), hosts) }
            activeScope.launch {
                udp.receiveLoop(this) { datagram ->
                    try {
                        core.pushInbound(nowMs(), datagram.host, datagram.port.toUShort(), datagram.bytes)
                        drainOutbound()
                        deliverSessionOutput()
                    } catch (_: Throwable) {
                        // Socket I/O failures end through shutdown/receive; do not
                        // crash the receive coroutine silently on a closed core.
                    }
                }
            }
            activeScope.launch {
                while (isActive && started) {
                    delay(10)
                    pump()
                }
            }
            if (resolved.isNotEmpty()) {
                val deadline = System.currentTimeMillis() + policy.stunBudgetMs.toLong() + 200L
                while (started && core.gathering(nowMs()) && System.currentTimeMillis() < deadline) {
                    delay(5)
                }
            }
        } catch (error: Throwable) {
            started = false
            scope = null
            activeScope.cancel()
            udp.close()
            socket = null
            runCatching { core.shutdown() }
            throw error
        }
    }

    override suspend fun shutdown() {
        if (!started) {
            if (!coreClosed) {
                runCatching { core.shutdown() }
                runCatching { core.close() }
                coreClosed = true
            }
            return
        }
        started = false
        val activeScope = scope
        scope = null
        activeScope?.cancel()
        synchronized(dialLock) {
            dialDeferred?.completeExceptionally(CancellationException("the MizarNet engine shut down"))
            dialDeferred = null
        }
        for (id in known) finishStream(id)
        known.clear()
        closedStreams.clear()
        queues.clear()
        waiters.clear()
        core.shutdown()
        drainOutbound()
        socket?.close()
        socket = null
        core.close()
        coreClosed = true
    }

    override suspend fun dial(ticket: MizarNetTicket, timeoutMillis: Long): MizarNetStream {
        check(started) { "the MizarNet engine is not started" }
        return dialMutex.withLock {
            pushRandomEntropy()
            val hints = ticket.direct.mapNotNull(::parseHostPort)
            val existing = coreCall {
                beginDial(
                    nowMs(),
                    ticket.endpointId,
                    hints,
                    timeoutMillis.coerceAtLeast(1L).toULong(),
                )
            }
            if (existing != null) return@withLock registerStream(existing)
            val deferred = CompletableDeferred<ULong>()
            synchronized(dialLock) {
                check(dialDeferred == null) { "another MizarNet dial is already in progress" }
                dialDeferred = deferred
            }
            val outcome = try {
                withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L) + 500L) { deferred.await() }
            } finally {
                synchronized(dialLock) {
                    if (dialDeferred === deferred) dialDeferred = null
                }
            }
            if (outcome == null) {
                throw IllegalStateException("the MizarNet dial timed out")
            }
            registerStream(outcome)
        }
    }

    override fun incomingStreams(): Channel<MizarNetStream> = incoming

    override fun localCandidates(): List<CandidateInfo> = core.localCandidates()

    override fun offerCandidates(candidates: List<CandidateInfo>) {
        pushRandomEntropy()
        core.offerCandidates(nowMs(), candidates)
    }

    override fun networkChanged() {
        if (!started) return
        pushRandomStunTransactions(resolveStunServers(stunServers).size)
        core.networkChanged(nowMs(), hostAddresses())
    }

    override fun health(): PunchHealthInfo = core.health()

    override fun noteIntent(intent: PunchIntentInfo) = core.noteIntent(intent)

    private fun pump() {
        if (!started) return
        core.poll(nowMs())
        drainOutbound()
        while (true) {
            val outcome = core.takeOutcome() ?: break
            val deferred = synchronized(dialLock) { dialDeferred }
            when (outcome) {
                is DialOutcomeInfo.Connected -> deferred?.complete(outcome.connectionId)
                is DialOutcomeInfo.Failed -> deferred?.completeExceptionally(
                    IllegalStateException(outcome.message),
                )
            }
        }
        while (true) {
            val connectionId = core.takeIncoming() ?: break
            known.add(connectionId)
            closedStreams.remove(connectionId)
            incoming.trySend(engineStream(connectionId))
        }
        deliverSessionOutput()
    }

    private fun drainOutbound() {
        val udp = socket ?: return
        for (datagram in core.drainOutbound()) {
            udp.send(datagram.ip, datagram.port.toInt(), datagram.bytes)
        }
    }

    private fun deliverSessionOutput() {
        for (connectionId in known.toList()) {
            while (true) {
                val data = core.popMessage(connectionId) ?: break
                deliver(data, connectionId)
            }
            if (connectionId !in closedStreams && core.sessionIsClosed(connectionId)) {
                finishStream(connectionId)
            }
        }
    }

    private fun registerStream(connectionId: ULong): MizarNetStream {
        known.add(connectionId)
        closedStreams.remove(connectionId)
        return engineStream(connectionId)
    }

    private fun engineStream(connectionId: ULong): MizarNetStream = object : MizarNetStream {
        override suspend fun send(data: ByteArray) {
            if (connectionId in closedStreams) throw IllegalStateException("the MizarNet stream is closed")
            try {
                core.send(connectionId, data, nowMs())
            } catch (error: FfiException) {
                finishStream(connectionId)
                throw MizarCoreException(error, MizarCore.kindOf(error))
            }
            drainOutbound()
        }

        override suspend fun receive(): ByteArray? {
            synchronized(this@MizarNetUdpEngine) {
                val queue = queues[connectionId]
                if (queue != null && queue.isNotEmpty()) return queue.removeFirst()
            }
            if (connectionId in closedStreams) return null
            if (connectionId in known && core.sessionIsClosed(connectionId)) {
                finishStream(connectionId)
                return null
            }
            val waiter = CompletableDeferred<ByteArray?>()
            synchronized(this@MizarNetUdpEngine) {
                val queue = queues[connectionId]
                if (queue != null && queue.isNotEmpty()) return queue.removeFirst()
                waiters.getOrPut(connectionId) { ArrayDeque() }.addLast(waiter)
            }
            return waiter.await()
        }

        override suspend fun close() {
            if (connectionId in closedStreams) return
            if (connectionId in known && !core.sessionIsClosed(connectionId)) {
                core.closeSession(connectionId)
                drainOutbound()
            }
            finishStream(connectionId)
        }
    }

    private fun deliver(data: ByteArray, connectionId: ULong) {
        synchronized(this) {
            val queue = waiters[connectionId]
            if (queue != null && queue.isNotEmpty()) {
                queue.removeFirst().complete(data)
                return
            }
            queues.getOrPut(connectionId) { ArrayDeque() }.addLast(data)
        }
    }

    private fun finishStream(connectionId: ULong) {
        if (!closedStreams.add(connectionId)) return
        known.remove(connectionId)
        synchronized(this) {
            waiters.remove(connectionId)?.forEach { it.complete(null) }
            queues.remove(connectionId)
        }
    }

    private fun pushRandomEntropy() {
        val id = ByteArray(8).also(random::nextBytes)
        var value = 0uL
        for (byte in id) value = (value shl 8) or (byte.toInt() and 0xff).toULong()
        core.pushConnectionId(value)
        val secret = ByteArray(32).also(random::nextBytes)
        coreCall { pushEphemeralSecret(secret) }
    }

    private fun pushRandomStunTransactions(count: Int) {
        repeat(count) {
            val id = ByteArray(12).also(random::nextBytes)
            coreCall { pushStunTransaction(id) }
        }
    }

    private fun resolveStunServers(servers: List<String>): List<HostPortInfo> =
        servers.mapNotNull { text ->
            val hostPort = parseHostPort(text) ?: return@mapNotNull null
            val address = runCatching { InetAddress.getByName(hostPort.ip) }.getOrNull()
                ?: return@mapNotNull null
            HostPortInfo(address.hostAddress ?: hostPort.ip, hostPort.port)
        }

    private fun parseHostPort(text: String): HostPortInfo? {
        val trimmed = text.trim()
        val index = trimmed.lastIndexOf(':')
        if (index <= 0 || index == trimmed.lastIndex) return null
        val port = trimmed.substring(index + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val host = trimmed.substring(0, index).trim('[', ']')
        if (host.isEmpty()) return null
        return HostPortInfo(host, port.toUShort())
    }

    private fun hostAddresses(): List<String> = runCatching {
        java.util.Collections.list(NetworkInterface.getNetworkInterfaces())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { java.util.Collections.list(it.inetAddresses) }
            .filter { !it.isLoopbackAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    }.getOrDefault(emptyList())
}
