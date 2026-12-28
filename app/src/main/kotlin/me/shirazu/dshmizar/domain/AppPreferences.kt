package me.shirazu.dshmizar.domain

import java.util.Locale

/**
 * The typed, immutable preference values behind the settings screen.
 *
 * The legacy switches (theme, quiet hours, LAN first, the four notification kinds,
 * haptics, slow typewriter and steer-by-default) still live in [Preferences] because
 * the app's first [UiState] is built before the coordinator exists. This file is the
 * typed half added for reading, composer and notification fine-tuning. Defaults match
 * iOS `MizarSettings` (`iOS/MizarKit/Sources/MizarKit/MizarSettings.swift`) except
 * where an Android switch already had its own default, which is called out below.
 */

/** How large reading text is drawn. Defaults to standard, like iOS. */
enum class ReadingScale(val storageValue: String, val scaleFactor: Float) {
    STANDARD("standard", 1.0f),
    LARGE("large", 1.12f),
    EXTRA_LARGE("extra_large", 1.25f),
    ;

    companion object {
        /** Unknown stored spellings degrade to the default rather than failing startup. */
        fun fromStorage(raw: String?): ReadingScale {
            val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return STANDARD
            return entries.firstOrNull { it.storageValue == value } ?: STANDARD
        }
    }
}

/** The system font scale multiplied by this reading preference. */
fun ReadingScale.scaledFontScale(baseFontScale: Float): Float = baseFontScale * scaleFactor

/**
 * Which accent tint the app uses.
 *
 * Android keeps its own palette; these are the Material accent choices, not a copy
 * of iOS's theme list. [lightArgb] and [darkArgb] name the accent colours so the
 * theme layer can apply the same value the settings page stores.
 */
enum class AccentTint(
    val storageValue: String,
    val lightArgb: Long,
    val darkArgb: Long,
) {
    /** The console's existing signal cyan; the default leaves the look untouched. */
    DEFAULT("default", 0xFF0E7C86, 0xFF57D7E3),
    INDIGO("indigo", 0xFF4F46E5, 0xFFA5B4FC),
    EMERALD("emerald", 0xFF0F766E, 0xFF5EEAD4),
    CORAL("coral", 0xFFC2410C, 0xFFFDBA74),
    GRAPHITE("graphite", 0xFF475569, 0xFFCBD5E1),
    ;

    companion object {
        fun fromStorage(raw: String?): AccentTint {
            val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return DEFAULT
            return entries.firstOrNull { it.storageValue == value } ?: DEFAULT
        }
    }
}

/**
 * The resolved ARGB roles for one accent tint in one appearance.
 *
 * Kept as plain longs so the theme mapping can be pinned by a JVM test; the Compose
 * layer converts them to `Color` and leaves the default palette byte-for-byte
 * unchanged.
 */
data class AccentPalette(
    val accentArgb: Long,
    val onAccentArgb: Long,
    val containerArgb: Long,
    val onContainerArgb: Long,
    val inverseArgb: Long,
)

/**
 * Resolve [tint] for light or dark appearance.
 *
 * [AccentTint.DEFAULT] reproduces the console's existing signal cyan palette exactly,
 * so existing snapshots do not move just because the preference now exists.
 */
