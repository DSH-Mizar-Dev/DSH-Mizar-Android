package me.shirazu.mizar.kit.core

import uniffi.mizar_ffi.CoreHandle
import uniffi.mizar_ffi.FfiException

/**
 * A refused or failed Mizar-Core call, with a stable kind for callers that
 * branch on the failure instead of parsing a message.
 */
class MizarCoreException(
    val ffi: FfiException,
    val kind: String,
) : Exception(ffi.message ?: ffi.toString(), ffi)

/**
 * The process-wide Mizar-Core handle.
 *
 * One [CoreHandle] owns the protocol state machine, narrative reducer, stores
 * and MizarNet primitives. Kotlin shells hold models and platform I/O; the rules
 * live in Core and are reached through this bridge.
 *
 * FFI is synchronous and cheap for pure helpers, but it still crosses the JNA
 * boundary: never call it from a Compose draw, layout, scroll or animation
 * frame. Callers project into immutable shell snapshots outside those frames.
 */
object MizarCore {

    @Volatile
    private var installed: CoreHandle? = null

    /** The shared handle, created lazily on first use. */
    val handle: CoreHandle
        get() = installed ?: synchronized(this) {
            installed ?: CoreHandle().also { installed = it }
        }

    /** Replace the shared handle (tests, or a fresh core after sign-out). */
    fun install(replacement: CoreHandle) {
        val previous = synchronized(this) {
            val old = installed
            installed = replacement
            old
        }
        if (previous != null && previous !== replacement) {
            previous.close()
        }
    }

    /** Start from an empty core and return it. */
    fun reset(): CoreHandle {
        val fresh = CoreHandle()
        install(fresh)
        return fresh
    }

    /** Release the installed handle, if any, and leave the bridge empty. */
    fun close() {
        val previous = synchronized(this) {
            val old = installed
            installed = null
            old
        }
        previous?.close()
    }

    /**
     * Run one Core call, mapping a UniFFI [FfiException] into
     * [MizarCoreException] so callers do not depend on generated types.
     */
    fun <T> ffi(block: CoreHandle.() -> T): T =
        try {
            handle.block()
        } catch (error: FfiException) {
            throw MizarCoreException(error, kindOf(error))
        }

    /** Alias of [ffi] for callers that read the bridge as a call into Core. */
    fun <T> call(block: CoreHandle.() -> T): T = ffi(block)

    /** Run one Core call that may refuse; `null` instead of throwing. */
    fun <T> ffiOrNull(block: CoreHandle.() -> T): T? =
        try {
            ffi(block)
        } catch (_: MizarCoreException) {
            null
        }

    /** Stable wire name for a generated FFI error. */
    fun kindOf(error: FfiException): String = when (error) {
        is FfiException.EmptyText -> "emptyText"
        is FfiException.NotOpen -> "notOpen"
        is FfiException.BadPayload -> "badPayload"
        is FfiException.StashMalformedEnvelope -> "stashMalformedEnvelope"
        is FfiException.StashUnsupportedVersion -> "stashUnsupportedVersion"
        is FfiException.StashAuthenticationFailed -> "stashAuthenticationFailed"
        else -> "ffiError"
    }
}

/** Shorthand for the shared handle. */
fun coreHandle(): CoreHandle = MizarCore.handle
