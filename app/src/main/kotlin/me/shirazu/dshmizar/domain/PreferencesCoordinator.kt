package me.shirazu.dshmizar.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.ui.ThemeMode
import me.shirazu.mizar.kit.ServerSelection

/**
 * The stored switches on the settings screen.
 *
 * Reads are here for one reason: the first [UiState] a process builds is made of
 * them, and that happens before the state flow exists. Everything after that goes
 * through [PreferencesCoordinator], which writes both halves of a switch together.
 *
 * The reading/composer/notification fine-tuning methods have default implementations
 * matching iOS `MizarSettings` defaults so older implementations of this interface
 * (including [me.shirazu.dshmizar.store.ActivityStore]) keep compiling and behave as
 * "all defaults". The persisted implementation is
 * [me.shirazu.dshmizar.store.PreferencesStore].
 */
interface Preferences {

    /** "system" (the default), "light" or "dark". */
    fun themeMode(): String

    /** Whether finished-turn notices are silenced between 23:00 and 08:00. */
    fun quietHours(): Boolean

    /** Whether the LAN is tried before the relay. */
    fun localNetworkFirst(): Boolean

    fun notifyCompleted(): Boolean

    fun notifyInterrupted(): Boolean

    fun notifyQuestions(): Boolean

    fun notifyApprovals(): Boolean

    fun hapticsEnabled(): Boolean

    fun slowTypewriter(): Boolean

    /** Whether a message typed mid-turn steers instead of waiting for the turn to end. */
    fun steerByDefault(): Boolean

    fun setThemeMode(mode: String)

    fun setQuietHours(on: Boolean)

    fun setNotifyCompleted(on: Boolean)

    fun setNotifyInterrupted(on: Boolean)

    fun setNotifyQuestions(on: Boolean)

    fun setNotifyApprovals(on: Boolean)

    fun setHapticsEnabled(on: Boolean)

    fun setSlowTypewriter(on: Boolean)

    fun setSteerByDefault(on: Boolean)

    // ── Reading and appearance (defaults match iOS MizarSettings) ─────────────

    fun readingScale(): ReadingScale = ReadingScale.STANDARD

    fun wrapCodeBlocks(): Boolean = false

    fun typewriterStreaming(): Boolean = true

    fun expandThinkingByDefault(): Boolean = false

    fun accentTint(): AccentTint = AccentTint.DEFAULT

    fun setReadingScale(scale: ReadingScale) {}

    fun setWrapCodeBlocks(on: Boolean) {}

    fun setTypewriterStreaming(on: Boolean) {}

    fun setExpandThinkingByDefault(on: Boolean) {}

    fun setAccentTint(tint: AccentTint) {}

    // ── Composer and interaction ───────────────────────────────────────────────

    fun holdToDictateEnabled(): Boolean = true

    fun dictationAutoSend(): Boolean = false

    fun scrollDismissesKeyboard(): Boolean = true

    fun autoFocusComposerOnOpen(): Boolean = false

    fun swipeToOpenDrawers(): Boolean = true

    fun setHoldToDictateEnabled(on: Boolean) {}

    fun setDictationAutoSend(on: Boolean) {}

    fun setScrollDismissesKeyboard(on: Boolean) {}

    fun setAutoFocusComposerOnOpen(on: Boolean) {}

    fun setSwipeToOpenDrawers(on: Boolean) {}

    // ── Notification content filtering and per-agent silence ───────────────────

    fun mutedEngines(): Set<String> = emptySet()

    fun notificationFilterMode(): NotificationContentFilterMode = NotificationContentFilterMode.ALLOW_ALL

    fun mutedKeywords(): List<String> = emptyList()

    fun setMutedEngines(engines: Set<String>) {}

    fun setNotificationFilterMode(mode: NotificationContentFilterMode) {}

    fun setMutedKeywords(keywords: List<String>) {}
}

/**
 * The state a fresh process starts from: the stored switches, read once.
 *
 * A function rather than a coordinator method because it runs before the state flow
 * it would otherwise write to exists -- the switches have to be in the first
 * [UiState] a screen ever sees, not in a second one a frame later.
 */
internal fun storedPreferences(
    preferences: Preferences,
    server: ServerSelectionPreferences? = null,
): UiState = UiState(
    themeMode = preferences.themeMode().toThemeMode(),
    quietHours = preferences.quietHours(),
    localNetworkFirst = preferences.localNetworkFirst(),
    notifyCompleted = preferences.notifyCompleted(),
    notifyInterrupted = preferences.notifyInterrupted(),
    notifyQuestions = preferences.notifyQuestions(),
    notifyApprovals = preferences.notifyApprovals(),
    hapticsEnabled = preferences.hapticsEnabled(),
    slowTypewriter = preferences.slowTypewriter(),
    steerByDefault = preferences.steerByDefault(),
    serverSelection = server?.serverSelection() ?: ServerSelection.official,
)

