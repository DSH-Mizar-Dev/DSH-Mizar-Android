package me.shirazu.dshmizar.localagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The client envelope the local kernel sees.
 *
 * The local kernel's `parseClientFrame` accepts the same hello shape the apps send
 * to a desktop host: capabilities advertise `narrative.v1` / `delegation.portal.v1`
 * and `locale` lets the kernel phrase narrative lines in the operator's language.
 * The request/answer helpers stay opaque to method payloads, so narrative methods
 * and event frames need no special casing here.
 */
class KernelProtocolTest {

    @Test
    fun theDefaultHelloAdvertisesTheCurrentClientCapabilities() {
        val hello = parse(KernelProtocol.helloFrame("local", "1.2.3", "Pixel 9"))
        assertEquals(1, hello["v"]!!.jsonPrimitive.content.toInt())
        assertEquals("hello", hello["type"]!!.jsonPrimitive.content)
        assertEquals("local", hello["token"]!!.jsonPrimitive.content)
        assertEquals(1, hello["protocolVersion"]!!.jsonPrimitive.content.toInt())
        assertEquals("1.2.3", hello["appVersion"]!!.jsonPrimitive.content)
        assertEquals("Pixel 9", hello["deviceModel"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("stash.v1", "narrative.v1", "delegation.portal.v1"),
            hello["capabilities"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertFalse("an omitted locale leaves the kernel's current language alone", hello.containsKey("locale"))
    }

    @Test
    fun theHelloCarriesLocaleAndKeepsTheOldArgumentsCompatible() {
        val localized = parse(KernelProtocol.helloFrame("token", locale = "zh-Hans"))
        assertEquals("zh-Hans", localized["locale"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("stash.v1", "narrative.v1", "delegation.portal.v1"),
            localized["capabilities"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertFalse(localized.containsKey("appVersion"))
        assertFalse(localized.containsKey("deviceModel"))

        val legacy = parse(KernelProtocol.helloFrame("token", "1.0", "Device"))
        assertEquals("1.0", legacy["appVersion"]!!.jsonPrimitive.content)
        assertEquals("Device", legacy["deviceModel"]!!.jsonPrimitive.content)

        val noCapabilities = parse(KernelProtocol.helloFrame("token", capabilities = emptyList()))
        assertFalse(noCapabilities.containsKey("capabilities"))
        val custom = parse(KernelProtocol.helloFrame("token", capabilities = listOf("narrative.v1")))
        assertEquals(listOf("narrative.v1"), custom["capabilities"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun requestsKeepPayloadInsideTheEnvelopeAndRejectNonObjects() {
        val request = parse(
            KernelProtocol.requestFrame("r1", "session.narrative", """{"sessionId":"s1"}"""),
        )
        assertEquals(1, request["v"]!!.jsonPrimitive.content.toInt())
        assertEquals("r1", request["id"]!!.jsonPrimitive.content)
        assertEquals("session.narrative", request["type"]!!.jsonPrimitive.content)
        assertEquals("s1", request["payload"]!!.jsonObject["sessionId"]!!.jsonPrimitive.content)

        val noPayload = parse(KernelProtocol.requestFrame("r2", "kernel.status"))
        assertFalse(noPayload.containsKey("payload"))

        val notAnObject = runCatching { KernelProtocol.requestFrame("r3", "session.prompt", "[1,2]") }
        assertTrue(notAnObject.exceptionOrNull() is IllegalArgumentException)
        val malformed = runCatching { KernelProtocol.requestFrame("r4", "session.prompt", "{") }
        assertTrue(malformed.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun narrativeEventsAndSnapshotsAreReadAsOrdinaryFrames() {
        val update = """{"v":1,"type":"event","event":"narrative.update","data":{"sessionId":"s1","revision":2,"segment":{"segmentId":"turn-1-seg-0","turn":1,"anchorSeq":1,"phase":"running","focus":"正在理解你的请求…","summary":null,"startedAt":100,"endedAt":null,"thinking":null,"items":[]}}}"""
        assertEquals("event", KernelProtocol.typeOf(update))
        assertNull(KernelProtocol.idOf(update))
        assertNull(KernelProtocol.resultJson(update))
        assertNull(KernelProtocol.errorMessage(update))
        assertFalse(KernelProtocol.isAnswerTo(update, "r1"))
        val updateData = parse(update)["data"]!!.jsonObject
        assertEquals("s1", updateData["sessionId"]!!.jsonPrimitive.content)
        assertEquals(2, updateData["revision"]!!.jsonPrimitive.content.toInt())

        val answer = """{"v":1,"type":"event","event":"narrative.answer","data":{"sessionId":"s1","segmentId":"turn-1-seg-0","turn":1,"delta":"你好","full":false,"final":false}}"""
        assertEquals("event", KernelProtocol.typeOf(answer))
        val answerData = parse(answer)["data"]!!.jsonObject
        assertEquals("你好", answerData["delta"]!!.jsonPrimitive.content)
        assertEquals("false", answerData["full"]!!.jsonPrimitive.content)
        assertEquals("false", answerData["final"]!!.jsonPrimitive.content)

        val snapshot = """{"v":1,"type":"ok","id":"r1","result":{"sessionId":"s1","revision":3,"segments":[{"segmentId":"turn-1-seg-0","turn":1,"anchorSeq":1,"phase":"completed","focus":"已写入 a.txt","summary":"已写入 a.txt","startedAt":100,"endedAt":200,"thinking":null,"items":[]}],"activeAnswer":null,"provenance":null}}"""
        assertTrue(KernelProtocol.isAnswerTo(snapshot, "r1"))
        val result = parse(KernelProtocol.resultJson(snapshot)!!)
        assertEquals(3, result["revision"]!!.jsonPrimitive.content.toInt())
        val segments = result["segments"]!!.jsonArray
        assertEquals(1, segments.size)
        val segment = segments.single().jsonObject
        assertEquals("turn-1-seg-0", segment["segmentId"]!!.jsonPrimitive.content)
        assertEquals("completed", segment["phase"]!!.jsonPrimitive.content)
        assertEquals("已写入 a.txt", segment["summary"]!!.jsonPrimitive.content)
        assertTrue("a closed turn has no active answer", result["activeAnswer"] is kotlinx.serialization.json.JsonNull)

        val messages = """{"v":1,"type":"ok","id":"r2","result":{"sessionId":"s1","asOfSeq":2,"records":[],"hasMore":false,"narratives":[{"segmentId":"turn-1-seg-0","turn":1,"phase":"stalled","focus":"已停下","summary":"已停下","startedAt":100,"endedAt":200,"items":[]}]}}"""
        val messagesResult = parse(KernelProtocol.resultJson(messages)!!)
        assertEquals(
            "stalled",
            messagesResult["narratives"]!!.jsonArray.single().jsonObject["phase"]!!.jsonPrimitive.content,
        )

        val failed = """{"v":1,"type":"error","id":"r3","code":"NOT_IMPLEMENTED","message":"no such method"}"""
        assertTrue(KernelProtocol.isAnswerTo(failed, "r3"))
        assertEquals("NOT_IMPLEMENTED: no such method", KernelProtocol.errorMessage(failed))
        assertNull(KernelProtocol.resultJson(failed))
        assertFalse(KernelProtocol.isAnswerTo(failed, "other"))
    }

    private fun parse(text: String) = Json.parseToJsonElement(text).jsonObject
}
