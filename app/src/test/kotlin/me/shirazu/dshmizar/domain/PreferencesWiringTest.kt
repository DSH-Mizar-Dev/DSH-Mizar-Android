package me.shirazu.dshmizar.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import me.shirazu.dshmizar.UiState
import me.shirazu.dshmizar.push.PushRegistrationPayload
import me.shirazu.dshmizar.store.PreferenceKeyValueStore
import me.shirazu.dshmizar.store.PreferencesStore
import me.shirazu.dshmizar.ui.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The AppViewModel-facing seams of the preference framework, without Android:
 * the first UiState and the typed snapshot read the same store, `push.register`
 * gets the active engine's effective mute list, and the pure reading/accent
 * mappings stay pinned.
 */
class PreferencesWiringTest {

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

    private fun mutedKinds(payload: JsonObject): List<String>? =
        payload["mutedKinds"]?.jsonArray?.map { it.jsonPrimitive.content }

    @Test
    fun `initial UiState and appPreferences snapshot agree on one store`() {
        val preferences = MemoryKeyValueStore(
            mutableMapOf(
                "reading-scale" to "large",
                "wrap-code-blocks" to true,
                "accent-tint" to "coral",
                "notify-muted-engines" to """["codex"]""",
                "notify-filter-mode" to "mute_keywords",
                "notify-muted-keywords" to """["Deploy"]""",
            ),
        )
        val legacy = MemoryKeyValueStore(
            mutableMapOf(
                "theme" to "dark",
                "quiet" to true,
                "lan-first" to true,
                "notify-approvals" to false,
            ),
        )
        val store = PreferencesStore(preferences, legacy)

        val initial = storedPreferences(store, null)
        assertEquals(ThemeMode.DARK, initial.themeMode)
        assertTrue(initial.quietHours)
        assertTrue(initial.localNetworkFirst)
        assertFalse(initial.notifyApprovals)
        assertTrue(initial.notifyInterrupted)

        val coordinator = PreferencesCoordinator(
            FlowStateStore(MutableStateFlow(UiState())),
            store,
        )
        val snapshot = coordinator.appPreferences.value
        assertEquals(ReadingScale.LARGE, snapshot.readingScale)
        assertTrue(snapshot.wrapCodeBlocks)
        assertEquals(AccentTint.CORAL, snapshot.accentTint)
        assertEquals(setOf("codex"), snapshot.mutedEngines)
        assertEquals(NotificationContentFilterMode.MUTE_KEYWORDS, snapshot.contentFilter.mode)
        assertEquals(listOf("Deploy"), snapshot.contentFilter.mutedKeywords)
        assertFalse(snapshot.notifications.approval)
        assertEquals(listOf("approval"), coordinator.effectiveMutedKinds("claude"))
        assertEquals(
            listOf("approval", "question", "turn_end"),
            coordinator.effectiveMutedKinds("codex"),
        )
    }

    @Test
    fun `push registration resolves active engine from catalog then welcome then dsh`() {
        val codex = AgentCatalog(current = AgentTarget(AgentEngine.CODEX))
        assertEquals("codex", pushRegistrationEngine(codex, "claude"))
        assertEquals("claude", pushRegistrationEngine(AgentCatalog(), "claude"))
        assertEquals("dsh", pushRegistrationEngine(AgentCatalog(), null))
    }