/** The typed snapshot a fresh process starts from, before the state flow exists. */
internal fun storedAppPreferences(preferences: Preferences): AppPreferences =
    preferences.appPreferences()

/** A read-only seam for the relay choice used by the first [UiState]. */
interface ServerSelectionPreferences {
    fun serverSelection(): ServerSelection
}

/**
 * The settings switches: what the operator turned on, kept for the next launch.
 *
 * Every write is two halves that must not part -- the stored copy and the copy on
 * screen. The stored one is what the announcer and the push path read, so a switch
 * that only reached the state would show "on" while notifications stayed off; a
 * switch that only reached the store would look stuck until the next launch. One
 * method per switch, both halves together, is the smallest thing that cannot split
 * them.
 *
 * The new reading/composer/notification fields are mirrored in [appPreferences], a
 * state flow the settings screens can collect and the push path can read; legacy
 * notification switches are folded into that same snapshot so the effective
 * `mutedKinds` mapping always has every kind switch in one place.
 *
 * The local-network switch is *not* here: turning it on starts a discovery scan on
 * the current host, which is the connection's business rather than a preference.
 */
internal class PreferencesCoordinator(
    private val store: StateStore,
    private val stored: Preferences,
) {

    private val _appPreferences = MutableStateFlow(storedAppPreferences(stored))

    /** The latest typed preferences, updated in the same write as the store. */
    val appPreferences: StateFlow<AppPreferences> = _appPreferences.asStateFlow()

    fun setTheme(mode: ThemeMode) {
        stored.setThemeMode(mode.name.lowercase())
        store.update { it.copy(themeMode = mode) }
    }

    /** Remember the quiet-hours switch; the announcer reads the store directly. */
    fun setQuietHours(on: Boolean) {
        stored.setQuietHours(on)
        store.update { it.copy(quietHours = on) }
    }

    fun setNotifyCompleted(on: Boolean) {
        stored.setNotifyCompleted(on)
        store.update { it.copy(notifyCompleted = on) }
        updateAppPreferences { it.withNotificationEnabled(NotificationKind.TURN_FINISHED, on) }
    }

    fun setNotifyInterrupted(on: Boolean) {
        stored.setNotifyInterrupted(on)
        store.update { it.copy(notifyInterrupted = on) }
        updateAppPreferences { it.withNotificationEnabled(NotificationKind.TURN_INTERRUPTED, on) }
    }

    fun setNotifyQuestions(on: Boolean) {
        stored.setNotifyQuestions(on)
        store.update { it.copy(notifyQuestions = on) }
        updateAppPreferences { it.withNotificationEnabled(NotificationKind.QUESTION, on) }
    }

    fun setNotifyApprovals(on: Boolean) {
        stored.setNotifyApprovals(on)
        store.update { it.copy(notifyApprovals = on) }
        updateAppPreferences { it.withNotificationEnabled(NotificationKind.APPROVAL, on) }
    }

    fun setHapticsEnabled(on: Boolean) {
        stored.setHapticsEnabled(on)
        store.update { it.copy(hapticsEnabled = on) }
    }

    fun setSlowTypewriter(on: Boolean) {
        stored.setSlowTypewriter(on)
        // The slow typewriter is a diagnostic modifier of typewriter streaming, so
        // turning it on also turns streaming back on if it had been switched off.
        if (on) stored.setTypewriterStreaming(true)
        store.update { it.copy(slowTypewriter = on) }
        if (on) updateAppPreferences { it.copy(typewriterStreaming = true) }
    }

    fun setSteerByDefault(on: Boolean) {
        stored.setSteerByDefault(on)
        store.update { it.copy(steerByDefault = on) }
    }

    // ── Reading and appearance ─────────────────────────────────────────────────

    fun setReadingScale(scale: ReadingScale) {
        stored.setReadingScale(scale)
        updateAppPreferences { it.copy(readingScale = scale) }
    }

    fun setWrapCodeBlocks(on: Boolean) {
        stored.setWrapCodeBlocks(on)
        updateAppPreferences { it.copy(wrapCodeBlocks = on) }
    }

    /**
     * Remember the typewriter/streaming switch.
     *
     * Off also clears the legacy slow-typewriter diagnostic: slow typewriter only
     * makes sense while streaming is on, and the store applies the same rule.
     */
    fun setTypewriterStreaming(on: Boolean) {
        stored.setTypewriterStreaming(on)
        if (!on) {
            stored.setSlowTypewriter(false)
            if (store.state.value.slowTypewriter) {
                store.update { it.copy(slowTypewriter = false) }
            }
        }
        updateAppPreferences { it.copy(typewriterStreaming = on) }
    }

    fun setExpandThinkingByDefault(on: Boolean) {
        stored.setExpandThinkingByDefault(on)
        updateAppPreferences { it.copy(expandThinkingByDefault = on) }
    }

    fun setAccentTint(tint: AccentTint) {
        stored.setAccentTint(tint)
        updateAppPreferences { it.copy(accentTint = tint) }
    }

    // ── Composer and interaction ───────────────────────────────────────────────

    fun setHoldToDictateEnabled(on: Boolean) {
        stored.setHoldToDictateEnabled(on)
        updateAppPreferences { it.copy(holdToDictateEnabled = on) }
    }

    fun setDictationAutoSend(on: Boolean) {
        stored.setDictationAutoSend(on)
        updateAppPreferences { it.copy(dictationAutoSend = on) }
    }

    fun setScrollDismissesKeyboard(on: Boolean) {
        stored.setScrollDismissesKeyboard(on)
        updateAppPreferences { it.copy(scrollDismissesKeyboard = on) }
    }

    fun setAutoFocusComposerOnOpen(on: Boolean) {
        stored.setAutoFocusComposerOnOpen(on)
        updateAppPreferences { it.copy(autoFocusComposerOnOpen = on) }
    }

    fun setSwipeToOpenDrawers(on: Boolean) {
        stored.setSwipeToOpenDrawers(on)
        updateAppPreferences { it.copy(swipeToOpenDrawers = on) }
    }

    // ── Notification content filtering and per-agent silence ───────────────────

    /** Enable or mute notifications for one of the six engine wire names. */
    fun setEngineNotificationsEnabled(engine: String, enabled: Boolean) {
        val next = AgentNotificationPreferences(_appPreferences.value.mutedEngines).set(engine, enabled)
        setMutedEngines(next.mutedEngines)
    }

    /** Convenience inverse of [setEngineNotificationsEnabled]. */
    fun setEngineMuted(engine: String, muted: Boolean) = setEngineNotificationsEnabled(engine, !muted)

    fun setMutedEngines(engines: Set<String>) {
        val normalized = AgentNotificationPreferences(engines).mutedEngines
        stored.setMutedEngines(normalized)
        updateAppPreferences { it.copy(mutedEngines = normalized) }
    }

    fun setNotificationFilterMode(mode: NotificationContentFilterMode) {
        stored.setNotificationFilterMode(mode)
        updateAppPreferences { it.copy(contentFilter = it.contentFilter.copy(mode = mode)) }
    }

    fun setMutedKeywords(keywords: List<String>) {
        val normalized = NotificationContentFilter.normalizeKeywords(keywords)
        stored.setMutedKeywords(normalized)
        updateAppPreferences { it.copy(contentFilter = it.contentFilter.copy(mutedKeywords = normalized)) }
    }

    fun addMutedKeyword(raw: String) {
        val current = _appPreferences.value.contentFilter
        val next = current.addKeyword(raw)
        if (next != current) setMutedKeywords(next.mutedKeywords)
    }

    fun removeMutedKeyword(raw: String) {
        val current = _appPreferences.value.contentFilter
        val next = current.removeKeyword(raw)
        if (next != current) setMutedKeywords(next.mutedKeywords)
    }

    // ── pure reads for the push path and the UI ───────────────────────────────

    /**
     * The per-kind mutes in `push.register` names (`approval`, `question`,
     * `turn_end`), mapped from the four existing kind switches.
     */
    fun notificationMutedKinds(): List<String> = _appPreferences.value.mutedKinds

    /**
     * The full mute list for a connection bound to [activeEngine]: a muted agent
     * mutes every wire kind, otherwise [notificationMutedKinds] decides.
     */
    fun effectiveMutedKinds(activeEngine: String?): List<String> =
        _appPreferences.value.effectiveMutedKinds(activeEngine)

    private fun updateAppPreferences(transform: (AppPreferences) -> AppPreferences) {
        _appPreferences.update(transform)
    }
}

/**
 * Which engine a `push.register` represents: the bound catalog target first, then
 * the welcome frame's engine, then the host's default `dsh`.
 */
internal fun pushRegistrationEngine(catalog: AgentCatalog, welcomeEngine: String?): String =
    catalog.current?.engine?.wireName ?: welcomeEngine ?: "dsh"

/** The stored spelling back into the enum; an unknown value follows the system. */
internal fun String.toThemeMode(): ThemeMode =
    when (lowercase()) {
        "light" -> ThemeMode.LIGHT
        "dark" -> ThemeMode.DARK
        else -> ThemeMode.SYSTEM
    }
