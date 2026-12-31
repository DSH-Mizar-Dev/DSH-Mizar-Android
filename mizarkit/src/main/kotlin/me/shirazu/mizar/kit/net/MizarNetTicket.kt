package me.shirazu.mizar.kit.net

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore

/**
 * Everything a dialer needs to find one MizarNet endpoint.
 *
 * The base64url wire form is produced and parsed by `Mizar-Core`
 * (`mizar_net_ticket_encode` / `mizar_net_ticket_decode`), including the
 * 32-byte endpoint-key check.
 */
data class MizarNetTicket(
    val v: Int = VERSION,
    val endpointId: String,
    val relays: List<String> = emptyList(),
    val direct: List<String> = emptyList(),
) {
    fun encode(): String = withCore { core ->
        core.mizarNetTicketEncode(v.toLong(), endpointId, relays, direct)
    }

    companion object {
        const val VERSION: Int = 1

        fun decode(encoded: String): MizarNetTicket? = runCatching {
            withCore { core -> core.mizarNetTicketDecode(encoded) }
        }.getOrNull()?.let { info ->
            MizarNetTicket(
                v = info.v.toInt(),
                endpointId = info.endpointId,
                relays = info.relays,
                direct = info.direct,
            )
        }
    }
}
