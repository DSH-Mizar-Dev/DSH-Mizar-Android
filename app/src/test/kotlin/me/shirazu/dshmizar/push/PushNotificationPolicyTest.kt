package me.shirazu.dshmizar.push

import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.NotificationContentFilter
import me.shirazu.dshmizar.domain.NotificationContentFilterMode
import me.shirazu.dshmizar.domain.NotificationKind
import me.shirazu.dshmizar.domain.NotificationPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local notification silence: kind switches, per-agent mute (payload engine or
 * session-id prefix) and keyword filtering all run before a notification is shown,
 * for both the v1 Android envelope and the relay's legacy wire.
 */
class PushNotificationPolicyTest {

    private fun alert(
        kind: AndroidPushEvent.Alert.Kind = AndroidPushEvent.Alert.Kind.APPROVAL,
        reason: AndroidPushEvent.Alert.TurnReason? = null,
        title: String = "Approval needed",
        body: String = "Run the command?",
        sessionId: String? = "codex:session-1",
        engine: String? = null,
    ) = AndroidPushEvent.AlertEvent(
        hostId = "host-1",
        deviceId = "device-1",
        eventId = "event-1",
        sentAtMillis = 1_000,
        revision = null,
        kind = kind,
        title = title,
        body = body,
        sessionId = sessionId,
        requestId = if (kind == AndroidPushEvent.Alert.Kind.APPROVAL) "request-1" else null,
        callId = if (kind == AndroidPushEvent.Alert.Kind.QUESTION) "call-1" else null,
        reason = reason,
        engine = engine,
    )

    private fun keywordFilter(vararg words: String) = AppPreferences(
        contentFilter = NotificationContentFilter(
            mode = NotificationContentFilterMode.MUTE_KEYWORDS,
            mutedKeywords = words.toList(),
        ),
    )

    @Test
    fun `defaults allow every alert kind`() {
        assertTrue(PushNotificationPolicy.allows(AppPreferences(), alert()))
        assertTrue(
            PushNotificationPolicy.allows(
                AppPreferences(),
                alert(kind = AndroidPushEvent.Alert.Kind.TURN_COMPLETE, reason = AndroidPushEvent.Alert.TurnReason.COMPLETED),
            ),
        )
    }

    @Test
    fun `muted kind switches suppress only their own alerts`() {
        val approvalOff = AppPreferences(
            notifications = NotificationPreferences(approval = false),
        )
        assertFalse(PushNotificationPolicy.allows(approvalOff, alert()))
        assertTrue(
            PushNotificationPolicy.allows(
                approvalOff,
                alert(kind = AndroidPushEvent.Alert.Kind.QUESTION, title = "Question"),
            ),
        )

        val completedOff = AppPreferences(
            notifications = NotificationPreferences(turnFinished = false),
        )
        val completed = alert(
            kind = AndroidPushEvent.Alert.Kind.TURN_COMPLETE,
            reason = AndroidPushEvent.Alert.TurnReason.COMPLETED,
            title = "Task finished",
        )
        val interrupted = completed.copy(
            reason = AndroidPushEvent.Alert.TurnReason.INTERRUPTED,
            title = "Task failed",
        )
        assertFalse(PushNotificationPolicy.allows(completedOff, completed))
        assertTrue(PushNotificationPolicy.allows(completedOff, interrupted))

        val interruptedOff = AppPreferences(
            notifications = NotificationPreferences(turnInterrupted = false),
        )
        assertTrue(PushNotificationPolicy.allows(interruptedOff, completed))
        assertFalse(PushNotificationPolicy.allows(interruptedOff, interrupted))
    }

    @Test
    fun `alert kind is inferred from title when reason is absent`() {
        val event = alert(
            kind = AndroidPushEvent.Alert.Kind.TURN_COMPLETE,
            reason = null,
            title = "任务出错",
        )
        assertEquals(NotificationKind.TURN_INTERRUPTED, PushNotificationPolicy.kindOf(event))
        val interruptedOff = AppPreferences(
            notifications = NotificationPreferences(turnInterrupted = false),
        )
        assertFalse(PushNotificationPolicy.allows(interruptedOff, event))
    }