    @Test
    fun `push registration payload follows coordinator mutes for the active engine`() {
        val store = PreferencesStore(MemoryKeyValueStore(), MemoryKeyValueStore())
        val coordinator = PreferencesCoordinator(
            FlowStateStore(MutableStateFlow(UiState())),
            store,
        )
        val codexCatalog = AgentCatalog(current = AgentTarget(AgentEngine.CODEX))
        val codex = pushRegistrationEngine(codexCatalog, null)

        fun payloadFor(engine: String?): JsonObject = PushRegistrationPayload.build(
            token = "fcm-token",
            locale = "zh-CN",
            mutedKinds = coordinator.effectiveMutedKinds(engine),
        )

        val quiet = payloadFor(codex)
        assertEquals("fcm-token", quiet["token"]?.jsonPrimitive?.content)
        assertEquals("android", quiet["platform"]?.jsonPrimitive?.content)
        assertEquals("zh-CN", quiet["locale"]?.jsonPrimitive?.content)
        assertEquals("1", quiet["androidPushVersion"]?.jsonPrimitive?.content)
        assertFalse("nothing muted leaves the key out", quiet.containsKey("mutedKinds"))

        coordinator.setNotifyApprovals(false)
        assertEquals(listOf("approval"), mutedKinds(payloadFor(codex)))

        coordinator.setEngineMuted("codex", true)
        assertEquals(
            listOf("approval", "question", "turn_end"),
            mutedKinds(payloadFor(codex)),
        )
        assertEquals(listOf("approval"), mutedKinds(payloadFor("claude")))

        coordinator.setEngineNotificationsEnabled("codex", true)
        assertEquals(listOf("approval"), mutedKinds(payloadFor(codex)))

        coordinator.setNotifyApprovals(true)
        assertFalse(payloadFor("claude").containsKey("mutedKinds"))
    }

    @Test
    fun `reading scale multiplies the system font scale`() {
        assertEquals(1.0f, ReadingScale.STANDARD.scaleFactor)
        assertEquals(1.12f, ReadingScale.LARGE.scaleFactor)
        assertEquals(1.25f, ReadingScale.EXTRA_LARGE.scaleFactor)
        assertEquals(1.3f, ReadingScale.STANDARD.scaledFontScale(1.3f), 0.0001f)
        assertEquals(1.456f, ReadingScale.LARGE.scaledFontScale(1.3f), 0.0001f)
        assertEquals(1.625f, ReadingScale.EXTRA_LARGE.scaledFontScale(1.3f), 0.0001f)
    }

    @Test
    fun `default accent palette keeps the original signal cyan values`() {
        val light = accentPalette(AccentTint.DEFAULT, dark = false)
        assertEquals(AccentLightArgb, light.accentArgb)
        assertEquals(AccentDarkArgb, light.inverseArgb)
        assertEquals(0xFFFFFFFFL, light.onAccentArgb)
        assertEquals(0xFFD7EEF1L, light.containerArgb)
        assertEquals(0xFF062024L, light.onContainerArgb)

        val dark = accentPalette(AccentTint.DEFAULT, dark = true)
        assertEquals(AccentDarkArgb, dark.accentArgb)
        assertEquals(AccentLightArgb, dark.inverseArgb)
        assertEquals(0xFF062024L, dark.onAccentArgb)
        assertEquals(0xFF14343BL, dark.containerArgb)
        assertEquals(0xFFCDEFF4L, dark.onContainerArgb)
    }

    @Test
    fun `non-default accent tint maps stored light and dark argb values`() {
        for (tint in AccentTint.entries.filterNot { it == AccentTint.DEFAULT }) {
            val light = accentPalette(tint, dark = false)
            assertEquals(tint.lightArgb, light.accentArgb)
            assertEquals(tint.darkArgb, light.inverseArgb)
            assertEquals(0xFFFFFFFFL, light.onAccentArgb)
            assertTrue("container is opaque", (light.containerArgb ushr 24) == 0xFFL)
            assertNotEquals(tint.lightArgb, light.containerArgb)

            val dark = accentPalette(tint, dark = true)
            assertEquals(tint.darkArgb, dark.accentArgb)
            assertEquals(tint.lightArgb, dark.inverseArgb)
            assertEquals(0xFF062024L, dark.onAccentArgb)
            assertTrue("container is opaque", (dark.containerArgb ushr 24) == 0xFFL)
            assertNotEquals(tint.darkArgb, dark.containerArgb)
        }
    }

    private companion object {
        const val AccentLightArgb = 0xFF0E7C86L
        const val AccentDarkArgb = 0xFF57D7E3L
    }
}
