package me.shirazu.mizar.kit.core

import me.shirazu.mizar.kit.PairingUri
import me.shirazu.mizar.kit.SessionState
import me.shirazu.mizar.kit.StateApplied
import me.shirazu.mizar.kit.StateFrame
import me.shirazu.mizar.kit.StateFrameFlag
import me.shirazu.mizar.kit.StateFrameFlags
import org.junit.jupiter.api.Test
import uniffi.mizar_ffi.CoreHandle
import uniffi.mizar_ffi.FrameDecodeResult
import uniffi.mizar_ffi.StateAppliedKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Proves the UniFFI binding checksum matches the library loaded through JNA and
 * that the bridge adapters do not change the wire shapes.
 */
class MizarCoreBindingTest {

    @Test
    fun `binding loads and checksums match the native library`() {
        val handle = CoreHandle()
        // Every call verifies the generated checksum against the cdylib.
        assertEquals(0.0, handle.backoffClampedJitter(0.0))
        assertTrue(handle.recorded().isEmpty())
    }

    @Test
    fun `state frame round trips through core bytes`() {
        val frame = StateFrame(
            state = SessionState.STREAM_FINAL,
            interval = 7,
            textSeq = 9,
            flags = StateFrameFlags.of(StateFrameFlag.SNAPSHOT, StateFrameFlag.APPEND),
            text = "hello 世界",
        )
        val encoded = MizarCore.ffi {
            stateFrameEncode(
                frame.state.code.toUByte(),
                frame.flags.bits.toUByte(),
                frame.interval.toUInt(),
                frame.textSeq.toUInt(),
                frame.text,
            )
        }
        val decoded = MizarCore.ffi { stateFrameDecode(encoded) }
        val converted = CoreJson.stateFrameResult(decoded).getOrThrow()
        assertEquals(frame, converted)
        // The raw bytes are identical to the shell's previous encoder.
        assertTrue(encoded.contentEquals(frame.encode()))
    }

    @Test
    fun `state frame decode failures keep their kind`() {
        val result = MizarCore.ffi { stateFrameDecode(byteArrayOf(0x53, 1)) }
        val failure = assertIs<FrameDecodeResult.Failure>(result)
        assertEquals("truncated", failure.kind)
        val mapped = CoreJson.stateFrameResult(result)
        assertTrue(mapped.isFailure)
    }

    @Test
    fun `state channel core applies intervals and staleness`() {
        val channel = uniffi.mizar_ffi.StateChannelCore()
        assertEquals(
            StateAppliedKind.BEGAN,
            channel.apply(6u.toUByte(), 0b0110u.toUByte(), 1u, 0u, "第一段", 1_000),
        )
        assertEquals("第一段", channel.text())
        assertEquals(6u.toUByte(), channel.stateCode())
        assertEquals(
            StateAppliedKind.UPDATED,
            channel.apply(6u.toUByte(), 0b0010u.toUByte(), 1u, 9u, "第二段", 2_000),
        )
        assertEquals("第一段第二段", channel.text())
        assertEquals(StateAppliedKind.STALE, channel.apply(6u.toUByte(), 0u.toUByte(), 0u, 0u, "", 2_000))
        assertTrue(!channel.isStale(14_000))
        assertTrue(channel.isStale(15_000))
    }

    @Test
    fun `backoff helper comes from core`() {
        assertEquals(0.25, MizarCore.ffi { backoffNextDelay(listOf(0.5, 1.0), 0.5, 0u, 0.0) })
        assertEquals(0.495, MizarCore.ffi { backoffNextDelay(listOf(0.5, 1.0), 0.5, 0u, 0.98) })
        assertEquals(0.99, MizarCore.ffi { backoffClampedJitter(2.0) })
    }

    @Test
    fun `pairing uri round trips through core`() {
        val uri = assertNotNull(
            MizarCore.ffi { pairingBuild("192.168.1.5:19390", "ABCD-EFGH", "Desk", 1L, null) },
        )
        val parsed = assertNotNull(MizarCore.ffi { pairingParse(uri) })
        val target = CoreJson.pairingTarget(parsed)
        assertEquals("192.168.1.5:19390", target.authority)
        assertEquals("ABCD-EFGH", target.code)
        assertEquals("Desk", target.hostName)
        assertEquals(1, target.protocolVersion)
        assertNull(target.baseUrl)
        // The shell's builder intentionally keeps the Android panel's
        // application/x-www-form-urlencoded spelling (colon/apostrophe escaped,
        // space as +), which differs byte-for-byte from Core's RFC 3986 query;
        // Core still parses the shell's URI to the same target.
        val built = assertNotNull(PairingUri.build("192.168.1.5:19390", "ABCD-EFGH", "Desk", 1))
        val parsedBuilt = assertNotNull(MizarCore.ffi { pairingParse(built) })
        assertEquals(target, CoreJson.pairingTarget(parsedBuilt))
    }

    @Test
    fun `shell model state channel still speaks the shared protocol`() {
        val channel = me.shirazu.mizar.kit.StateChannel()
        val began = channel.apply(
            StateFrame.begin(SessionState.STREAM_FINAL, 3, "a"),
            1_000,
        )
        assertEquals(StateApplied.BEGAN, began)
        assertEquals("a", channel.text)
        assertEquals(StateApplied.UPDATED, channel.apply(StateFrame.append(SessionState.STREAM_FINAL, 3, 1, "b"), 2_000))
        assertEquals("ab", channel.text)
        // Compare with the Core receiver over the same sequence.
        val core = uniffi.mizar_ffi.StateChannelCore()
        core.apply(6u.toUByte(), 0b0110u.toUByte(), 3u, 0u, "a", 1_000)
        core.apply(6u.toUByte(), 0b0010u.toUByte(), 3u, 1u, "b", 2_000)
        assertEquals(core.text(), channel.text)
    }
}