    @Test
    fun `muted engine suppresses v1 alerts by session prefix or explicit payload engine`() {
        val prefs = AppPreferences(mutedEngines = setOf("codex"))
        assertFalse(PushNotificationPolicy.allows(prefs, alert(sessionId = "codex:s1")))
        assertTrue(PushNotificationPolicy.allows(prefs, alert(sessionId = "claude:s1")))
        assertTrue(PushNotificationPolicy.allows(prefs, alert(sessionId = null)))
        // Explicit engine wins over the session prefix, matching iOS.
        assertTrue(PushNotificationPolicy.allows(prefs, alert(sessionId = "codex:s1", engine = "claude")))
        assertFalse(PushNotificationPolicy.allows(prefs, alert(sessionId = "claude:s1", engine = "codex")))
    }

    @Test
    fun `keyword filter matches case-insensitively over title and body`() {
        val prefs = keywordFilter(" Deploy ")
        assertFalse(
            PushNotificationPolicy.allows(
                prefs,
                alert(title = "Deploy finished", body = "All green", sessionId = "dsh:1"),
            ),
        )
        assertFalse(
            PushNotificationPolicy.allows(
                prefs,
                alert(title = "Task finished", body = "ready to DEPLOY", sessionId = "dsh:1"),
            ),
        )
        assertTrue(
            PushNotificationPolicy.allows(
                prefs,
                alert(title = "Task finished", body = "All green", sessionId = "dsh:1"),
            ),
        )
    }

    @Test
    fun `keyword filter handles Chinese and internal whitespace`() {
        val prefs = keywordFilter("部署", "  API Key  ", "   ")
        assertFalse(
            PushNotificationPolicy.allows(
                prefs,
                alert(title = "任务完成", body = "部署已完成", sessionId = "dsh:1"),
            ),
        )
        assertFalse(
            PushNotificationPolicy.allowsLegacy(
                preferences = prefs,
                title = "Done",
                body = "The API KEY leaked",
                sessionId = "dsh:1",
                kindWire = "turn-complete",
            ),
        )
        assertTrue(
            PushNotificationPolicy.allowsLegacy(
                preferences = prefs,
                title = "任务完成",
                body = "全部测试通过",
                sessionId = "dsh:1",
                kindWire = "turn-complete",
            ),
        )
    }

    @Test
    fun `legacy wire applies kind switches engine mute and content filter`() {
        val prefs = keywordFilter("secret").copy(
            mutedEngines = setOf("codex"),
            notifications = NotificationPreferences(approval = false),
        )
        // Approval switched off on the legacy wire.
        assertFalse(
            PushNotificationPolicy.allowsLegacy(
                preferences = prefs,
                title = "Approval needed",
                body = "Run?",
                sessionId = "claude:s1",
                kindWire = "approval",
            ),
        )
        // Codex session muted.
        assertFalse(
            PushNotificationPolicy.allowsLegacy(
                preferences = prefs,
                title = "Question",
                body = "Pick one",
                sessionId = "codex:s1",
                kindWire = "question",
            ),
        )
        // Keyword in the body.
        assertFalse(
            PushNotificationPolicy.allowsLegacy(
                preferences = prefs,
                title = "Question",
                body = "The SECRET is ready",
                sessionId = "claude:s1",
                kindWire = "question",
            ),
        )
        // Explicit engine can un-mute a prefixed session, like iOS.
        assertTrue(
            PushNotificationPolicy.allowsLegacy(
                preferences = prefs,
                title = "Question",
                body = "Pick one",
                sessionId = "codex:s1",
                kindWire = "question",
                explicitEngine = "claude",
            ),
        )
        // Unknown kind is presented (subject to the other filters).
        assertTrue(
            PushNotificationPolicy.allowsLegacy(
                preferences = AppPreferences(),
                title = "New thing",
                body = "From a newer host",
                sessionId = "dsh:1",
                kindWire = "future-kind",
            ),
        )
        // Interrupted wording on turn_end is suppressed when only interrupted is off.
        val interruptedOff = AppPreferences(
            notifications = NotificationPreferences(turnInterrupted = false),
        )
        assertFalse(
            PushNotificationPolicy.allowsLegacy(
                preferences = interruptedOff,
                title = "Task failed",
                body = "boom",
                sessionId = "dsh:1",
                kindWire = "turn-complete",
            ),
        )
        assertTrue(
            PushNotificationPolicy.allowsLegacy(
                preferences = interruptedOff,
                title = "Task finished",
                body = "done",
                sessionId = "dsh:1",
                kindWire = "turn-complete",
            ),
        )
    }
}
