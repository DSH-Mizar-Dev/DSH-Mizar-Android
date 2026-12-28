package me.shirazu.mizar.kit

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The five hops a delegation arrow can take; ported from iOS `RemoteDelegationPortalTests`. */
class RemoteDelegationPortalTest {

    private fun target(
        hostId: String?,
        hostName: String = "Mac Studio",
        engine: String,
        sessionId: String = "codex:child",
        archived: Boolean = false,
    ): RemoteDelegationEndpoint = RemoteDelegationPortal.endpoint(
        DelegationTarget(
            delegationId = "dep-1",
            route = "lan",
            targetHostId = hostId,
            targetHostName = hostName,
            targetEngine = engine,
            targetSessionId = sessionId,
            archived = archived,
        ),
    )

    private fun provenance(
        hostId: String = "caller-host",
        hostName: String = "Mac Studio",
        engine: String = "codex",
        sessionId: String = "codex:parent",
        route: String = "lan",
    ): DelegationProvenance = DelegationProvenance(
        delegationId = "dep-1",
        route = route,
        callerHostId = hostId,
        callerHostName = hostName,
        callerEngine = engine,
        callerSessionId = sessionId,
    )

    @Test
    fun `endpoints map delegation target and provenance`() {
        val fromTarget = RemoteDelegationPortal.endpoint(
            DelegationTarget(
                delegationId = "d1",
                route = "wan",
                targetHostId = "  mac-mini  ",
                targetHostName = "Mac mini",
                targetEngine = "grok",
                targetSessionId = "grok:away",
                archived = true,
            ),
        )
        assertEquals(
            RemoteDelegationEndpoint(
                hostId = "mac-mini",
                hostName = "Mac mini",
                engine = "grok",
                sessionId = "grok:away",
                archived = true,
            ),
            fromTarget,
        )

        val blankTarget = target(hostId = "   ", engine = "dsh")
        assertNull(blankTarget.hostId)

        val fromProvenance = RemoteDelegationPortal.endpoint(
            DelegationProvenance(
                delegationId = "d1",
                route = "local",
                callerHostId = " ",
                callerHostName = "This Mac",
                callerEngine = "dsh",
                callerSessionId = "dsh:parent",
                callerTitle = "Parent",
                promptPreview = "do the thing",
            ),
        )
        assertEquals(
            RemoteDelegationEndpoint(
                hostId = null,
                hostName = "This Mac",
                engine = "dsh",
                sessionId = "dsh:parent",
                archived = false,
            ),
            fromProvenance,
        )
    }

    @Test
    fun `same host and engine selects the session archived or not`() {
        val archived = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-studio", engine = "Codex", archived = true),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "codex:child", archived = true),
            archived,
        )

