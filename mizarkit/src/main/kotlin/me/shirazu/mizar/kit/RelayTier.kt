package me.shirazu.mizar.kit

import me.shirazu.mizar.kit.core.withCore
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.shirazu.mizar.kit.core.MizarCore
import uniffi.mizar_ffi.RelayTierCore

/**
 * The public relays and how a pairing moves between them.
 *
 * The origin rules and the process-wide self-hosted override live in
 * `Mizar-Core`'s `RelayTierCore`; this object keeps the Kotlin surface the app
 * already calls. From 0.9.9 every plan uses the account relay; the free relay
 * stays recognised so an old stored URL can still be repaired.
 */
object RelayTier {

    private val core: RelayTierCore by lazy { RelayTierCore() }

    /** The free relay's origin. */
    const val FREE_BASE_URL = "https://dshmizar.shirazu-nagisa.com"

    /** The account relay on its historical port, kept so old pairings stay repairable. */
    const val PAID_BASE_URL = "https://dshmizar-1.shirazu-nagisa.com:8443"

    /** The origin every current account uses. */
    const val UNIFIED_BASE_URL = "https://dshmizar-1.shirazu-nagisa.com"

    /** The origin the tunnel should use for an account. */
    fun baseUrl(paid: Boolean): String = core.baseUrl(paid)

    /** Set or clear the self-hosted origin override. */
    fun setCustomOrigin(origin: String?) = core.setCustomOrigin(origin)

    /** The configured self-hosted origin, if any. */
    fun customOrigin(): String? = core.customOrigin()

    /** Whether an origin or room URL belongs to the configured self-hosted relay. */
    fun isSelfHosted(value: String): Boolean = core.isSelfHosted(value)

    /** Whether an origin is one of the public relays. */
    fun isPublicRelay(value: String): Boolean = core.isPublicRelay(value)

    /** Whether an origin is the account relay. */
    fun isPaidRelay(value: String): Boolean = core.isPaidRelay(value)

    /**
     * The scheme-and-host of a URL, lowercased, without a trailing slash.
     *
     * @returns the origin, or `null` when it does not parse or is not HTTP(S).
     */
    fun canonicalOrigin(value: String): String? = withCore { it.relayCanonicalOrigin(value) }

    /**
     * The other public relay, preserving the room path.
     *
     * Used as a fallback when a phone's stored relay URL is stale because the host
     * moved while the phone was offline. A URL outside the two public relays has no
     * alternate: a self-hosted relay is the only place that host can be.
     */
    fun alternate(baseUrl: String): String? = withCore { it.relayAlternate(baseUrl) }

    /**
     * Rebase a room URL onto another relay origin, preserving its path.
     *
     * @param baseUrl an existing room URL, e.g. `https://dshmizar…/r/ROOM`.
     * @param ontoOrigin the relay origin to move it to.
     * @returns the room URL under that origin, or `null` when either does not parse.
     */
    fun rebased(baseUrl: String, ontoOrigin: String): String? = withCore { core ->
        core.relayRebased(baseUrl = baseUrl, origin = ontoOrigin)
    }
}

/**
 * What a host says about its tunnel.
 *
 * @property url the relay origin the host is configured to use.
 * @property room the room its tunnel took, or `null` before the tunnel is up.
 * @property baseUrl the room URL a phone should dial, or `null` before the room exists.
 */
@Serializable
data class HostRelay(
    val url: String,
    val room: String? = null,
    @SerialName("baseURL") val baseUrl: String? = null,
)

/** The answer to `relay.set`: where the host moved, and the URL to dial now. */
@Serializable
data class RelaySetResult(
    val url: String,
    val room: String? = null,
    @SerialName("baseURL") val baseUrl: String? = null,
)
