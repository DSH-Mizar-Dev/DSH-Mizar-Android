package me.shirazu.mizar.kit.core

import uniffi.mizar_ffi.CallState
import uniffi.mizar_ffi.Command
import uniffi.mizar_ffi.CoreHandle
import uniffi.mizar_ffi.EventPull
import uniffi.mizar_ffi.FfiException
import uniffi.mizar_ffi.HeaderPair
import uniffi.mizar_ffi.SessionMessagesQuery
import uniffi.mizar_ffi.ShellEvent
import uniffi.mizar_ffi.SnapshotDomain

/**
 * Thin Kotlin facade over `CoreHandle`'s link pump.
 *
 * `Mizar-Core` owns the handshake, correlation, session state, events and the
 * mailbox; the shell's transport only performs what the core asks (`Dial`,
 * `Outbound`, `Hangup`) and feeds inbound frames back (`SocketText`,
 * `SocketBinary`, `SocketClosed`). This facade keeps call sites free of
 * generated UniFFI construction details and is the seam a transport-only
 * `MizarConnection` drives.
 */
class MizarCoreLink(
    private val handle: CoreHandle = MizarCore.handle,
) {
    val handleId: CoreHandle get() = handle

    fun dispatch(vararg commands: Command) {
        for (command in commands) {
            try {
                handle.dispatch(command)
            } catch (error: FfiException) {
                throw MizarCoreException(error, MizarCore.kindOf(error))
            }
        }
    }

    fun poll(nowMillis: Long): List<ShellEvent> = handle.poll(nowMillis.toULong())

    fun connect(
        authority: String = "",
        baseUrl: String = "",
        token: String,
        appVersion: String = "",
        deviceModel: String = "",
        engine: String = "",
        accountId: String = "",
        locale: String = "",
        handshakeTimeoutMillis: Long = 0L,
        headers: List<HeaderPair> = emptyList(),
        endpointId: String = "",
    ) = dispatch(
        Command.Connect(
            authority = authority,
            baseUrl = baseUrl,
            token = token,
            appVersion = appVersion,
            deviceModel = deviceModel,
            engine = engine,
            accountId = accountId,
            locale = locale,
            handshakeTimeoutMs = handshakeTimeoutMillis.coerceAtLeast(0L).toULong(),
            headers = headers,
            endpointId = endpointId,
        ),
    )

    fun deliverText(text: String) = dispatch(Command.SocketText(text))

    fun deliverBinary(bytes: ByteArray) = dispatch(Command.SocketBinary(bytes))

    fun deliverClosed(reason: String = "") = dispatch(Command.SocketClosed(reason))

    fun publishSnapshot(domain: SnapshotDomain, revision: Long) = dispatch(
        Command.PublishSnapshot(domain = domain, revision = revision.coerceAtLeast(0L).toULong()),
    )

    fun send(sessionId: String, text: String) = dispatch(Command.Send(sessionId, text))

    fun cancel(sessionId: String) = dispatch(Command.Stop(sessionId))

    fun archive(sessionId: String) = dispatch(Command.Archive(sessionId))

    fun answerApproval(id: String, allow: Boolean) = dispatch(Command.Approval(id, allow))

    fun answerQuestion(id: String, answer: String) = dispatch(Command.Question(id, answer))

    fun switchEngine(engineId: String) = dispatch(Command.SwitchEngine(engineId))

    fun clearCache() = dispatch(Command.ClearCache)

    fun beginCall(method: String, payloadJson: String = ""): String = try {
        handle.beginCall(method, payloadJson)
    } catch (error: FfiException) {
        throw MizarCoreException(error, MizarCore.kindOf(error))
    }

    fun takeCall(id: String): CallState = handle.takeCall(id)

    fun welcomeJson(): String = handle.welcomeJson()

    fun close() = handle.closeLink()

    fun closeReason(): String = handle.closeReason()

    fun openEvents(): Long = handle.openEvents().toLong()

    fun takeEvent(id: Long): EventPull = handle.takeEvent(id.toULong())

    fun sessionStateCode(sessionId: String): Int = handle.sessionStateCode(sessionId).toInt()

    fun streamedText(sessionId: String): String = handle.streamedText(sessionId)

    fun stateIsStale(sessionId: String, nowMillis: Long): Boolean =
        handle.stateIsStale(sessionId, nowMillis.toULong())

    fun drainStateFrames(sessionId: String): List<ByteArray> = handle.drainStateFrames(sessionId)

    fun sessionMessagesJson(query: SessionMessagesQuery): String =
        handle.sessionMessagesJson(query)
}
