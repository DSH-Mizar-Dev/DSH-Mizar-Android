package me.shirazu.mizar.kit.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import uniffi.mizar_ffi.CoreHandle
import uniffi.mizar_ffi.FfiException

/**
 * Run one Mizar-Core call with an explicit handle parameter.
 *
 * The bridge's generated `CoreHandle` methods take a receiver through
 * [MizarCore.ffi]; this helper keeps adapters that pass the handle by name
 * concise while mapping [FfiException] through the same stable exception type.
 */
fun <T> withCore(block: (CoreHandle) -> T): T = try {
    block(MizarCore.handle)
} catch (error: FfiException) {
    throw MizarCoreException(error, MizarCore.kindOf(error))
}

/** A floating-point JSON member, or `null` when absent or another type. */
fun JsonObject.coreDouble(key: String): Double? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value.isString) return null
    return value.content.toDoubleOrNull()
}
