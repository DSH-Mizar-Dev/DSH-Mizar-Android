package me.shirazu.dshmizar.store

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import me.shirazu.dshmizar.domain.AccentTint
import me.shirazu.dshmizar.domain.AgentNotificationPreferences
import me.shirazu.dshmizar.domain.NotificationContentFilter
import me.shirazu.dshmizar.domain.NotificationContentFilterMode
import me.shirazu.dshmizar.domain.Preferences
import me.shirazu.dshmizar.domain.ReadingScale

/** A tiny synchronous key/value seam so the preference store is testable on the JVM. */
internal interface PreferenceKeyValueStore {
    fun getBoolean(key: String, default: Boolean): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun contains(key: String): Boolean
    fun remove(key: String)
}

internal class SharedPreferencesKeyValueStore(
    private val prefs: SharedPreferences,
) : PreferenceKeyValueStore {
    override fun getBoolean(key: String, default: Boolean): Boolean =
        runCatching { prefs.getBoolean(key, default) }.getOrDefault(default)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun getString(key: String): String? =
        runCatching { prefs.getString(key, null) }.getOrNull()
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun contains(key: String): Boolean = prefs.contains(key)
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/**
 * The persisted preferences: new typed switches in `mizar-preferences`, legacy keys
 * in the existing `mizar-activity` file.
 *
 * The legacy file is shared with [ActivityStore] on purpose. The app already has
 * values written under those keys by earlier builds (and still reads some of them
 * through `ActivityStore`); reading and writing the same keys in the same file keeps
 * old data intact with no copy that can go stale. New keys are stable strings in the
 * new file; unknown enum spellings, malformed JSON lists and unknown engine names
 * degrade to the iOS-aligned defaults instead of failing startup.
 *
 * Typewriter migration: `slow-typewriter` was the old diagnostic boolean. Both old
 * states had typewriter streaming on, so a missing `typewriter-streaming` key migrates
 * to `true`; the slow flag remains a modifier that only applies while streaming is on.
 * Turning streaming off clears a stale slow flag, and turning the slow diagnostic on
 * turns streaming back on.
 */
class PreferencesStore internal constructor(
    private val preferences: PreferenceKeyValueStore,
    private val legacy: PreferenceKeyValueStore,
) : Preferences {

    constructor(context: Context) : this(
        SharedPreferencesKeyValueStore(
            context.getSharedPreferences(PREFERENCES_FILE, Context.MODE_PRIVATE),
        ),
        SharedPreferencesKeyValueStore(
            context.getSharedPreferences(LEGACY_ACTIVITY_FILE, Context.MODE_PRIVATE),
        ),
    )

    init {
        migrateLegacyTypewriter()
    }

    // ── Legacy keys (same names and file as ActivityStore) ─────────────────────

    override fun themeMode(): String = legacy.getString(KEY_THEME) ?: "system"

    override fun setThemeMode(mode: String) {
        legacy.putString(KEY_THEME, mode)
    }

    override fun quietHours(): Boolean = legacy.getBoolean(KEY_QUIET, false)

    override fun setQuietHours(on: Boolean) {
        legacy.putBoolean(KEY_QUIET, on)
    }

    override fun localNetworkFirst(): Boolean = legacy.getBoolean(KEY_LAN_FIRST, false)

    override fun notifyCompleted(): Boolean = legacy.getBoolean(KEY_NOTIFY_COMPLETED, true)

    override fun setNotifyCompleted(on: Boolean) {
        legacy.putBoolean(KEY_NOTIFY_COMPLETED, on)
    }

    override fun notifyInterrupted(): Boolean = legacy.getBoolean(KEY_NOTIFY_INTERRUPTED, true)

    override fun setNotifyInterrupted(on: Boolean) {
        legacy.putBoolean(KEY_NOTIFY_INTERRUPTED, on)
    }

    override fun notifyQuestions(): Boolean = legacy.getBoolean(KEY_NOTIFY_QUESTIONS, true)

    override fun setNotifyQuestions(on: Boolean) {
        legacy.putBoolean(KEY_NOTIFY_QUESTIONS, on)
    }

    override fun notifyApprovals(): Boolean = legacy.getBoolean(KEY_NOTIFY_APPROVALS, true)

    override fun setNotifyApprovals(on: Boolean) {
        legacy.putBoolean(KEY_NOTIFY_APPROVALS, on)
    }

    override fun hapticsEnabled(): Boolean = legacy.getBoolean(KEY_HAPTICS, true)

    override fun setHapticsEnabled(on: Boolean) {
        legacy.putBoolean(KEY_HAPTICS, on)
    }

    override fun slowTypewriter(): Boolean =
        typewriterStreaming() && legacy.getBoolean(KEY_SLOW_TYPEWRITER, false)

    override fun setSlowTypewriter(on: Boolean) {
        legacy.putBoolean(KEY_SLOW_TYPEWRITER, on)
        if (on) preferences.putBoolean(KEY_TYPEWRITER_STREAMING, true)
    }

    override fun steerByDefault(): Boolean = legacy.getBoolean(KEY_STEER_BY_DEFAULT, false)

    override fun setSteerByDefault(on: Boolean) {
        legacy.putBoolean(KEY_STEER_BY_DEFAULT, on)
    }

    // ── Reading and appearance ─────────────────────────────────────────────────

    override fun readingScale(): ReadingScale =
        ReadingScale.fromStorage(preferences.getString(KEY_READING_SCALE))

    override fun setReadingScale(scale: ReadingScale) {
        preferences.putString(KEY_READING_SCALE, scale.storageValue)
    }

    override fun wrapCodeBlocks(): Boolean = preferences.getBoolean(KEY_WRAP_CODE_BLOCKS, false)

    override fun setWrapCodeBlocks(on: Boolean) {
        preferences.putBoolean(KEY_WRAP_CODE_BLOCKS, on)
    }

    override fun typewriterStreaming(): Boolean =
        preferences.getBoolean(KEY_TYPEWRITER_STREAMING, true)

    override fun setTypewriterStreaming(on: Boolean) {
        preferences.putBoolean(KEY_TYPEWRITER_STREAMING, on)
        if (!on) legacy.putBoolean(KEY_SLOW_TYPEWRITER, false)
    }

    override fun expandThinkingByDefault(): Boolean =
        preferences.getBoolean(KEY_EXPAND_THINKING, false)

    override fun setExpandThinkingByDefault(on: Boolean) {
        preferences.putBoolean(KEY_EXPAND_THINKING, on)
    }

    override fun accentTint(): AccentTint = AccentTint.fromStorage(preferences.getString(KEY_ACCENT_TINT))

    override fun setAccentTint(tint: AccentTint) {
        preferences.putString(KEY_ACCENT_TINT, tint.storageValue)
    }

    // ── Composer and interaction ───────────────────────────────────────────────

    override fun holdToDictateEnabled(): Boolean =
        preferences.getBoolean(KEY_HOLD_TO_DICTATE, true)

    override fun setHoldToDictateEnabled(on: Boolean) {
        preferences.putBoolean(KEY_HOLD_TO_DICTATE, on)
    }

    override fun dictationAutoSend(): Boolean =
        preferences.getBoolean(KEY_DICTATION_AUTO_SEND, false)

    override fun setDictationAutoSend(on: Boolean) {
        preferences.putBoolean(KEY_DICTATION_AUTO_SEND, on)
    }

    override fun scrollDismissesKeyboard(): Boolean =
        preferences.getBoolean(KEY_SCROLL_DISMISSES_KEYBOARD, true)

    override fun setScrollDismissesKeyboard(on: Boolean) {
        preferences.putBoolean(KEY_SCROLL_DISMISSES_KEYBOARD, on)
    }

    override fun autoFocusComposerOnOpen(): Boolean =
        preferences.getBoolean(KEY_AUTO_FOCUS_COMPOSER, false)

    override fun setAutoFocusComposerOnOpen(on: Boolean) {
        preferences.putBoolean(KEY_AUTO_FOCUS_COMPOSER, on)
    }

    override fun swipeToOpenDrawers(): Boolean =
        preferences.getBoolean(KEY_SWIPE_TO_OPEN_DRAWERS, true)

    override fun setSwipeToOpenDrawers(on: Boolean) {
        preferences.putBoolean(KEY_SWIPE_TO_OPEN_DRAWERS, on)
    }

    // ── Notification content filtering and per-agent silence ───────────────────

    override fun mutedEngines(): Set<String> =
        AgentNotificationPreferences(
            decodeStrings(preferences.getString(KEY_MUTED_ENGINES))?.toSet().orEmpty(),
        ).mutedEngines

    override fun setMutedEngines(engines: Set<String>) {
        val normalized = AgentNotificationPreferences(engines).mutedEngines.sorted()
        preferences.putString(KEY_MUTED_ENGINES, encodeStrings(normalized))
    }

    override fun notificationFilterMode(): NotificationContentFilterMode =
        NotificationContentFilterMode.fromStorage(preferences.getString(KEY_FILTER_MODE))

    override fun setNotificationFilterMode(mode: NotificationContentFilterMode) {
        preferences.putString(KEY_FILTER_MODE, mode.storageValue)
    }

    override fun mutedKeywords(): List<String> =
        NotificationContentFilter.normalizeKeywords(
            decodeStrings(preferences.getString(KEY_MUTED_KEYWORDS)).orEmpty(),
        )

    override fun setMutedKeywords(keywords: List<String>) {
        val normalized = NotificationContentFilter.normalizeKeywords(keywords)
        preferences.putString(KEY_MUTED_KEYWORDS, encodeStrings(normalized))
    }

    // ── Migration and string-list encoding ─────────────────────────────────────

    private fun migrateLegacyTypewriter() {
        if (!preferences.contains(KEY_TYPEWRITER_STREAMING)) {
            // Both old diagnostic states used the typewriter; slow only changed its
            // speed. Writing the new key makes the migration explicit and stable.
            preferences.putBoolean(KEY_TYPEWRITER_STREAMING, true)
        } else if (!preferences.getBoolean(KEY_TYPEWRITER_STREAMING, true) &&
            legacy.getBoolean(KEY_SLOW_TYPEWRITER, false)
        ) {
            // A stale slow flag from a build that predates streaming=off must not
            // re-enable the slow reveal behind the operator's back.
            legacy.putBoolean(KEY_SLOW_TYPEWRITER, false)
        }
    }

    private fun encodeStrings(values: List<String>): String =
        Json.encodeToString(ListSerializer(String.serializer()), values)

    private fun decodeStrings(raw: String?): List<String>? {
        if (raw == null) return null
        return runCatching {
            Json.decodeFromString(ListSerializer(String.serializer()), raw)
        }.getOrNull()
    }

    internal companion object {
        /** New typed preferences live here. */
        const val PREFERENCES_FILE = "mizar-preferences"

        /** Existing ActivityStore preferences file; shared for legacy key compatibility. */
        const val LEGACY_ACTIVITY_FILE = "mizar-activity"

        // Legacy keys, spelled exactly as ActivityStore has always written them.
        private const val KEY_THEME = "theme"
        private const val KEY_QUIET = "quiet"
        private const val KEY_LAN_FIRST = "lan-first"
        private const val KEY_NOTIFY_COMPLETED = "notify-completed"
        private const val KEY_NOTIFY_INTERRUPTED = "notify-interrupted"
        private const val KEY_NOTIFY_QUESTIONS = "notify-questions"
        private const val KEY_NOTIFY_APPROVALS = "notify-approvals"
        private const val KEY_HAPTICS = "haptics"
        private const val KEY_SLOW_TYPEWRITER = "slow-typewriter"
        private const val KEY_STEER_BY_DEFAULT = "steer-by-default"

        // New stable keys in `mizar-preferences`.
        private const val KEY_READING_SCALE = "reading-scale"
        private const val KEY_WRAP_CODE_BLOCKS = "wrap-code-blocks"
        private const val KEY_TYPEWRITER_STREAMING = "typewriter-streaming"
        private const val KEY_EXPAND_THINKING = "expand-thinking-by-default"
        private const val KEY_ACCENT_TINT = "accent-tint"
        private const val KEY_HOLD_TO_DICTATE = "hold-to-dictate-enabled"
        private const val KEY_DICTATION_AUTO_SEND = "dictation-auto-send"
        private const val KEY_SCROLL_DISMISSES_KEYBOARD = "scroll-dismisses-keyboard"
        private const val KEY_AUTO_FOCUS_COMPOSER = "auto-focus-composer-on-open"
        private const val KEY_SWIPE_TO_OPEN_DRAWERS = "swipe-to-open-drawers"
        private const val KEY_MUTED_ENGINES = "notify-muted-engines"
        private const val KEY_FILTER_MODE = "notify-filter-mode"
        private const val KEY_MUTED_KEYWORDS = "notify-muted-keywords"
    }
}