fun accentPalette(tint: AccentTint, dark: Boolean): AccentPalette {
    if (tint == AccentTint.DEFAULT) {
        return if (dark) {
            AccentPalette(
                accentArgb = 0xFF57D7E3,
                onAccentArgb = 0xFF062024,
                containerArgb = 0xFF14343B,
                onContainerArgb = 0xFFCDEFF4,
                inverseArgb = 0xFF0E7C86,
            )
        } else {
            AccentPalette(
                accentArgb = 0xFF0E7C86,
                onAccentArgb = 0xFFFFFFFF,
                containerArgb = 0xFFD7EEF1,
                onContainerArgb = 0xFF062024,
                inverseArgb = 0xFF57D7E3,
            )
        }
    }
    val accent = if (dark) tint.darkArgb else tint.lightArgb
    val surface = if (dark) 0xFF101623 else 0xFFFFFFFF
    val onAccent = if (dark) 0xFF062024 else 0xFFFFFFFF
    val container = blendArgb(surface, accent, if (dark) 0.22f else 0.14f)
    val onContainer = if (dark) {
        blendArgb(accent, 0xFFFFFFFF, 0.65f)
    } else {
        blendArgb(accent, 0xFF000000, 0.45f)
    }
    return AccentPalette(
        accentArgb = accent,
        onAccentArgb = onAccent,
        containerArgb = container,
        onContainerArgb = onContainer,
        inverseArgb = if (dark) tint.lightArgb else tint.darkArgb,
    )
}

private fun blendArgb(from: Long, to: Long, fraction: Float): Long {
    val f = fraction.coerceIn(0f, 1f)
    fun channel(shift: Int): Long {
        val a = (from shr shift) and 0xFF
        val b = (to shr shift) and 0xFF
        val value = a + (b - a) * f
        return value.toLong().coerceIn(0L, 255L) shl shift
    }
    return (0xFFL shl 24) or channel(16) or channel(8) or channel(0)
}

/**
 * What a notification is about, split the way an operator reads it.
 *
 * The raw values are the names used by the client and the iOS `NotificationKind`
 * (`turn-finished`, `turn-interrupted`, `question`, `approval`). The host/relay
 * `push.register.mutedKinds` wire names are narrower: `approval`, `question` and
 * `turn_end` (see [NotificationPreferences.mutedKinds]).
 */
enum class NotificationKind(val wireValue: String) {
    TURN_FINISHED("turn-finished"),
    TURN_INTERRUPTED("turn-interrupted"),
    QUESTION("question"),
    APPROVAL("approval"),
    ;

    companion object {
        /** Same wordings as iOS `NotificationKind.interruptedWordings`. */
        private val interruptedWordings = setOf(
            "任务出错",
            "任务已停止",
            "Task failed",
            "Task stopped",
        )

        private val finishedReasons = setOf(
            "completed", "complete", "done", "finished", "settled", "success", "ok",
        )

        private val interruptedReasons = setOf(
            "error", "failed", "aborted", "interrupted", "stopped", "cancelled", "canceled", "timeout",
        )

        /**
         * Work out what a notification is about, matching iOS
         * `NotificationKind.classify(kind:title:reason:)`.
         *
         * `null` means this build does not know the kind; callers show it rather than
         * silently swallowing a notification from a newer host.
         */
        fun classify(kind: String?, title: String?, reason: String? = null): NotificationKind? {
            val name = kind?.trim()?.lowercase(Locale.ROOT) ?: return null
            if (name.isEmpty()) return null
            return when (name) {
                "approval" -> APPROVAL
                "question" -> QUESTION
                "turn-interrupted", "turn-failed", "turn-aborted", "turn-stopped" -> TURN_INTERRUPTED
                "turn-finished", "turn-complete", "turn-completed" -> classifyTurnEnd(title, reason)
                else -> null
            }
        }

        private fun classifyTurnEnd(title: String?, reason: String?): NotificationKind {
            val normalizedReason = reason?.trim()?.lowercase(Locale.ROOT)
            if (normalizedReason != null) {
                if (normalizedReason in interruptedReasons) return TURN_INTERRUPTED
                if (normalizedReason in finishedReasons) return TURN_FINISHED
            }
            if (title != null && title in interruptedWordings) return TURN_INTERRUPTED
            return TURN_FINISHED
        }
    }
}

/**
 * The four notification kind switches as one value.
 *
 * Stored conceptually as the set that is off: a kind this build has never heard of
 * has no entry and therefore stays on. [mutedKinds] maps that decision to the names
 * the host/relay understand.
 */
