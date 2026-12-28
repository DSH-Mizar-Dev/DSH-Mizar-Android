package me.shirazu.mizar.kit

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `narrative.v1` on the connection: hello negotiation, the snapshot call, live event
 * buffering, `session.messages.narratives`, and exact 64-bit request fields.
 */
class NarrativeConnectionTest {

    private val answeredRequests = java.util.IdentityHashMap<FakeSocket, Int>()

    private fun connection(
        socket: WebSocketTransport,
        locale: String? = null,
    ): MizarConnection = MizarConnection(
        MizarConnection.Configuration(
            authority = "localhost:1234",
            token = "device-token",
            requestTimeoutMillis = 5_000,
            locale = locale,
        ),
    ) { socket }

    private suspend fun nextRequest(socket: FakeSocket): String {
        val expected = (answeredRequests[socket] ?: 0) + 1
        withTimeout(3_000) { while (socket.requestIds().size < expected) delay(5) }
        answeredRequests[socket] = expected
        return socket.requestIds()[expected - 1]
    }

    private suspend fun <T> answered(
        socket: FakeSocket,
        result: String,
        call: suspend () -> T,
    ): T = coroutineScope {
        val pending = async { call() }
        val id = nextRequest(socket)
        socket.deliver(okFrame(id, WIRE_JSON.parseToJsonElement(result)))
        pending.await()
    }

    private suspend fun <T> refused(
        socket: FakeSocket,
        code: String,
        call: suspend () -> T,
    ): T = coroutineScope {
        val pending = async { call() }
        val id = nextRequest(socket)
        socket.deliver(errorFrame(code, id = id))
        pending.await()
    }

    private fun lastPayload(socket: FakeSocket): JsonObject? =
        (WIRE_JSON.parseToJsonElement(socket.sent.last()) as? JsonObject)?.get("payload") as? JsonObject

    @Test
    fun `hello advertises narrative capabilities and locale, and null locale stays absent`() = runBlocking {
        assertEquals("zh", MizarClientLocale.wireCode("zh-Hans-CN"))
        assertEquals("zh", MizarClientLocale.wireCode("ZH"))
        assertEquals("en", MizarClientLocale.wireCode("en-US"))
        assertEquals("en", MizarClientLocale.wireCode("fr-FR"))
        assertEquals("en", MizarClientLocale.wireCode(null))
        assertEquals("en", MizarClientLocale.wireCode(""))

        val localized = FakeSocket()
        val zh = connection(localized, locale = "zh")
        try {
            zh.connect()
            val hello = WIRE_JSON.parseToJsonElement(
                localized.sent.first { it.contains("\"type\":\"hello\"") },
            ) as JsonObject
            assertEquals("zh", hello["locale"]?.jsonPrimitive?.content)
            val capabilities = hello["capabilities"]!!.let { element ->
                (element as kotlinx.serialization.json.JsonArray).map { it.jsonPrimitive.content }
            }
            assertTrue(capabilities.contains("stash.v1"))
            assertTrue(capabilities.contains("narrative.v1"))
            assertTrue(capabilities.contains("delegation.portal.v1"))
        } finally {
            zh.disconnect()
        }

        val plain = FakeSocket()
        val en = connection(plain)
        try {
            en.connect()
            val hello = WIRE_JSON.parseToJsonElement(
                plain.sent.first { it.contains("\"type\":\"hello\"") },
            ) as JsonObject
            assertFalse(hello.containsKey("locale"), "null locale must keep the older hello unchanged")
        } finally {
            en.disconnect()
        }
    }

    @Test
    fun `session narrative asks by session id and decodes the snapshot`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val snapshot = answered(
                socket,
                """
                {"sessionId":"sess-rust","revision":4,
                 "segments":[{"segmentId":"seg","phase":"running","focus":"正在写回复","startedAt":10,
                              "anchorSeq":1798016797914000001,"turn":4}],
                 "activeAnswer":{"segmentId":"seg","turn":4,"text":"修好了","final":false},
                 "provenance":{"delegationId":"d1","route":"local","callerHostId":"h",
                               "callerHostName":"phone","callerEngine":"local","callerSessionId":"parent"}}
                """.trimIndent(),
            ) { connection.sessionNarrative("sess-rust") }

            assertEquals("sess-rust", lastPayload(socket)?.get("sessionId")?.jsonPrimitive?.content)
            val value = assertNotNull(snapshot)
            assertEquals(4, value.revision)
            assertEquals(1_798_016_797_914_000_001L, value.segments.single().anchorSeq)
            assertEquals("sess-rust", value.activeAnswer?.sessionId)
            assertEquals("修好了", value.activeAnswer?.delta)
            assertTrue(value.activeAnswer?.full == true)
            assertEquals("parent", value.provenance?.callerSessionId)

            assertNull(refused(socket, "NOT_IMPLEMENTED") { connection.sessionNarrative("sess-rust") })
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `a real failure on session narrative is still thrown`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val error = assertThrows<MizarError> {
                runBlocking { refused(socket, "REMOTE_ERROR") { connection.sessionNarrative("s1") } }
            }
            assertEquals("REMOTE_ERROR", error.code)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `narrative events are buffered per session and drained once`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val seen = async { withTimeout(3_000) { connection.events().take(4).toList() } }
            delay(50)

