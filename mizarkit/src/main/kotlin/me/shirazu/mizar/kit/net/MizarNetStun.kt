package me.shirazu.mizar.kit.net

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore
import uniffi.mizar_ffi.StunMappedAddress
import java.security.SecureRandom

/**
 * The STUN Binding codec used by the MizarNet punch engine.
 *
 * The wire format and parsing live in `Mizar-Core` (`stun_looks_like_stun`,
 * `stun_transaction_id`, `stun_binding_request`,
 * `stun_parse_binding_response`); the shell only owns the random transaction id.
 */
object MizarNetStun {
    const val MAGIC_COOKIE: Long = 0x2112A442L
    const val HEADER_LENGTH: Int = 20
    const val BINDING_REQUEST_TYPE: Int = 0x0001
    const val BINDING_SUCCESS_RESPONSE_TYPE: Int = 0x0101
    const val MAPPED_ADDRESS_ATTRIBUTE: Int = 0x0001
    const val XOR_MAPPED_ADDRESS_ATTRIBUTE: Int = 0x0020

    private val random = SecureRandom()

    fun looksLikeStun(data: ByteArray): Boolean =
        withCore { core -> core.stunLooksLikeStun(data) }

    fun transactionId(data: ByteArray): ByteArray? =
        withCore { core -> core.stunTransactionId(data) }

    fun randomTransactionId(): ByteArray = ByteArray(12).also(random::nextBytes)

    fun bindingRequest(transactionId: ByteArray): ByteArray =
        withCore { core -> core.stunBindingRequest(transactionId) }

    fun parseBindingResponse(
        data: ByteArray,
        expectedTransactionId: ByteArray,
    ): StunMappedAddress? = withCore { core ->
        core.stunParseBindingResponse(data, expectedTransactionId)
    }
}
