package me.shirazu.dshmizar.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The typed preference model, without Android: defaults match iOS MizarSettings,
 * the four switch positions map to the host's `push.register.mutedKinds` names, and
 * the local notification policy checks kind, agent and content together.
 */
class AppPreferencesTest {

    @Test
    fun `defaults match iOS MizarSettings`() {
        val prefs = AppPreferences()

        assertEquals(ReadingScale.STANDARD, prefs.readingScale)
        assertEquals(1.0f, ReadingScale.STANDARD.scaleFactor)
        assertFalse(prefs.wrapCodeBlocks)
        assertTrue(prefs.typewriterStreaming)
        assertFalse(prefs.expandThinkingByDefault)
        assertEquals(AccentTint.DEFAULT, prefs.accentTint)
        assertTrue(prefs.holdToDictateEnabled)
        assertFalse(prefs.dictationAutoSend)
        assertTrue(prefs.scrollDismissesKeyboard)
        assertFalse(prefs.autoFocusComposerOnOpen)
        assertTrue(prefs.swipeToOpenDrawers)
        assertEquals(NotificationPreferences.allEnabled, prefs.notifications)
        assertTrue(prefs.mutedEngines.isEmpty())
        assertEquals(NotificationContentFilterMode.ALLOW_ALL, prefs.contentFilter.mode)
        assertTrue(prefs.contentFilter.mutedKeywords.isEmpty())
        assertTrue(prefs.mutedKinds.isEmpty())
    }

    @Test
    fun `every position of the four kind switches maps to the host wire names`() {
        // Bit 0 completed, bit 1 interrupted, bit 2 question, bit 3 approval; a set bit
        // means switched ON. The host accepts approval, question and turn_end only.
        for (mask in 0 until 16) {
            val completed = mask and 1 != 0
            val interrupted = mask and 2 != 0
            val questions = mask and 4 != 0
            val approvals = mask and 8 != 0
            val switches = NotificationPreferences(
                turnFinished = completed,
                turnInterrupted = interrupted,
                question = questions,
                approval = approvals,
            )
            val expected = buildList {
                if (!approvals) add("approval")
                if (!questions) add("question")
                if (!completed && !interrupted) add("turn_end")
            }.sorted()
            assertEquals("mask=$mask", expected, switches.mutedKinds)
        }
    }

    @Test
    fun `one turn switch off keeps turn_end out of the wire list`() {
        assertEquals(
            emptyList<String>(),
            NotificationPreferences(turnFinished = false, turnInterrupted = true).mutedKinds,
        )
        assertEquals(
            emptyList<String>(),
            NotificationPreferences(turnFinished = true, turnInterrupted = false).mutedKinds,
        )
        assertEquals(
            listOf("turn_end"),
            NotificationPreferences(turnFinished = false, turnInterrupted = false).mutedKinds,
        )
        assertEquals(
            listOf("approval", "question", "turn_end"),
            NotificationPreferences(
                turnFinished = false,
                turnInterrupted = false,
                question = false,
                approval = false,
            ).mutedKinds,
        )
    }

    @Test
    fun `notification kinds classify wire names with iOS wording rules`() {
        assertEquals(NotificationKind.APPROVAL, NotificationKind.classify("approval", "x"))
        assertEquals(NotificationKind.QUESTION, NotificationKind.classify(" QUESTION ", "x"))
        assertEquals(
            NotificationKind.TURN_INTERRUPTED,
            NotificationKind.classify("turn-complete", "任务出错"),
        )
        assertEquals(
            NotificationKind.TURN_INTERRUPTED,
            NotificationKind.classify("turn-complete", "Task stopped"),
        )
        assertEquals(
            NotificationKind.TURN_FINISHED,
            NotificationKind.classify("turn-complete", "Task failed", "completed"),
        )
        assertEquals(
            NotificationKind.TURN_INTERRUPTED,
            NotificationKind.classify("turn-finished", "Task finished", "error"),
        )
        assertEquals(
            NotificationKind.TURN_FINISHED,
            NotificationKind.classify("turn-finished", "任务已结束"),
        )
        assertEquals(
            NotificationKind.TURN_INTERRUPTED,
            NotificationKind.classify("turn-failed", "x"),
        )
        assertNull(NotificationKind.classify("invented", "x"))
        assertNull(NotificationKind.classify("  ", "x"))
        assertNull(NotificationKind.classify(null, "x"))
    }

