package me.shirazu.dshmizar.push

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.NotificationPreferences
import me.shirazu.dshmizar.domain.Preferences
import me.shirazu.dshmizar.domain.appPreferences

/**
 * Builds the `push.register` payload for an Android device.
 *
 * The token, platform, locale and `androidPushVersion` fields are what this client
 * has always sent. `mutedKinds` carries the operator's per-kind (and per-agent)
 * silence to the host so a background push is never sent in the first place; it is
 * omitted when nothing is muted, matching iOS `AppModel.swift:12775-12778` and the
 * host's additive field rule. Names are narrowed to the three the host accepts
 * (`approval`, `question`, `turn_end`).
 *
 * Kept wire-compatible with Android's legacy `platform=android` /
 * `androidPushVersion` shape. `Mizar-Core.pushRegisterJson` serializes the iOS
 * `PushRegister` shape (`deviceClass`, APNs environment, Live Activity fields,
 * and hard-coded `platform=ios`), which the Android relay does not accept.
 */
object PushRegistrationPayload {
    const val PLATFORM_ANDROID = "android"
    const val ANDROID_PUSH_VERSION = 1

    private val acceptedMutedKinds: Set<String> = NotificationPreferences.ALL_WIRE_KINDS.toSet()

    /** Build the payload from an explicit mute list. Empty means the key is omitted. */
    fun build(
        token: String,
        locale: String,
        mutedKinds: List<String> = emptyList(),
        platform: String = PLATFORM_ANDROID,
    ): JsonObject {
        val normalized = normalizeMutedKinds(mutedKinds)
        return buildJsonObject {
            put("token", token)
            put("platform", platform)
            put("locale", locale)
            put("androidPushVersion", ANDROID_PUSH_VERSION)
            if (normalized.isNotEmpty()) {
                putJsonArray("mutedKinds") { normalized.forEach { add(it) } }
            }
        }
    }

    /** Build the payload from a typed snapshot and the active connection's engine. */
    fun build(
        token: String,
        locale: String,
        preferences: AppPreferences,
        activeEngine: String? = null,
    ): JsonObject = build(token, locale, preferences.effectiveMutedKinds(activeEngine))

    /** Build the payload directly from the stored preference interface. */
    fun build(
        token: String,
        locale: String,
        preferences: Preferences,
        activeEngine: String? = null,
    ): JsonObject = build(token, locale, preferences.appPreferences().effectiveMutedKinds(activeEngine))

    /**
     * Trim, drop unknown/blank values, and sort so one setting produces one payload.
     * The host whitelists `approval`, `question` and `turn_end`; unknown values are
     * ignored here rather than being sent and silently dropped later.
     */
    fun normalizeMutedKinds(kinds: Iterable<String>): List<String> =
        kinds.mapNotNull { raw ->
            raw.trim().takeIf { it in acceptedMutedKinds }
        }.distinct().sorted()
}