            socket.deliver(
                eventFrame(
                    "narrative.update",
                    WIRE_JSON.parseToJsonElement(
                        """{"sessionId":"s1","revision":1,"segment":{"segmentId":"seg","phase":"running","focus":"x","startedAt":1}}""",
                    ),
                ),
            )
            socket.deliver(
                eventFrame(
                    "narrative.answer",
                    WIRE_JSON.parseToJsonElement(
                        """{"sessionId":"s1","segmentId":"seg","delta":"hi","full":false,"final":false}""",
                    ),
                ),
            )
            socket.deliver(
                eventFrame(
                    "narrative.update",
                    WIRE_JSON.parseToJsonElement(
                        """{"sessionId":"s2","revision":1,"segment":{"segmentId":"other","phase":"running","focus":"y","startedAt":1}}""",
                    ),
                ),
            )
            // A malformed narrative event is dropped, not fatal to the socket.
            socket.deliver(eventFrame("narrative.update", WIRE_JSON.parseToJsonElement("""{"sessionId":"s1"}""")))
            assertEquals(4, seen.await().size)

            val s1 = connection.drainNarrativeEvents("s1")
            assertEquals(2, s1.size)
            assertIs<NarrativeEvent.Update>(s1[0])
            assertIs<NarrativeEvent.Answer>(s1[1])
            assertTrue(connection.drainNarrativeEvents("s1").isEmpty(), "draining is one reader's claim")
            val s2 = connection.drainNarrativeEvents("s2")
            assertEquals("other", assertIs<NarrativeEvent.Update>(s2.single()).update.segment.segmentId)
            assertTrue(connection.drainNarrativeEvents("never").isEmpty())
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `each session narrative buffer is capped at 256 and drops the oldest`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val total = 300
            val seen = async { withTimeout(5_000) { connection.events().take(total).toList() } }
            delay(50)
            for (revision in 1..total) {
                socket.deliver(
                    eventFrame(
                        "narrative.update",
                        WIRE_JSON.parseToJsonElement(
                            """{"sessionId":"s","revision":$revision,"segment":{"segmentId":"seg","phase":"running","focus":"x","startedAt":1}}""",
                        ),
                    ),
                )
            }
            seen.await()
            val drained = connection.drainNarrativeEvents("s")
            assertEquals(256, drained.size)
            val first = assertIs<NarrativeEvent.Update>(drained.first())
            val last = assertIs<NarrativeEvent.Update>(drained.last())
            assertEquals(total - 256 + 1, first.update.revision)
            assertEquals(total, last.update.revision)
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `session messages decodes narratives and provenance from real JSON`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            val page = answered(
                socket,
                """
                {"sessionId":"s1","asOfSeq":1798025100803000001,"hasMore":false,
                 "records":[],
                 "narratives":[{"segmentId":"seg","phase":"completed","focus":"已完成",
                   "startedAt":1,"anchorSeq":1798016797914000001,
                   "items":[{"id":"a","kind":"write","status":"done","presentText":"p","pastText":"q",
                             "filePath":"src/App.kt"}]}],
                 "provenance":{"delegationId":"d1","route":"local","callerHostId":"h",
                   "callerHostName":"phone","callerEngine":"local","callerSessionId":"parent"}}
                """.trimIndent(),
            ) {
                connection.call<SessionMessagesResult>(
                    "session.messages",
                    jsonObjectOf("sessionId" to jsonString("s1"), "afterSeq" to JsonNull),
                )
            }
            assertEquals(1_798_025_100_803_000_001L, page.asOfSeq)
            assertEquals(1_798_016_797_914_000_001L, page.narratives?.single()?.anchorSeq)
            assertEquals("src/App.kt", page.narratives?.single()?.items?.single()?.filePath)
            assertEquals("parent", page.provenance?.callerSessionId)
            assertEquals("s1", lastPayload(socket)?.get("sessionId")?.jsonPrimitive?.content)
            assertEquals(JsonNull, lastPayload(socket)?.get("afterSeq"))
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `sync and fork send exact 64-bit log positions`() = runBlocking {
        val socket = FakeSocket()
        val connection = connection(socket)
        try {
            connection.connect()
            answered(socket, """{"items":[]}""") {
                connection.syncSessions(
                    listOf(SessionSyncRequest("s1", SessionMessagesCursor.After(1_798_025_100_803_000_001L))),
                )
            }
            val syncText = socket.sent.last()
            assertTrue(syncText.contains("1798025100803000001"), syncText)
            assertTrue(syncText.contains("\"afterSeq\":1798025100803000001"), syncText)
            val syncItem = (lastPayload(socket)?.get("items") as kotlinx.serialization.json.JsonArray).single()
            assertEquals(
                "1798025100803000001",
                (syncItem as JsonObject)["afterSeq"].toString(),
            )

            answered(socket, """{"sessionId":"dsh:new"}""") {
                connection.forkSession("s1", 1_798_025_100_803_000_001L)
            }
            val forkText = socket.sent.last()
            assertTrue(forkText.contains("\"atSeq\":1798025100803000001"), forkText)
            assertEquals("1798025100803000001", lastPayload(socket)?.get("atSeq").toString())
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun `host info reports narrative and delegation capabilities`() {
        val info = WIRE_JSON.parseToJsonElement(
            """{"hostId":"h1","hostName":"PC","home":"/h","protocolVersion":1,
                "plugin":{"id":"agi-mizar","capabilities":["narrative.v1","delegation.portal.v1"]}}""",
        ).decodeAs<HostInfo>()
        assertTrue(info.supportsNarrative)
        assertTrue(info.supportsDelegationPortal)
        assertEquals("narrative.v1", HostInfo.PLUGIN_CAPABILITY_NARRATIVE)
        assertEquals("delegation.portal.v1", HostInfo.PLUGIN_CAPABILITY_DELEGATION_PORTAL)

        val old = WIRE_JSON.parseToJsonElement(
            """{"hostId":"h1","hostName":"old","home":"/h","protocolVersion":1}""",
        ).decodeAs<HostInfo>()
        assertFalse(old.supportsNarrative)
        assertFalse(old.supportsDelegationPortal)
    }
}
