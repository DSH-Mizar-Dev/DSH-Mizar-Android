package me.shirazu.dshmizar.push

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.NotificationPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `push.register` payload construction: the base fields stay as they were, and
 * `mutedKinds` carries the host's accepted wire names (`approval`, `question`,
 * `turn_end`) only when something is muted.
 */
class PushRegistrationPayloadTest {

    private fun mutedKinds(payload: kotlinx.serialization.json.JsonObject): List<String>? =
        payload["mutedKinds"]?.jsonArray?.map { it.jsonPrimitive.content }

    @Test
    fun `base payload keeps token platform locale and version`() {
        val payload = PushRegistrationPayload.build(token = "fcm-token", locale = "zh-CN")

        assertEquals("fcm-token", payload["token"]?.jsonPrimitive?.content)
        assertEquals("android", payload["platform"]?.jsonPrimitive?.content)
        assertEquals("zh-CN", payload["locale"]?.jsonPrimitive?.content)
        assertEquals("1", payload["androidPushVersion"]?.jsonPrimitive?.content)
        assertFalse("empty mutes omit the key entirely", payload.containsKey("mutedKinds"))
    }

    @Test
    fun `nonempty muted kinds are sorted deduped and narrowed to host names`() {
        val payload = PushRegistrationPayload.build(
            token = "fcm-token",
            locale = "en-US",
            mutedKinds = listOf(" turn_end ", "approval", "approval", "invented", "", "   ", "question"),
        )

        assertEquals(listOf("approval", "question", "turn_end"), mutedKinds(payload))
        assertEquals(
            listOf("approval", "question", "turn_end"),
            NotificationPreferences.ALL_WIRE_KINDS,
        )
    }

    @Test
    fun `only invented muted kinds still omit the key`() {
        val payload = PushRegistrationPayload.build(
            token = "fcm-token",
            locale = "en-US",
            mutedKinds = listOf("turn-finished", "turn-interrupted", "invented", " "),
        )
        assertFalse(payload.containsKey("mutedKinds"))
    }

    @Test
    fun `four kind switches map to payload muted kinds like iOS`() {
        fun payloadFor(notifications: NotificationPreferences) =
            PushRegistrationPayload.build(
                token = "t",
                locale = "en",
                preferences = AppPreferences(notifications = notifications),
            )

        assertFalse(payloadFor(NotificationPreferences()).containsKey("mutedKinds"))
        assertEquals(listOf("approval"), mutedKinds(payloadFor(NotificationPreferences(approval = false))))
        assertEquals(listOf("question"), mutedKinds(payloadFor(NotificationPreferences(question = false))))
        assertFalse(
            "completed off alone has no host wire name",
            payloadFor(NotificationPreferences(turnFinished = false)).containsKey("mutedKinds"),
        )
        assertFalse(
            "interrupted off alone has no host wire name",
            payloadFor(NotificationPreferences(turnInterrupted = false)).containsKey("mutedKinds"),
        )
        assertEquals(
            listOf("turn_end"),
            mutedKinds(payloadFor(NotificationPreferences(turnFinished = false, turnInterrupted = false))),
        )
        assertEquals(
            listOf("approval", "question", "turn_end"),
            mutedKinds(
                payloadFor(
                    NotificationPreferences(
                        turnFinished = false,
                        turnInterrupted = false,
                        question = false,
                        approval = false,
                    ),
                ),
            ),
        )
    }

    @Test
    fun `muted active engine mutes every wire kind`() {
        val preferences = AppPreferences(
            notifications = NotificationPreferences(approval = false),
            mutedEngines = setOf("codex"),
        )
        val codex = PushRegistrationPayload.build("t", "en", preferences, activeEngine = "codex")
        assertEquals(listOf("approval", "question", "turn_end"), mutedKinds(codex))

        val claude = PushRegistrationPayload.build("t", "en", preferences, activeEngine = "claude")
        assertEquals(listOf("approval"), mutedKinds(claude))

        val noEngine = PushRegistrationPayload.build("t", "en", preferences, activeEngine = null)
        assertEquals(listOf("approval"), mutedKinds(noEngine))
    }

    @Test
    fun `payload is valid JSON with an array mutedKinds`() {
        val payload = PushRegistrationPayload.build("t", "en", listOf("question"))
        val array = payload["mutedKinds"] as JsonArray
        assertTrue(array.single() is JsonPrimitive)
        assertEquals("question", array.single().jsonPrimitive.content)
        assertEquals("""{"token":"t","platform":"android","locale":"en","androidPushVersion":1,"mutedKinds":["question"]}""", payload.toString())
    }
}
