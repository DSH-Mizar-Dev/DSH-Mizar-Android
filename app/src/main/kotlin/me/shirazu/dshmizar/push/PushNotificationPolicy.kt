package me.shirazu.dshmizar.push

import me.shirazu.dshmizar.domain.AgentNotificationPreferences
import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.NotificationKind

/**
 * Pure presentation policy shared by the v1 router, the legacy FCM path and the
 * notification renderers. Local suppression mirrors iOS `PushController`:
 *
 *  - the kind switch (approval / question / finished / interrupted),
 *  - the per-agent switch, with the engine read from the payload or session prefix,
 *  - the content filter (muted keywords over title and body).
 *
 * Unknown kinds are presented, matching iOS `NotificationKind.classify`.
 */
object PushNotificationPolicy {

    fun kindOf(event: AndroidPushEvent.AlertEvent): NotificationKind = when (event.kind) {
        AndroidPushEvent.Alert.Kind.APPROVAL -> NotificationKind.APPROVAL
        AndroidPushEvent.Alert.Kind.QUESTION -> NotificationKind.QUESTION
        AndroidPushEvent.Alert.Kind.TURN_COMPLETE -> when (event.reason) {
            AndroidPushEvent.Alert.TurnReason.COMPLETED -> NotificationKind.TURN_FINISHED
            AndroidPushEvent.Alert.TurnReason.INTERRUPTED -> NotificationKind.TURN_INTERRUPTED
            null -> NotificationKind.classify("turn-complete", event.title, null)
                ?: NotificationKind.TURN_FINISHED
        }
    }

    fun engineOf(event: AndroidPushEvent.AlertEvent): String =
        AgentNotificationPreferences.extractEngine(event.sessionId, event.engine)

    fun allows(preferences: AppPreferences, event: AndroidPushEvent.AlertEvent): Boolean =
        preferences.shouldPresentNotification(
            kind = kindOf(event),
            engine = engineOf(event),
            title = event.title,
            body = event.body,
        )

    /** Same decision for the relay's legacy notification+data wire. */
    fun allowsLegacy(
        preferences: AppPreferences,
        title: String,
        body: String,
        sessionId: String?,
        kindWire: String?,
        reasonWire: String? = null,
        explicitEngine: String? = null,
    ): Boolean = preferences.shouldPresentNotification(
        kind = NotificationKind.classify(kindWire, title, reasonWire),
        engine = AgentNotificationPreferences.extractEngine(sessionId, explicitEngine),
        title = title,
        body = body,
    )

    /** Same decision for locally generated notices (engine + content filter). */
    fun allowsLocal(
        preferences: AppPreferences,
        title: String,
        body: String,
        sessionId: String?,
        kind: NotificationKind? = null,
        explicitEngine: String? = null,
    ): Boolean = preferences.shouldPresentNotification(
        kind = kind,
        engine = AgentNotificationPreferences.extractEngine(sessionId, explicitEngine),
        title = title,
        body = body,
    )
}
