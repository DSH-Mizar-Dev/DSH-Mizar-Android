package me.shirazu.mizar.kit.net

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.MizarCoreException
import uniffi.mizar_ffi.MizarNetIdentityCore
import uniffi.mizar_ffi.PunchEngineCore
import uniffi.mizar_ffi.PunchPolicyInfo
import java.security.SecureRandom

/**
 * A MizarNet endpoint's Ed25519 identity.
 *
 * The seed never leaves `MizarNetIdentityCore`; the shell gets only the endpoint
 * id, short id, public key and signing operation. Signatures verify against the
 * endpoint id (base64url public key) in the shared kernel.
 */
class MizarNetIdentity private constructor(
    private val core: MizarNetIdentityCore,
) {
    val endpointId: String = core.endpointId()
    val shortId: String = core.shortId()

    /** Raw 32-byte Ed25519 public key. */
    val publicKey: ByteArray get() = core.publicKey()

    fun sign(message: ByteArray): ByteArray = core.sign(message)

    /** Build the punch engine bound to this identity without exposing the seed. */
    fun makeEngine(policy: PunchPolicyInfo? = null): PunchEngineCore = try {
        core.makeEngine(policy)
    } catch (error: uniffi.mizar_ffi.FfiException) {
        throw MizarCoreException(error, MizarCore.kindOf(error))
    }

    enum class Purpose(val coreName: String) {
        HOST("host"),
        DEVICE("device"),
    }

    companion object {
        private val random = SecureRandom()

        /** A fresh random identity, for a first run. */
        fun generate(): MizarNetIdentity {
            val seed = ByteArray(32)
            random.nextBytes(seed)
            return fromSeed(seed)
        }

        fun fromSeed(seed: ByteArray): MizarNetIdentity = MizarNetIdentity(
            try {
                MizarNetIdentityCore.fromSeed(seed)
            } catch (error: uniffi.mizar_ffi.FfiException) {
                throw MizarCoreException(error, MizarCore.kindOf(error))
            },
        )

        fun derived(secret: ByteArray, purpose: Purpose): MizarNetIdentity = MizarNetIdentity(
            try {
                MizarNetIdentityCore.derived(secret, purpose.coreName)
            } catch (error: uniffi.mizar_ffi.FfiException) {
                throw MizarCoreException(error, MizarCore.kindOf(error))
            },
        )

        /** This phone's direct-path identity, derived from its device token. */
        fun device(token: String): MizarNetIdentity =
            MizarNetIdentity(MizarNetIdentityCore.device(token))

        /** Verify a signature against an endpoint id. */
        fun verify(signature: ByteArray, message: ByteArray, endpointId: String): Boolean =
            withCore { core ->
                core.mizarNetIdentityVerify(signature, message, endpointId)
            }
    }
}
