package me.shirazu.dshmizar.domain

import kotlinx.coroutines.flow.MutableStateFlow
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.store.PreferenceKeyValueStore
import me.shirazu.dshmizar.store.PreferencesStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The coordinator keeps each new preference in the persisted store and in the
 * snapshot flow in one write, and folds the four legacy notification switches into
 * the effective `mutedKinds` mapping the push path reads.
 */
class PreferencesCoordinatorAppPreferencesTest {

    private class MemoryKeyValueStore(
        val values: MutableMap<String, Any> = mutableMapOf(),
    ) : PreferenceKeyValueStore {
        override fun getBoolean(key: String, default: Boolean): Boolean =
            values[key] as? Boolean ?: default

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }

        override fun getString(key: String): String? = values[key] as? String

        override fun putString(key: String, value: String) {
            values[key] = value
        }

        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun remove(key: String) {
            values.remove(key)
        }
    }

    private class Fixture {
        val preferences = MemoryKeyValueStore()
        val legacy = MemoryKeyValueStore()
        val store = PreferencesStore(preferences, legacy)
        val state = MutableStateFlow(UiState())
        val coordinator = PreferencesCoordinator(FlowStateStore(state), store)
    }

    @Test
    fun `initial snapshot comes from the store`() {
        val preferences = MemoryKeyValueStore(
            mutableMapOf(
                "reading-scale" to "large",
                "accent-tint" to "emerald",
                "notify-muted-engines" to """["codex"]""",
                "notify-filter-mode" to "mute_keywords",
                "notify-muted-keywords" to """["Deploy"]""",
            ),
        )
        val legacy = MemoryKeyValueStore(mutableMapOf("notify-approvals" to false))
        val store = PreferencesStore(preferences, legacy)
        val coordinator = PreferencesCoordinator(FlowStateStore(MutableStateFlow(UiState())), store)

        val snapshot = coordinator.appPreferences.value
        assertEquals(ReadingScale.LARGE, snapshot.readingScale)
        assertEquals(AccentTint.EMERALD, snapshot.accentTint)
        assertEquals(setOf("codex"), snapshot.mutedEngines)
        assertEquals(NotificationContentFilterMode.MUTE_KEYWORDS, snapshot.contentFilter.mode)
        assertEquals(listOf("Deploy"), snapshot.contentFilter.mutedKeywords)
        assertEquals(listOf("approval"), coordinator.notificationMutedKinds())
        assertEquals(listOf("approval"), coordinator.effectiveMutedKinds("claude"))
        assertEquals(
            listOf("approval", "question", "turn_end"),
            coordinator.effectiveMutedKinds("codex"),
        )
    }

    @Test
    fun `every new setter updates the snapshot and the persisted store together`() {
        val f = Fixture()

        val booleanFields = listOf(
            Triple<Boolean, (Boolean) -> Unit, Pair<() -> Boolean, () -> Boolean>>(
                true,
                { f.coordinator.setWrapCodeBlocks(it) },
                Pair({ f.coordinator.appPreferences.value.wrapCodeBlocks }, { f.store.wrapCodeBlocks() }),
            ),
            Triple(
                false,
                { f.coordinator.setTypewriterStreaming(it) },
                Pair({ f.coordinator.appPreferences.value.typewriterStreaming }, { f.store.typewriterStreaming() }),
            ),
            Triple(
                true,
                { f.coordinator.setExpandThinkingByDefault(it) },
                Pair({ f.coordinator.appPreferences.value.expandThinkingByDefault }, { f.store.expandThinkingByDefault() }),
            ),
            Triple(
                false,
                { f.coordinator.setHoldToDictateEnabled(it) },
                Pair({ f.coordinator.appPreferences.value.holdToDictateEnabled }, { f.store.holdToDictateEnabled() }),
            ),
            Triple(
                true,
                { f.coordinator.setDictationAutoSend(it) },
                Pair({ f.coordinator.appPreferences.value.dictationAutoSend }, { f.store.dictationAutoSend() }),
            ),
            Triple(
                false,
                { f.coordinator.setScrollDismissesKeyboard(it) },
                Pair({ f.coordinator.appPreferences.value.scrollDismissesKeyboard }, { f.store.scrollDismissesKeyboard() }),
            ),
            Triple(
                true,
                { f.coordinator.setAutoFocusComposerOnOpen(it) },
                Pair({ f.coordinator.appPreferences.value.autoFocusComposerOnOpen }, { f.store.autoFocusComposerOnOpen() }),
            ),
            Triple(
                false,
                { f.coordinator.setSwipeToOpenDrawers(it) },
                Pair({ f.coordinator.appPreferences.value.swipeToOpenDrawers }, { f.store.swipeToOpenDrawers() }),
            ),
        )
        for ((value, setter, readers) in booleanFields) {
            setter(value)
            assertEquals(value, readers.first())
            assertEquals(value, readers.second())
        }

        f.coordinator.setReadingScale(ReadingScale.EXTRA_LARGE)
        assertEquals(ReadingScale.EXTRA_LARGE, f.coordinator.appPreferences.value.readingScale)
        assertEquals(ReadingScale.EXTRA_LARGE, f.store.readingScale())

        f.coordinator.setAccentTint(AccentTint.GRAPHITE)
        assertEquals(AccentTint.GRAPHITE, f.coordinator.appPreferences.value.accentTint)
        assertEquals(AccentTint.GRAPHITE, f.store.accentTint())
    }

    @Test
    fun `legacy notification switches update the effective muted kinds snapshot`() {
        val f = Fixture()
        assertEquals(emptyList<String>(), f.coordinator.notificationMutedKinds())

        f.coordinator.setNotifyApprovals(false)
        assertEquals(listOf("approval"), f.coordinator.notificationMutedKinds())
        assertFalse(f.state.value.notifyApprovals)

        f.coordinator.setNotifyQuestions(false)
        assertEquals(listOf("approval", "question"), f.coordinator.notificationMutedKinds())

        f.coordinator.setNotifyCompleted(false)
        assertEquals(
            "only one turn switch off is not a wire mute",
            listOf("approval", "question"),
            f.coordinator.notificationMutedKinds(),
        )

        f.coordinator.setNotifyInterrupted(false)
        assertEquals(
            listOf("approval", "question", "turn_end"),
            f.coordinator.notificationMutedKinds(),
        )

        f.coordinator.setNotifyApprovals(true)
        f.coordinator.setNotifyQuestions(true)
        f.coordinator.setNotifyCompleted(true)
        f.coordinator.setNotifyInterrupted(true)
        assertEquals(emptyList<String>(), f.coordinator.notificationMutedKinds())
    }

    @Test
    fun `engine mute and content filter update storage and effective mutes`() {
        val f = Fixture()

        f.coordinator.setEngineNotificationsEnabled("codex", false)
        assertEquals(setOf("codex"), f.coordinator.appPreferences.value.mutedEngines)
        assertEquals(setOf("codex"), f.store.mutedEngines())
        assertFalse(f.coordinator.appPreferences.value.isAgentNotificationEnabled("codex"))
        assertEquals(
            listOf("approval", "question", "turn_end"),
            f.coordinator.effectiveMutedKinds("codex"),
        )
        assertEquals(emptyList<String>(), f.coordinator.effectiveMutedKinds("claude"))
        assertEquals(emptyList<String>(), f.coordinator.effectiveMutedKinds(null))

        f.coordinator.setEngineMuted("claude", true)
        assertEquals(setOf("codex", "claude"), f.store.mutedEngines())
        f.coordinator.setEngineNotificationsEnabled("CODEX", true)
        assertEquals(setOf("claude"), f.store.mutedEngines())

        f.coordinator.setNotificationFilterMode(NotificationContentFilterMode.MUTE_KEYWORDS)
        assertEquals(NotificationContentFilterMode.MUTE_KEYWORDS, f.store.notificationFilterMode())
        f.coordinator.addMutedKeyword("  Deploy  ")
        f.coordinator.addMutedKeyword("deploy")
        f.coordinator.addMutedKeyword("   ")
        f.coordinator.addMutedKeyword("部署")
        assertEquals(
            listOf("Deploy", "部署"),
            f.coordinator.appPreferences.value.contentFilter.mutedKeywords,
        )
        assertEquals(listOf("Deploy", "部署"), f.store.mutedKeywords())
        assertFalse(
            f.coordinator.appPreferences.value.shouldPresentNotification(
                NotificationKind.TURN_FINISHED,
                "claude",
                "Done",
                "deploy finished",
            ),
        )
        f.coordinator.removeMutedKeyword("DEPLOY")
        assertEquals(listOf("部署"), f.store.mutedKeywords())
    }

    @Test
    fun `typewriter streaming and the slow diagnostic stay consistent`() {
        val f = Fixture()

        f.coordinator.setSlowTypewriter(true)
        assertTrue(f.coordinator.appPreferences.value.typewriterStreaming)
        assertTrue(f.store.typewriterStreaming())
        assertTrue(f.store.slowTypewriter())
        assertTrue(f.state.value.slowTypewriter)

        f.coordinator.setTypewriterStreaming(false)
        assertFalse(f.coordinator.appPreferences.value.typewriterStreaming)
        assertFalse(f.store.typewriterStreaming())
        assertFalse(f.store.slowTypewriter())
        assertFalse("the legacy UiState switch is cleared too", f.state.value.slowTypewriter)
    }
}