    @Test
    fun `agent preferences normalize names and extract from session prefixes`() {
        val muted = AgentNotificationPreferences(setOf(" Codex ", "GROK", "", "future-agent"))
        assertEquals(setOf("codex", "grok"), muted.mutedEngines)
        assertFalse(muted.isEnabled("codex"))
        assertFalse(muted.isEnabled("  CODEX  "))
        assertTrue(muted.isEnabled("claude"))

        val disabled = AgentNotificationPreferences().set("Codex", false)
        assertEquals(setOf("codex"), disabled.mutedEngines)
        assertEquals(emptySet<String>(), disabled.set("codex", true).mutedEngines)
        assertEquals(disabled, AgentNotificationPreferences().set("  CODEX  ", false))
        assertEquals(AgentNotificationPreferences(), AgentNotificationPreferences().set("   ", false))

        assertEquals("claude", AgentNotificationPreferences.extractEngine(null, " CLAUDE "))
        assertEquals("codex", AgentNotificationPreferences.extractEngine("codex:s1", null))
        assertEquals("opencode", AgentNotificationPreferences.extractEngine("opencode:abc", ""))
        assertEquals("grok", AgentNotificationPreferences.extractEngine("grok:1", "  "))
        assertEquals("antigravity", AgentNotificationPreferences.extractEngine("antigravity:1", null))
        assertEquals("dsh", AgentNotificationPreferences.extractEngine("claude:xyz", "dsh"))
        assertEquals("dsh", AgentNotificationPreferences.extractEngine("dsh:s1", null))
        assertEquals("dsh", AgentNotificationPreferences.extractEngine("other:s1", null))
        assertEquals("dsh", AgentNotificationPreferences.extractEngine("plain-session", null))
        assertEquals("dsh", AgentNotificationPreferences.extractEngine(null, null))
        assertEquals("claude", AgentNotificationPreferences.extractEngine("CLAUDE:s1", null))
    }

    @Test
    fun `effective muted kinds mute everything for a muted agent only`() {
        val approvalOff = AppPreferences(
            notifications = NotificationPreferences(approval = false),
        )
        assertEquals(listOf("approval"), approvalOff.effectiveMutedKinds("codex"))
        assertEquals(listOf("approval"), approvalOff.effectiveMutedKinds(null))

        val codexMuted = AppPreferences(
            notifications = NotificationPreferences(approval = false),
            mutedEngines = setOf("codex"),
        )
        assertEquals(listOf("approval", "question", "turn_end"), codexMuted.effectiveMutedKinds("codex"))
        assertEquals(listOf("approval"), codexMuted.effectiveMutedKinds("claude"))
        assertEquals(listOf("approval"), codexMuted.effectiveMutedKinds(null))
    }

    @Test
    fun `content filter matches case-insensitively with trim and Chinese text`() {
        val allowAll = NotificationContentFilter.allowAll
        assertTrue(allowAll.shouldPresent("Token", "sk-abc123"))

        val filtered = NotificationContentFilter(
            mode = NotificationContentFilterMode.MUTE_KEYWORDS,
            mutedKeywords = listOf("  Deploy  ", "", "部署", "  API Key "),
        )
        assertFalse(filtered.shouldPresent("Deploy done", "…"))
        assertFalse(filtered.shouldPresent("任务完成", "ready to DEPLOY"))
        assertFalse(filtered.shouldPresent("发布", "部署已完成"))
        assertFalse(filtered.shouldPresent("Oops", "API KEY leaked"))
        assertTrue(filtered.shouldPresent("Done", "All green"))
        assertTrue(NotificationContentFilter(NotificationContentFilterMode.MUTE_KEYWORDS).shouldPresent("x", "y"))
    }

