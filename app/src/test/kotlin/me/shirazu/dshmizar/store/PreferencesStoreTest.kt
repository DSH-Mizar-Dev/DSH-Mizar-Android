package me.shirazu.dshmizar.store

import me.shirazu.dshmizar.domain.AccentTint
import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.NotificationContentFilterMode
import me.shirazu.dshmizar.domain.ReadingScale
import me.shirazu.dshmizar.domain.appPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The typed preferences store: iOS defaults, legacy-key compatibility, the
 * slow-typewriter migration, unknown-value degradation and a persistence round trip.
 */
class PreferencesStoreTest {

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

    private class Fixture(
        val preferences: MemoryKeyValueStore = MemoryKeyValueStore(),
        val legacy: MemoryKeyValueStore = MemoryKeyValueStore(),
    ) {
        val store = PreferencesStore(preferences, legacy)
        val snapshot get() = store.appPreferences()
    }

    @Test
    fun `fresh install defaults match iOS MizarSettings and legacy Android keys`() {
        val f = Fixture()
        assertEquals(AppPreferences(), f.snapshot)
        assertEquals("system", f.store.themeMode())
        assertFalse(f.store.quietHours())
        assertFalse(f.store.localNetworkFirst())
        assertTrue(f.store.notifyCompleted())
        assertTrue(f.store.notifyInterrupted())
        assertTrue(f.store.notifyQuestions())
        assertTrue(f.store.notifyApprovals())
        assertTrue(f.store.hapticsEnabled())
        assertFalse(f.store.slowTypewriter())
        assertFalse(f.store.steerByDefault())
    }

    @Test
    fun `legacy keys are read and written in the activity store spelling`() {
        val legacy = MemoryKeyValueStore(
            mutableMapOf(
                "theme" to "dark",
                "quiet" to true,
                "lan-first" to true,
                "notify-completed" to false,
                "notify-interrupted" to true,
                "notify-questions" to false,
                "notify-approvals" to true,
                "haptics" to false,
                "steer-by-default" to true,
            ),
        )
        val f = Fixture(legacy = legacy)

        assertEquals("dark", f.store.themeMode())
        assertTrue(f.store.quietHours())
        assertTrue(f.store.localNetworkFirst())
        assertFalse(f.store.notifyCompleted())
        assertTrue(f.store.notifyInterrupted())
        assertFalse(f.store.notifyQuestions())
        assertTrue(f.store.notifyApprovals())
        assertFalse(f.store.hapticsEnabled())
        assertTrue(f.store.steerByDefault())
        assertEquals(
            listOf("question"),
            f.snapshot.mutedKinds,
        )

        f.store.setThemeMode("light")
        f.store.setQuietHours(false)
        f.store.setNotifyApprovals(false)
        f.store.setHapticsEnabled(true)
        f.store.setSteerByDefault(false)
        assertEquals("light", legacy.values["theme"])
        assertEquals(false, legacy.values["quiet"])
        assertEquals(false, legacy.values["notify-approvals"])
        assertEquals(true, legacy.values["haptics"])
        assertEquals(false, legacy.values["steer-by-default"])
        // Legacy keys stay in the legacy store, never duplicated into the new file.
        assertFalse(f.preferences.values.containsKey("theme"))
    }

    @Test
    fun `old slow typewriter key migrates into explicit typewriter streaming`() {
        val legacy = MemoryKeyValueStore(mutableMapOf("slow-typewriter" to true))
        val preferences = MemoryKeyValueStore()
        val f = Fixture(preferences = preferences, legacy = legacy)

        assertTrue("old build used the typewriter", f.store.typewriterStreaming())
        assertTrue("the slow diagnostic survives the migration", f.store.slowTypewriter())
        assertEquals(true, preferences.values["typewriter-streaming"])

        f.store.setTypewriterStreaming(false)
        assertFalse(f.store.typewriterStreaming())
        assertFalse("streaming off clears the slow diagnostic", f.store.slowTypewriter())
        assertEquals(false, legacy.values["slow-typewriter"])

        f.store.setSlowTypewriter(true)
        assertTrue("slow diagnostic implies streaming is on again", f.store.typewriterStreaming())
        assertTrue(f.store.slowTypewriter())
        assertEquals(true, preferences.values["typewriter-streaming"])
    }

