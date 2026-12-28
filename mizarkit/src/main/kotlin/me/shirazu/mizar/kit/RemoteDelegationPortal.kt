package me.shirazu.mizar.kit

import java.util.Locale

/**
 * Where an AGI Mizar Remote hop should land.
 *
 * Ported from iOS `DSH-Mizar/App/RemoteDelegationPortal.swift`. The decision is
 * pure: the same inputs always pick the same hop, and the caller is the only
 * thing that opens a host, an engine or a session. A second connection state
 * machine here would race the one the rest of the app already trusts.
 */

/** One side of a delegation hop, caller or callee. */
data class RemoteDelegationEndpoint(
    val hostId: String?,
    val hostName: String,
    val engine: String,
    val sessionId: String,
    val archived: Boolean,
)

/** What the caller should do with a hop. It does not open anything itself. */
sealed interface RemoteDelegationDecision {
    /** Already on this host and engine. Select the session, archived or not. */
    data class SelectSession(
        val sessionId: String,
        val archived: Boolean,
    ) : RemoteDelegationDecision

    /** This host, a different engine. */
    data class SwitchEngine(
        val engine: String,
        val sessionId: String,
        val archived: Boolean,
    ) : RemoteDelegationDecision

    /** A different host that can be reached. */
    data class SwitchHost(
        val hostId: String,
        val engine: String,
        val sessionId: String,
        val archived: Boolean,
    ) : RemoteDelegationDecision

    /** A different host is offline and this phone already has the transcript. */
    data class OpenOfflineCache(
        val hostId: String,
        val engine: String,
        val sessionId: String,
        val hostName: String,
    ) : RemoteDelegationDecision

    /** A different host is offline and there is nothing local to open. Stay. */
    data class StayOffline(
        val hostName: String,
    ) : RemoteDelegationDecision
}

/** The hop rules shared by the caller arrow and the return arrow. */
object RemoteDelegationPortal {

    /** The endpoint a caller-side delegation target points at. */
    fun endpoint(target: DelegationTarget): RemoteDelegationEndpoint =
        RemoteDelegationEndpoint(
            hostId = blankToNil(target.targetHostId),
            hostName = target.targetHostName,
            engine = target.targetEngine,
            sessionId = target.targetSessionId,
            archived = target.archived,
        )

    /** The endpoint a delegated session's provenance points back at. Archived is never inferred. */
    fun endpoint(provenance: DelegationProvenance): RemoteDelegationEndpoint =
        RemoteDelegationEndpoint(
            hostId = blankToNil(provenance.callerHostId),
            hostName = provenance.callerHostName,
            engine = provenance.callerEngine,
            sessionId = provenance.callerSessionId,
            archived = false,
        )

    /**
     * Pick the hop.
     *
     * A missing destination host means "this machine". Offline and the cache only
     * matter once the host id is a different computer: an archived session on the
     * computer already open is still opened by its id.
     */
    fun decide(
        currentHostId: String?,
        currentEngine: String,
        destination: RemoteDelegationEndpoint,
        hostOnline: Boolean,
        cacheAvailable: Boolean,
    ): RemoteDelegationDecision {
        var resolved = destination
        val resolvedEngine = destination.engine.trim()
        if (resolvedEngine.isEmpty()) {
            resolved = resolved.copy(engine = currentEngine)
        }
        val currentHost = blankToNil(currentHostId)
        val destinationHost = blankToNil(resolved.hostId)
        val sameHost = destinationHost == null || destinationHost == currentHost
        if (sameHost) {
            if (sameEngine(resolved.engine, currentEngine)) {
                return RemoteDelegationDecision.SelectSession(
                    sessionId = resolved.sessionId,
                    archived = resolved.archived,
                )
            }
            return RemoteDelegationDecision.SwitchEngine(
                engine = resolved.engine,
                sessionId = resolved.sessionId,
                archived = resolved.archived,
            )
        }
        val hostId = destinationHost ?: ""
        val hostName = displayName(resolved)
        if (hostOnline) {
            return RemoteDelegationDecision.SwitchHost(
                hostId = hostId,
                engine = resolved.engine,
                sessionId = resolved.sessionId,
                archived = resolved.archived,
            )
        }
        if (cacheAvailable) {
            return RemoteDelegationDecision.OpenOfflineCache(
                hostId = hostId,
                engine = resolved.engine,
                sessionId = resolved.sessionId,
                hostName = hostName,
            )
        }
        return RemoteDelegationDecision.StayOffline(hostName = hostName)
    }