data class NotificationPreferences(
    val turnFinished: Boolean = true,
    val turnInterrupted: Boolean = true,
    val question: Boolean = true,
    val approval: Boolean = true,
) {
    fun isEnabled(kind: NotificationKind): Boolean = when (kind) {
        NotificationKind.TURN_FINISHED -> turnFinished
        NotificationKind.TURN_INTERRUPTED -> turnInterrupted
        NotificationKind.QUESTION -> question
        NotificationKind.APPROVAL -> approval
    }

    fun with(kind: NotificationKind, enabled: Boolean): NotificationPreferences = when (kind) {
        NotificationKind.TURN_FINISHED -> copy(turnFinished = enabled)
        NotificationKind.TURN_INTERRUPTED -> copy(turnInterrupted = enabled)
        NotificationKind.QUESTION -> copy(question = enabled)
        NotificationKind.APPROVAL -> copy(approval = enabled)
    }

    val suppressed: Set<NotificationKind>
        get() = NotificationKind.entries.filterNot(::isEnabled).toSet()

    /**
     * The kinds that are off, in the names `push.register.mutedKinds` uses.
     *
     * Confirmed against iOS `NotificationPreferences.mutedKinds` and the host's
     * `MUTED_KINDS` whitelist in `AGI Mizar/crates/agi-mizar/src/server.rs`: the wire
     * values are exactly `approval`, `question` and `turn_end` (relay matches the
     * latter against `PushRequest.kind`). A finished and an interrupted turn share
     * one wire name, so `turn_end` is sent only when both switches are off; when only
     * one is off the phone suppresses the extra kind locally instead of muting the
     * endings the operator asked to keep. Sorted for a deterministic registration.
     */
    val mutedKinds: List<String>
        get() {
            val names = sortedSetOf<String>()
            if (!approval) names += MESSAGE_APPROVAL
            if (!question) names += MESSAGE_QUESTION
            if (!turnFinished && !turnInterrupted) names += MESSAGE_TURN_END
            return names.toList()
        }

    companion object {
        const val MESSAGE_APPROVAL = "approval"
        const val MESSAGE_QUESTION = "question"
        const val MESSAGE_TURN_END = "turn_end"

        /** Every wire kind the host accepts, in the order every mute-everything list uses. */
        val ALL_WIRE_KINDS: List<String> = listOf(MESSAGE_APPROVAL, MESSAGE_QUESTION, MESSAGE_TURN_END)

        val allEnabled = NotificationPreferences()
    }
}

/**
 * Which engines may send notifications, stored as the set muted.
 *
 * Same rule as iOS `AgentNotificationPreferences`: an engine absent from the mute
 * set is enabled, so a future engine defaults on. Only the six known wire names are
 * kept; blank or unknown stored values degrade away. [extractEngine] mirrors the
 * iOS rule: explicit payload engine first, then a known session-id prefix, else the
 * host's default `dsh`.
 */
class AgentNotificationPreferences(muted: Set<String> = emptySet()) {

    private val normalized: Set<String> = normalizeEngineSet(muted)

    val mutedEngines: Set<String> get() = normalized

    fun isEnabled(engine: String): Boolean {
        val name = normalize(engine)
        if (name.isEmpty()) return true
        return name !in normalized
    }

    fun set(engine: String, enabled: Boolean): AgentNotificationPreferences {
        val name = normalize(engine)
        if (name.isEmpty() || name !in AgentEngine.knownWireNames) return this
        val next = normalized.toMutableSet()
        if (enabled) next.remove(name) else next.add(name)
        return AgentNotificationPreferences(next)
    }

    override fun equals(other: Any?): Boolean =
        other is AgentNotificationPreferences && other.normalized == normalized

    override fun hashCode(): Int = normalized.hashCode()

    override fun toString(): String = "AgentNotificationPreferences(mutedEngines=$normalized)"