    @Test
    fun `a stale slow flag cannot override an explicit streaming off`() {
        val preferences = MemoryKeyValueStore(mutableMapOf("typewriter-streaming" to false))
        val legacy = MemoryKeyValueStore(mutableMapOf("slow-typewriter" to true))
        val f = Fixture(preferences = preferences, legacy = legacy)

        assertFalse(f.store.typewriterStreaming())
        assertFalse(f.store.slowTypewriter())
        assertEquals("migration cleans the stale legacy flag", false, legacy.values["slow-typewriter"])
    }

    @Test
    fun `unknown values degrade to defaults without failing startup`() {
        val preferences = MemoryKeyValueStore(
            mutableMapOf(
                "reading-scale" to "giant",
                "wrap-code-blocks" to "not-a-boolean",
                "typewriter-streaming" to "not-a-boolean",
                "accent-tint" to "neon",
                "hold-to-dictate-enabled" to 42,
                "notify-filter-mode" to "invented",
                "notify-muted-engines" to "{not json",
                "notify-muted-keywords" to "{not json",
            ),
        )
        val f = Fixture(preferences = preferences)

        assertEquals(ReadingScale.STANDARD, f.store.readingScale())
        assertFalse(f.store.wrapCodeBlocks())
        assertTrue(f.store.typewriterStreaming())
        assertEquals(AccentTint.DEFAULT, f.store.accentTint())
        assertTrue(f.store.holdToDictateEnabled())
        assertEquals(NotificationContentFilterMode.ALLOW_ALL, f.store.notificationFilterMode())
        assertTrue(f.store.mutedEngines().isEmpty())
        assertTrue(f.store.mutedKeywords().isEmpty())
    }

    @Test
    fun `stored engine names and keywords are normalized and unknown engines dropped`() {
        val preferences = MemoryKeyValueStore(
            mutableMapOf(
                "notify-muted-engines" to """["codex","future-agent"," CODEX ",""]""",
                "notify-muted-keywords" to """["  Deploy ","","deploy"," 部署 "]""",
            ),
        )
        val f = Fixture(preferences = preferences)

        assertEquals(setOf("codex"), f.store.mutedEngines())
        assertEquals(listOf("Deploy", "部署"), f.store.mutedKeywords())
    }

    @Test
    fun `new preference values round-trip across a fresh store`() {
        val preferences = MemoryKeyValueStore()
        val legacy = MemoryKeyValueStore()
        val first = PreferencesStore(preferences, legacy)

        first.setReadingScale(ReadingScale.EXTRA_LARGE)
        first.setWrapCodeBlocks(true)
        first.setTypewriterStreaming(false)
        first.setExpandThinkingByDefault(true)
        first.setAccentTint(AccentTint.CORAL)
        first.setHoldToDictateEnabled(false)
        first.setDictationAutoSend(true)
        first.setScrollDismissesKeyboard(false)
        first.setAutoFocusComposerOnOpen(true)
        first.setSwipeToOpenDrawers(false)
        first.setMutedEngines(setOf("GROK", "codex", "future-agent"))
        first.setNotificationFilterMode(NotificationContentFilterMode.MUTE_KEYWORDS)
        first.setMutedKeywords(listOf("  Deploy ", "deploy", "部署"))
        first.setNotifyCompleted(false)
        first.setNotifyInterrupted(false)
        first.setNotifyQuestions(false)
        first.setNotifyApprovals(false)

        // Same backing map, fresh store instance: the next launch reads it back.
        val second = PreferencesStore(preferences, legacy)
        assertEquals(ReadingScale.EXTRA_LARGE, second.readingScale())
        assertTrue(second.wrapCodeBlocks())
        assertFalse(second.typewriterStreaming())
        assertTrue(second.expandThinkingByDefault())
        assertEquals(AccentTint.CORAL, second.accentTint())
        assertFalse(second.holdToDictateEnabled())
        assertTrue(second.dictationAutoSend())
        assertFalse(second.scrollDismissesKeyboard())
        assertTrue(second.autoFocusComposerOnOpen())
        assertFalse(second.swipeToOpenDrawers())
        assertEquals(setOf("codex", "grok"), second.mutedEngines())
        assertEquals(NotificationContentFilterMode.MUTE_KEYWORDS, second.notificationFilterMode())
        assertEquals(listOf("Deploy", "部署"), second.mutedKeywords())
        assertEquals(
            listOf("approval", "question", "turn_end"),
            second.appPreferences().mutedKinds,
        )
        // Keys are stable strings in the new preferences file.
        assertEquals("extra_large", preferences.values["reading-scale"])
        assertEquals("coral", preferences.values["accent-tint"])
        assertEquals("mute_keywords", preferences.values["notify-filter-mode"])
    }
}