        val blankHost = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "dsh",
            destination = target(hostId = "  ", engine = "dsh", sessionId = "dsh:here"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "dsh:here", archived = false),
            blankHost,
        )

        val missingHost = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "dsh",
            destination = target(hostId = null, engine = "dsh", sessionId = "dsh:here"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "dsh:here", archived = false),
            missingHost,
        )
    }

    @Test
    fun `same host and another engine switches the engine and ignores offline`() {
        val decision = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "dsh",
            destination = target(hostId = null, engine = "claude", sessionId = "claude:other"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SwitchEngine(
                engine = "claude",
                sessionId = "claude:other",
                archived = false,
            ),
            decision,
        )

        val archived = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-studio", engine = "grok", sessionId = "grok:old", archived = true),
            hostOnline = true,
            cacheAvailable = true,
        )
        assertEquals(
            RemoteDelegationDecision.SwitchEngine(
                engine = "grok",
                sessionId = "grok:old",
                archived = true,
            ),
            archived,
        )
    }

    @Test
    fun `sameEngine trims and ignores case but never matches empty`() {
        assertTrue(RemoteDelegationPortal.sameEngine("codex", "codex"))
        assertTrue(RemoteDelegationPortal.sameEngine(" Codex ", "codex"))
        assertTrue(RemoteDelegationPortal.sameEngine("DSH", " dsh "))
        assertTrue(RemoteDelegationPortal.sameEngine("GROK", "grok"))
        assertFalse(RemoteDelegationPortal.sameEngine("codex", "claude"))
        assertFalse(RemoteDelegationPortal.sameEngine("", ""))
        assertFalse(RemoteDelegationPortal.sameEngine("   ", "   "))
        assertFalse(RemoteDelegationPortal.sameEngine("", "dsh"))
    }

    @Test
    fun `engine whitespace and empty destination fall back to the current engine`() {
        val blankEngine = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "dsh",
            destination = target(hostId = "mac-studio", engine = "   "),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "codex:child", archived = false),
            blankEngine,
        )

        val emptyEngine = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-studio", engine = ""),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "codex:child", archived = false),
            emptyEngine,
        )

        val paddedSame = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-studio", engine = "  CODEX  "),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "codex:child", archived = false),
            paddedSame,
        )

        val paddedDifferent = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "dsh",
            destination = target(hostId = "mac-studio", engine = "  Grok  ", sessionId = "grok:child"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SwitchEngine(
                engine = "  Grok  ",
                sessionId = "grok:child",
                archived = false,
            ),
            paddedDifferent,
        )
    }

    @Test
    fun `another host that is online is a host switch`() {
        val decision = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-mini", hostName = "Mac mini", engine = "grok", sessionId = "grok:away"),
            hostOnline = true,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SwitchHost(
                hostId = "mac-mini",
                engine = "grok",
                sessionId = "grok:away",
                archived = false,
            ),
            decision,
        )

        val archived = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(
                hostId = " mac-mini ",
                hostName = "Mac mini",
                engine = "codex",
                sessionId = "codex:old",
                archived = true,
            ),
            hostOnline = true,
            cacheAvailable = true,
        )
        assertEquals(
            RemoteDelegationDecision.SwitchHost(
                hostId = "mac-mini",
                engine = "codex",
                sessionId = "codex:old",
                archived = true,
            ),
            archived,
        )
    }

    @Test
    fun `an offline host with a saved transcript opens that copy`() {
        val decision = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-mini", hostName = "Mac mini", engine = "codex"),
            hostOnline = false,
            cacheAvailable = true,
        )
        assertEquals(
            RemoteDelegationDecision.OpenOfflineCache(
                hostId = "mac-mini",
                engine = "codex",
                sessionId = "codex:child",
                hostName = "Mac mini",
            ),
            decision,
        )

        val blankHostName = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-mini", hostName = "   ", engine = "codex"),
            hostOnline = false,
            cacheAvailable = true,
        )
        assertEquals(
            RemoteDelegationDecision.OpenOfflineCache(
                hostId = "mac-mini",
                engine = "codex",
                sessionId = "codex:child",
                hostName = "mac-mini",
            ),
            blankHostName,
        )
    }

    @Test
    fun `an offline host with no saved transcript stays on this page`() {
        val named = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-mini", hostName = "Mac mini", engine = "codex"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.StayOffline(hostName = "Mac mini"), named)

        val unnamed = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-mini", hostName = "  ", engine = "codex"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.StayOffline(hostName = "mac-mini"), unnamed)

        val paddedName = RemoteDelegationPortal.decide(
            currentHostId = "mac-studio",
            currentEngine = "codex",
            destination = target(hostId = "mac-mini", hostName = "  Mac mini  ", engine = "codex"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(RemoteDelegationDecision.StayOffline(hostName = "Mac mini"), paddedName)
    }

    @Test
    fun `blank current host treats a named destination as a different computer`() {
        val online = RemoteDelegationPortal.decide(
            currentHostId = "  ",
            currentEngine = "dsh",
            destination = target(hostId = "mac-mini", hostName = "Mac mini", engine = "dsh"),
            hostOnline = true,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SwitchHost(
                hostId = "mac-mini",
                engine = "dsh",
                sessionId = "codex:child",
                archived = false,
            ),
            online,
        )

        val offline = RemoteDelegationPortal.decide(
            currentHostId = null,
            currentEngine = "dsh",
            destination = target(hostId = "mac-mini", hostName = "Mac mini", engine = "dsh"),
            hostOnline = false,
            cacheAvailable = true,
        )
        assertEquals(
            RemoteDelegationDecision.OpenOfflineCache(
                hostId = "mac-mini",
                engine = "dsh",
                sessionId = "codex:child",
                hostName = "Mac mini",
            ),
            offline,
        )

        val bothMissing = RemoteDelegationPortal.decide(
            currentHostId = "",
            currentEngine = "dsh",
            destination = target(hostId = "  ", engine = "dsh", sessionId = "dsh:local"),
            hostOnline = false,
            cacheAvailable = false,
        )
        assertEquals(
            RemoteDelegationDecision.SelectSession(sessionId = "dsh:local", archived = false),
            bothMissing,
        )
    }

    @Test
    fun `routeTitle localises known routes and falls back to the trimmed raw route`() {
        assertEquals("On this device", RemoteDelegationPortal.routeTitle("local", languageTag = "en"))
        assertEquals("Local network", RemoteDelegationPortal.routeTitle("lan", languageTag = "en"))
        assertEquals("Remote", RemoteDelegationPortal.routeTitle("wan", languageTag = "en"))
        assertEquals("本机", RemoteDelegationPortal.routeTitle("local", languageTag = "zh-Hans"))
        assertEquals("局域网", RemoteDelegationPortal.routeTitle("lan", languageTag = "zh-Hans"))
        assertEquals("远端", RemoteDelegationPortal.routeTitle("wan", languageTag = "zh-CN"))
        assertEquals("Remote", RemoteDelegationPortal.routeTitle("   ", languageTag = "en"))
        assertEquals("远端", RemoteDelegationPortal.routeTitle("", languageTag = "zh"))
        assertEquals("satellite", RemoteDelegationPortal.routeTitle("  satellite  ", languageTag = "en"))
        assertEquals("satellite", RemoteDelegationPortal.routeTitle(" satellite ", languageTag = "zh"))
    }

    @Test
    fun `engineTitle normalises known engines and leaves unknown names untouched`() {
        assertEquals("DSH", RemoteDelegationPortal.engineTitle("dsh"))
        assertEquals("Claude Code", RemoteDelegationPortal.engineTitle(" Claude "))
        assertEquals("Codex", RemoteDelegationPortal.engineTitle("CODEX"))
        assertEquals("OpenCode", RemoteDelegationPortal.engineTitle("opencode"))
        assertEquals("Grok", RemoteDelegationPortal.engineTitle("grok"))
        assertEquals("Antigravity CLI", RemoteDelegationPortal.engineTitle(" antigravity "))
        assertEquals("Future Engine", RemoteDelegationPortal.engineTitle("Future Engine"))
        assertEquals("", RemoteDelegationPortal.engineTitle(""))
    }

    @Test
    fun `peekLine uses the engine for local delegations and the host for remote ones`() {
        assertEquals(
            "Remote Subagent · from this device's DSH",
            RemoteDelegationPortal.peekLine(provenance(route = "local", engine = "dsh"), languageTag = "en"),
        )
        assertEquals(
            "Remote 子代理 · 来自本机 Claude Code",
            RemoteDelegationPortal.peekLine(provenance(route = "local", engine = "claude"), languageTag = "zh-Hans"),
        )
        assertEquals(
            "Remote Subagent · from Mac Studio",
            RemoteDelegationPortal.peekLine(provenance(route = "lan", hostName = " Mac Studio "), languageTag = "en"),
        )
        assertEquals(
            "Remote 子代理 · 来自 Mac Studio",
            RemoteDelegationPortal.peekLine(provenance(route = "wan", hostName = "Mac Studio"), languageTag = "zh"),
        )
        // A remote link with no stored host name falls back to the engine title.
        assertEquals(
            "Remote Subagent · from Codex",
            RemoteDelegationPortal.peekLine(
                provenance(route = "lan", hostName = "   ", engine = "codex"),
                languageTag = "en",
            ),
        )
        assertEquals(
            "Remote 子代理 · 来自 Grok",
            RemoteDelegationPortal.peekLine(
                provenance(route = "lan", hostName = "", engine = "GROK"),
                languageTag = "zh-Hans",
            ),
        )
    }

    @Test
    fun `offline notices carry the host name in both languages`() {
        assertEquals(
            "Target host Mac mini is currently offline",
            RemoteDelegationPortal.offlineNotice("Mac mini", languageTag = "en"),
        )
        assertEquals(
            "目标主机 Mac mini 当前离线",
            RemoteDelegationPortal.offlineNotice("Mac mini", languageTag = "zh-Hans"),
        )
        assertEquals(
            "Showing a saved copy. Mac mini is offline.",
            RemoteDelegationPortal.offlineCacheNotice("Mac mini", languageTag = "en"),
        )
        assertEquals(
            "已打开本地缓存。Mac mini 当前离线，此会话为只读。",
            RemoteDelegationPortal.offlineCacheNotice("Mac mini", languageTag = "zh-CN"),
        )
    }
}