    companion object {
        private val knownEngines: Set<String> = AgentEngine.knownWireNames

        val allEnabled = AgentNotificationPreferences()

        fun normalize(engine: String): String = engine.trim().lowercase(Locale.ROOT)

        fun normalizeEngineSet(engines: Iterable<String>): Set<String> =
            engines.mapNotNull { raw ->
                val name = normalize(raw)
                name.takeIf { it.isNotEmpty() && it in knownEngines }
            }.toSet()

        fun extractEngine(sessionId: String?, explicitEngine: String?): String {
            val explicit = explicitEngine?.trim()?.lowercase(Locale.ROOT)
            if (!explicit.isNullOrEmpty()) return explicit
            if (sessionId != null) {
                val trimmed = sessionId.trim()
                val colon = trimmed.indexOf(':')
                if (colon > 0) {
                    val prefix = trimmed.substring(0, colon).trim().lowercase(Locale.ROOT)
                    if (prefix in knownEngines) return prefix
                }
            }
            return "dsh"
        }
    }
}

/** How notification content is filtered before it is presented on this phone. */
enum class NotificationContentFilterMode(val storageValue: String) {
    ALLOW_ALL("allow_all"),
    MUTE_KEYWORDS("mute_keywords"),
    ;

    companion object {
        /** Unknown stored spellings follow the default: show everything. */
        fun fromStorage(raw: String?): NotificationContentFilterMode {
            val value = raw?.trim()?.lowercase(Locale.ROOT) ?: return ALLOW_ALL
            return entries.firstOrNull {
                it.storageValue == value || it.name.equals(value, ignoreCase = true)
            } ?: ALLOW_ALL
        }
    }
}

/**
 * Content filtering for local notification presentation.
 *
 * Matching is a case-insensitive substring check over `title + "\n" + body`.
 * Leading/trailing whitespace in a keyword is ignored, blank keywords are dropped,
 * and Chinese keywords work the same as Latin ones.
 */
data class NotificationContentFilter(
    val mode: NotificationContentFilterMode = NotificationContentFilterMode.ALLOW_ALL,
    val mutedKeywords: List<String> = emptyList(),
) {
    fun shouldPresent(title: String, body: String): Boolean {
        if (mode == NotificationContentFilterMode.ALLOW_ALL) return true
        val haystack = "$title\n$body".lowercase(Locale.ROOT)
        return mutedKeywords.none { keyword ->
            val needle = keyword.trim().lowercase(Locale.ROOT)
            needle.isNotEmpty() && haystack.contains(needle)
        }
    }

    /** Add a keyword, trimming and ignoring empty or case-insensitive duplicates. */
    fun addKeyword(raw: String): NotificationContentFilter {
        val keyword = raw.trim()
        if (keyword.isEmpty()) return this
        val lowered = keyword.lowercase(Locale.ROOT)
        if (mutedKeywords.any { it.trim().lowercase(Locale.ROOT) == lowered }) return this
        return copy(mutedKeywords = mutedKeywords + keyword)
    }

    /** Remove a keyword, matching case-insensitively. */
    fun removeKeyword(raw: String): NotificationContentFilter {
        val needle = raw.trim().lowercase(Locale.ROOT)
        if (needle.isEmpty()) return this
        return copy(
            mutedKeywords = mutedKeywords.filterNot {
                it.trim().lowercase(Locale.ROOT) == needle
            },
        )
    }

    companion object {
        val allowAll = NotificationContentFilter()

        fun normalizeKeywords(raw: List<String>): List<String> {
            val seen = mutableSetOf<String>()
            val result = mutableListOf<String>()
            for (entry in raw) {
                val keyword = entry.trim()
                if (keyword.isEmpty()) continue
                val lowered = keyword.lowercase(Locale.ROOT)
                if (seen.add(lowered)) result += keyword
            }
            return result
        }
    }
}

