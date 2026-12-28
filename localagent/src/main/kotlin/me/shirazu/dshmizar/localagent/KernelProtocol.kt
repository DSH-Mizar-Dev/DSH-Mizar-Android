package me.shirazu.dshmizar.localagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The Mizar wire protocol, version 1 — the client half the PoC needs.
 *
 * The kernel bundle carries the server half (`encodeFrame`, `parseClientFrame`
 * and `PROTOCOL_VERSION` in `LocalKernel/kernel/src/protocol/frames.ts`); the
 * client frames below are the same shapes the iOS and Android apps already
 * send over the network transport, so a local connection is indistinguishable
 * from a paired host one.
 *
 * A request is `{v, id, type, payload?}` and is answered by exactly one
 * `{v, id, type: "ok"|"error", ...}`; `welcome` is the kernel's answer to the
 * `hello` handshake and carries no `id`. Keep this object boring: every byte
 * here is the contract.
 *
 * The local kernel now speaks `narrative.v1`: it pushes `narrative.update` and
 * `narrative.answer` event frames (ordinary `{v,type:"event",event,data}` text
 * frames) and answers `session.narrative` / `session.messages` with narrative
 * snapshots (`narratives`). None of those shapes are filtered here — every frame
 * is handled as opaque protocol text.
 */
object KernelProtocol {
    /** The protocol version this build speaks; must match the bundle's. */
    const val PROTOCOL_VERSION = 1

    /**
     * What this client advertises in `hello.capabilities`.
     *
     * The local kernel accepts any hello, but keeping the same capability list
     * the apps advertise to the desktop host means one hello frame works against
     * both peers. `stash.v1` stays for envelope parity; `narrative.v1` opts into
     * narrative events/snapshots; `delegation.portal.v1` is the remote portal
     * capability the current clients declare together with narrative.v1.
     */
    val CLIENT_CAPABILITIES: List<String> = listOf(
        "stash.v1",
        "narrative.v1",
        "delegation.portal.v1",
    )

    /**
     * The first frame a client must send on a connection.
     *
     * The `token` is required by the envelope even for a local kernel, which
     * accepts any value — a local kernel has nothing to pair with. `appVersion`
     * and `deviceModel` are logs-only fields on the kernel side.
     *
     * `capabilities` defaults to [CLIENT_CAPABILITIES]; pass an empty list to
     * omit the field. `locale` (`zh`/`en`, or a `zh-*` tag) is optional: when
     * present the kernel phrases later narrative lines in that language, when
     * absent it keeps the language it already chose. The original three-argument
     * call sites stay source-compatible.
     */
    fun helloFrame(
        token: String,
        appVersion: String? = null,
        deviceModel: String? = null,
        capabilities: List<String> = CLIENT_CAPABILITIES,
        locale: String? = null,
    ): String {
        val frame = buildJsonObject {
            put("v", PROTOCOL_VERSION)
            put("type", "hello")
            put("token", token)
            put("protocolVersion", PROTOCOL_VERSION)
            if (appVersion != null) put("appVersion", appVersion)
            if (deviceModel != null) put("deviceModel", deviceModel)
            if (capabilities.isNotEmpty()) {
                put("capabilities", JsonArray(capabilities.map(::JsonPrimitive)))
            }
            if (locale != null && locale.isNotEmpty()) put("locale", locale)
        }
        return frame.toString()
    }

    /**
     * One correlated request.
     *
     * [payloadJson] must be a complete JSON object; the protocol keeps arguments
     * inside `payload` so the envelope stays closed. `null` means "no payload",
     * which is what `kernel.status` and `kernel.config.get` take.
     */
    fun requestFrame(id: String, method: String, payloadJson: String? = null): String {
        val frame = buildJsonObject {
            put("v", PROTOCOL_VERSION)
            put("id", id)
            put("type", method)
            if (payloadJson != null) {
                val payload = parseObject(payloadJson)
                    ?: throw IllegalArgumentException(
                        "payload for $method is not a JSON object: $payloadJson",
                    )
                put("payload", payload)
            }
        }
        return frame.toString()
    }

    /** The frame's `type`, or `null` when it is not a JSON object with one. */
    fun typeOf(frameText: String): String? {
        val frame = parseObject(frameText) ?: return null
        return stringOf(frame["type"])?.takeIf { it.isNotEmpty() }
    }

    /** The frame's `id`, or `null` when it has none. */
    fun idOf(frameText: String): String? {
        val frame = parseObject(frameText) ?: return null
        return stringOf(frame["id"])?.takeIf { it.isNotEmpty() }
    }

    /** Whether [frameText] is the `ok` or `error` answer to request [id]. */
    fun isAnswerTo(frameText: String, id: String): Boolean {
        val frame = parseObject(frameText) ?: return false
        val type = stringOf(frame["type"]) ?: return false
        if (type != "ok" && type != "error") return false
        return stringOf(frame["id"]) == id
    }

    /**
     * The `result` of an `ok` frame as JSON text, or `null`.
     *
     * Methods without a result omit the field entirely; those answer `null`
     * here, which is a legitimate success.
     */
    fun resultJson(frameText: String): String? {
        val frame = parseObject(frameText) ?: return null
        if (stringOf(frame["type"]) != "ok") return null
        val result = frame["result"] ?: return null
        if (result is JsonNull) return null
        return result.toString()
    }

    /** The human-readable `message` of an `error` frame, if this is one. */
    fun errorMessage(frameText: String): String? {
        val frame = parseObject(frameText) ?: return null
        if (stringOf(frame["type"]) != "error") return null
        val code = stringOf(frame["code"]).orEmpty()
        val message = stringOf(frame["message"]).orEmpty()
        return if (code.isEmpty()) message else "$code: $message"
    }

    private fun parseObject(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    }

    private fun stringOf(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.content
    }
}
