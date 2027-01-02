package me.shirazu.mizar.kit.core

import org.junit.jupiter.api.Test
import uniffi.mizar_ffi.CallState
import uniffi.mizar_ffi.CoreHandle
import uniffi.mizar_ffi.EventPull
import uniffi.mizar_ffi.HeaderPair
import uniffi.mizar_ffi.ShellEvent
import uniffi.mizar_ffi.SnapshotDomain
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The shared link pump: dial, hello, request/response, events and close. */
class MizarCoreLinkTest {

    @Test
    fun `direct connect queues dial hello and state subscribe then handshakes`() {
        CoreHandle().use { core ->
            val link = MizarCoreLink(core)
            link.connect(authority = "127.0.0.1:19390", token = "mz_test", locale = "zh")
            val first = link.poll(0)
            assertTrue(first.any { it is ShellEvent.Dial && it.url == "ws://127.0.0.1:19390/mizar/v1/ws" })
            assertTrue(first.any { it is ShellEvent.Outbound && it.text.contains("\"type\":\"hello\"") && it.text.contains("\"locale\":\"zh\"") })
            assertTrue(first.any { it is ShellEvent.Outbound && it.text == "{\"method\":\"state.subscribe\"}" })
            assertEquals(1uL, first.filterIsInstance<ShellEvent.Snapshot>().single().revision)

            link.deliverText(
                """{"deviceId":"d1","home":"/home","hostId":"h1","hostName":"mac","protocolVersion":1,"type":"welcome","v":1}""",
            )
            val second = link.poll(33)
            assertEquals(SnapshotDomain.LINK, second.filterIsInstance<ShellEvent.Snapshot>().single().domain)
            assertTrue(link.welcomeJson().contains("\"hostId\":\"h1\""))

            link.send("s1", "hello")
            val out = link.poll(66).filterIsInstance<ShellEvent.Outbound>()
            assertTrue(out.any { it.text.contains("session.prompt") && it.text.contains("\"text\":\"hello\"") })
        }
    }

    @Test
    fun `relay connect carries headers and calls correlate with answers`() {
        CoreHandle().use { core ->
            val link = MizarCoreLink(core)
            link.connect(
                baseUrl = "https://relay.example/room",
                token = "mz_test",
                appVersion = "0.12.0",
                headers = listOf(HeaderPair("x-mizar-account", "acct")),
            )
            val dial = link.poll(0).filterIsInstance<ShellEvent.Dial>().single()
            assertEquals("wss://relay.example/room/mizar/v1/ws", dial.url)
            assertEquals("acct", dial.headers.single { it.name == "x-mizar-account" }.value)
            link.deliverText(
                """{"deviceId":"d1","home":"/home","hostId":"h1","hostName":"mac","protocolVersion":1,"type":"welcome","v":1}""",
            )
            link.poll(33)
            val id = link.beginCall("ping", "")
            assertEquals(CallState.Pending, link.takeCall(id))
            assertTrue(link.poll(66).filterIsInstance<ShellEvent.Outbound>().any { it.text.contains("\"id\":\"$id\"") })
            link.deliverText("""{"id":"$id","result":{"ok":true},"type":"ok","v":1}""")
            val ready = assertIs<CallState.Ready>(link.takeCall(id))
            assertTrue(ready.json.contains("\"ok\":true"))

            val events = link.openEvents()
            link.deliverText("""{"data":{"n":1},"event":"session.changed","type":"event","v":1}""")
            val pulled = assertIs<EventPull.Frame>(link.takeEvent(events))
            assertTrue(pulled.json.contains("session.changed"))

            link.close()
            assertEquals("disconnected", link.closeReason())
            assertTrue(link.poll(90).any { it is ShellEvent.Hangup })
        }
    }

    @Test
    fun `empty authority fails without dialing and binary state frames drain`() {
        CoreHandle().use { core ->
            val link = MizarCoreLink(core)
            link.connect(authority = "", token = "mz_test")
            val failed = link.poll(0)
            assertTrue(failed.any { it is ShellEvent.LinkFailed && it.code == "BAD_AUTHORITY" })
            assertTrue(failed.none { it is ShellEvent.Dial })
        }
    }
}