    /** Case-insensitive, whitespace-trimmed engine comparison; empty never matches. */
    fun sameEngine(lhs: String, rhs: String): Boolean {
        val left = lhs.trim().lowercase(Locale.ROOT)
        val right = rhs.trim().lowercase(Locale.ROOT)
        return left.isNotEmpty() && left == right
    }

    /** The route word on the detail card: this device, the LAN, or a remote link. */
    fun routeTitle(route: String, languageTag: String? = null): String {
        val chinese = isChinese(languageTag)
        return when (route) {
            "local" -> if (chinese) "本机" else "On this device"
            "lan" -> if (chinese) "局域网" else "Local network"
            "wan" -> if (chinese) "远端" else "Remote"
            else -> {
                val trimmed = route.trim()
                if (trimmed.isEmpty()) {
                    if (chinese) "远端" else "Remote"
                } else {
                    trimmed
                }
            }
        }
    }

    /** The display title of an engine wire name; unknown names stay as the host sent them. */
    fun engineTitle(raw: String): String {
        val key = raw.trim().lowercase(Locale.ROOT)
        return engineTitles[key] ?: raw
    }

    /** The one line in the peek capsule. */
    fun peekLine(provenance: DelegationProvenance, languageTag: String? = null): String {
        val chinese = isChinese(languageTag)
        if (provenance.route == "local") {
            val engine = engineTitle(provenance.callerEngine)
            return if (chinese) {
                "Remote 子代理 · 来自本机 $engine"
            } else {
                "Remote Subagent · from this device's $engine"
            }
        }
        val name = provenance.callerHostName.trim()
        val host = if (name.isEmpty()) engineTitle(provenance.callerEngine) else name
        return if (chinese) {
            "Remote 子代理 · 来自 $host"
        } else {
            "Remote Subagent · from $host"
        }
    }

    /** The transient notice when the destination host is offline and nothing is cached. */
    fun offlineNotice(hostName: String, languageTag: String? = null): String =
        if (isChinese(languageTag)) {
            "目标主机 $hostName 当前离线"
        } else {
            "Target host $hostName is currently offline"
        }

    /** The notice when an offline cached transcript is shown read-only. */
    fun offlineCacheNotice(hostName: String, languageTag: String? = null): String =
        if (isChinese(languageTag)) {
            "已打开本地缓存。$hostName 当前离线，此会话为只读。"
        } else {
            "Showing a saved copy. $hostName is offline."
        }

    private val engineTitles: Map<String, String> = mapOf(
        "dsh" to "DSH",
        "claude" to "Claude Code",
        "codex" to "Codex",
        "opencode" to "OpenCode",
        "grok" to "Grok",
        "antigravity" to "Antigravity CLI",
    )

    private fun displayName(destination: RemoteDelegationEndpoint): String {
        val name = destination.hostName.trim()
        if (name.isNotEmpty()) return name
        return blankToNil(destination.hostId) ?: ""
    }

    private fun blankToNil(value: String?): String? {
        val trimmed = value?.trim() ?: return null
        return trimmed.ifEmpty { null }
    }

    private fun isChinese(languageTag: String?): Boolean {
        val tag = languageTag ?: Locale.getDefault().toLanguageTag()
        return MizarClientLocale.wireCode(tag) == "zh"
    }
}