    @Test
    fun `add and remove keywords trim ignore blanks and match case-insensitively`() {
        val base = NotificationContentFilter(mode = NotificationContentFilterMode.MUTE_KEYWORDS)
        assertEquals(base, base.addKeyword("   "))
        assertEquals(base, base.addKeyword(""))
        val added = base.addKeyword("  Deploy  ").addKeyword("deploy").addKeyword("DEPLOY")
        assertEquals(listOf("Deploy"), added.mutedKeywords)

        val two = added.addKeyword("Tests")
        assertEquals(listOf("Deploy", "Tests"), two.mutedKeywords)
        assertEquals(listOf("Tests"), two.removeKeyword("DEPLOY").mutedKeywords)
        assertEquals(two, two.removeKeyword("missing"))
        assertEquals(listOf("部署", "API Key"), NotificationContentFilter.normalizeKeywords(listOf(" 部署 ", "部署", "", "API Key", "api key")))
    }

    @Test
    fun `presentation requires kind agent and content filter to agree`() {
        val defaults = AppPreferences()
        assertTrue(defaults.shouldPresentNotification(NotificationKind.APPROVAL, "codex", "Approval", "Run rm"))
        assertTrue(defaults.shouldPresentNotification(null, "dsh", "Hi", "There"))

        val approvalOff = defaults.withNotificationEnabled(NotificationKind.APPROVAL, false)
        assertFalse(approvalOff.shouldPresentNotification(NotificationKind.APPROVAL, "codex", "Approval", "Run rm"))
        assertTrue(approvalOff.shouldPresentNotification(NotificationKind.QUESTION, "codex", "Question", "Pick"))

        val codexMuted = defaults.copy(mutedEngines = setOf("codex"))
        assertFalse(codexMuted.shouldPresentNotification(NotificationKind.APPROVAL, "codex", "Approval", "Run rm"))
        assertTrue(codexMuted.shouldPresentNotification(NotificationKind.APPROVAL, "claude", "Approval", "Run rm"))

        val filtered = defaults.copy(
            contentFilter = NotificationContentFilter(
                mode = NotificationContentFilterMode.MUTE_KEYWORDS,
                mutedKeywords = listOf("secret"),
            ),
        )
        assertFalse(filtered.shouldPresentNotification(NotificationKind.TURN_FINISHED, "dsh", "Done", "Secret done"))
        assertTrue(filtered.shouldPresentNotification(NotificationKind.TURN_FINISHED, "dsh", "Done", "All good"))
    }

    @Test
    fun `unknown stored enum spellings degrade to defaults`() {
        assertEquals(ReadingScale.STANDARD, ReadingScale.fromStorage(null))
        assertEquals(ReadingScale.STANDARD, ReadingScale.fromStorage("giant"))
        assertEquals(ReadingScale.LARGE, ReadingScale.fromStorage(" LARGE "))
        assertEquals(ReadingScale.EXTRA_LARGE, ReadingScale.fromStorage("extra_large"))
        assertEquals(AccentTint.DEFAULT, AccentTint.fromStorage("neon"))
        assertEquals(AccentTint.INDIGO, AccentTint.fromStorage("indigo"))
        assertEquals(NotificationContentFilterMode.ALLOW_ALL, NotificationContentFilterMode.fromStorage("weird"))
        assertEquals(NotificationContentFilterMode.MUTE_KEYWORDS, NotificationContentFilterMode.fromStorage("mute_keywords"))
        assertEquals(NotificationContentFilterMode.MUTE_KEYWORDS, NotificationContentFilterMode.fromStorage("MUTE_KEYWORDS"))
    }
}