/**
 * One immutable snapshot of every new (non-legacy) preference, plus the legacy
 * notification switches folded in so the notification decisions are answerable
 * without reading several storages. It is also what the settings pages receive as
 * `AppPreferencesSnapshot` until [UiState] grows fields of its own.
 */
data class AppPreferences(
    val readingScale: ReadingScale = ReadingScale.STANDARD,
    val wrapCodeBlocks: Boolean = false,
    val typewriterStreaming: Boolean = true,
    val expandThinkingByDefault: Boolean = false,
    val accentTint: AccentTint = AccentTint.DEFAULT,
    val holdToDictateEnabled: Boolean = true,
    val dictationAutoSend: Boolean = false,
    val scrollDismissesKeyboard: Boolean = true,
    val autoFocusComposerOnOpen: Boolean = false,
    val swipeToOpenDrawers: Boolean = true,
    val notifications: NotificationPreferences = NotificationPreferences.allEnabled,
    val mutedEngines: Set<String> = emptySet(),
    val contentFilter: NotificationContentFilter = NotificationContentFilter.allowAll,
) {
    val agentNotifications: AgentNotificationPreferences get() = AgentNotificationPreferences(mutedEngines)

    /** The per-kind mutes in the host's `push.register` names. */
    val mutedKinds: List<String> get() = notifications.mutedKinds

    /**
     * The mute list to send for [activeEngine]. A muted agent suppresses every kind;
     * otherwise the four kind switches decide. Mirrors iOS
     * `MizarSettings.effectiveMutedKinds(for:)`.
     */
    fun effectiveMutedKinds(activeEngine: String?): List<String> {
        if (activeEngine != null && !agentNotifications.isEnabled(activeEngine)) {
            return NotificationPreferences.ALL_WIRE_KINDS
        }
        return notifications.mutedKinds
    }

    /**
     * Whether a notification should be shown on this phone: the kind switch (unknown
     * kinds are shown), the per-agent switch and the content filter must all agree.
     */
    fun shouldPresentNotification(
        kind: NotificationKind?,
        engine: String,
        title: String,
        body: String,
    ): Boolean =
        (kind == null || notifications.isEnabled(kind)) &&
            agentNotifications.isEnabled(engine) &&
            contentFilter.shouldPresent(title, body)

    fun isAgentNotificationEnabled(engine: String): Boolean = agentNotifications.isEnabled(engine)

    fun withNotificationEnabled(kind: NotificationKind, enabled: Boolean): AppPreferences =
        copy(notifications = notifications.with(kind, enabled))
}

/** The name the settings pages use for the immutable preference snapshot. */
typealias AppPreferencesSnapshot = AppPreferences

/** Read one consistent typed preference snapshot from the stored switch interface. */
fun Preferences.appPreferences(): AppPreferences = AppPreferences(
    readingScale = readingScale(),
    wrapCodeBlocks = wrapCodeBlocks(),
    typewriterStreaming = typewriterStreaming(),
    expandThinkingByDefault = expandThinkingByDefault(),
    accentTint = accentTint(),
    holdToDictateEnabled = holdToDictateEnabled(),
    dictationAutoSend = dictationAutoSend(),
    scrollDismissesKeyboard = scrollDismissesKeyboard(),
    autoFocusComposerOnOpen = autoFocusComposerOnOpen(),
    swipeToOpenDrawers = swipeToOpenDrawers(),
    notifications = NotificationPreferences(
        turnFinished = notifyCompleted(),
        turnInterrupted = notifyInterrupted(),
        question = notifyQuestions(),
        approval = notifyApprovals(),
    ),
    mutedEngines = AgentNotificationPreferences(mutedEngines()).mutedEngines,
    contentFilter = NotificationContentFilter(
        mode = notificationFilterMode(),
        mutedKeywords = NotificationContentFilter.normalizeKeywords(mutedKeywords()),
    ),
)
