package me.shirazu.mizar.kit.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import me.shirazu.mizar.kit.PairingTarget
import me.shirazu.mizar.kit.SessionState
import me.shirazu.mizar.kit.StateFrame
import me.shirazu.mizar.kit.StateFrameError
import me.shirazu.mizar.kit.StateFrameFlags
import me.shirazu.mizar.kit.WIRE_JSON
import uniffi.mizar_ffi.DecodedStateFrame
import uniffi.mizar_ffi.FrameDecodeResult
import uniffi.mizar_ffi.PairingTargetInfo

/**
 * Adapters between the shell's Kotlin models and Mizar-Core's JSON / record
 * boundary. Core owns the rules; this file only translates shapes without
 * re-implementing a decision.
 */
object CoreJson {

    /** JSON for the shell boundary. Mirrors [WIRE_JSON], kept explicit for Core. */
    val json: Json = WIRE_JSON

    /** Decode a Core JSON string into a shell model, or `null` when malformed. */
    inline fun <reified T> decode(text: String): T? =
        try {
            json.decodeFromString<T>(text)
        } catch (_: Exception) {
            null
        }

    /** Decode a Core JSON string into a JSON element, or `null` when malformed. */
    fun element(text: String): JsonElement? =
        try {
            json.parseToJsonElement(text)
        } catch (_: Exception) {
            null
        }

    /** Encode a shell model as Core JSON. */
    inline fun <reified T> encode(value: T): String = json.encodeToString(value)

    /** JSON string member as a string, or `null`. */
    fun stringMember(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Convert one decoded Core state frame into the shell model. */
    fun stateFrame(frame: DecodedStateFrame): StateFrame = StateFrame(
        state = SessionState.fromCodeOrNull(frame.stateCode.toInt()) ?: SessionState.UNKNOWN,
        interval = frame.interval.toLong() and 0xFFFF_FFFFL,
        textSeq = frame.textSeq.toLong() and 0xFFFF_FFFFL,
        flags = StateFrameFlags.of(frame.flags.toInt() and 0xFF),
        text = frame.text,
    )

    /** Map a Core frame decode result to the shell's `Result<StateFrame>`. */
    fun stateFrameResult(result: FrameDecodeResult): Result<StateFrame> = when (result) {
        is FrameDecodeResult.Frame -> {
            val code = result.v1.stateCode.toInt()
            if (SessionState.fromCodeOrNull(code) == null) {
                Result.failure(StateFrameError.UnknownState(code))
            } else {
                Result.success(stateFrame(result.v1))
            }
        }
        is FrameDecodeResult.Failure -> Result.failure(
            stateFrameError(result.kind, result.code.toInt() and 0xFF),
        )
    }

    /** Map Core's stable failure kind to the shell's sealed error. */
    fun stateFrameError(kind: String, code: Int): StateFrameError = when (kind) {
        "truncated" -> StateFrameError.Truncated()
        "notAStateFrame" -> StateFrameError.NotAStateFrame()
        "lengthMismatch" -> StateFrameError.LengthMismatch()
        "contradictoryFlags" -> StateFrameError.ContradictoryFlags()
        "unknownState" -> StateFrameError.UnknownState(code)
        "textNotAllowed" -> StateFrameError.TextNotAllowed(code)
        "notUTF8" -> StateFrameError.NotUTF8()
        else -> StateFrameError.NotAStateFrame()
    }

    /** Convert a Core pairing target into the shell's pairing model. */
    fun pairingTarget(info: PairingTargetInfo): PairingTarget = PairingTarget(
        authority = info.authority,
        code = info.code,
        hostName = info.hostName,
        protocolVersion = info.protocolVersion?.toInt(),
        baseUrl = info.baseUrl,
    )
}

/** The JSON dialect Core and the shell exchange. */
val CORE_JSON: Json = WIRE_JSON

/** Parse Core JSON, or `null` when the text is not valid JSON. */
fun parseCoreJson(text: String): JsonElement? =
    try {
        CORE_JSON.parseToJsonElement(text)
    } catch (_: Exception) {
        null
    }

/** Parse Core JSON that must be an object. */
fun parseCoreObject(text: String): JsonObject? = parseCoreJson(text) as? JsonObject

/** Parse Core JSON that must be an array. */
fun parseCoreArray(text: String): JsonArray? = parseCoreJson(text) as? JsonArray

/** A JSON primitive's string text, or `null` when it is not a JSON string. */
fun JsonElement?.coreStringValue(): String? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive is JsonNull || !primitive.isString) return null
    return primitive.content
}

/** A string member, or `null` when absent or another JSON type. */
fun JsonObject.coreString(key: String): String? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull || !value.isString) return null
    return value.content
}

/** An integral member, or `null` when absent or another JSON type. */
fun JsonObject.coreInt(key: String): Long? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull || value.isString) return null
    return value.content.toLongOrNull() ?: value.longOrNull
}

/** A 64-bit integral member, exact above 2^53. */
fun JsonObject.coreLong(key: String): Long? = coreInt(key)

/** A boolean member, or `null` when absent or another JSON type. */
fun JsonObject.coreBool(key: String): Boolean? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value is JsonNull || value.isString) return null
    return value.booleanOrNull
}

/** An array member, or an empty list when absent. */
fun JsonObject.coreArray(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()
