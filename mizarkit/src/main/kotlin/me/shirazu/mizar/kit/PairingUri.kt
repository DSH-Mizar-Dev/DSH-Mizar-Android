package me.shirazu.mizar.kit

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore

/** The custom scheme the QR encodes. */
const val PAIRING_SCHEME: String = "mizar"

/** The host part of a pairing URI. */
const val PAIRING_URI_PREFIX: String = "$PAIRING_SCHEME://pair"

/**
 * A decoded pairing URI.
 *
 * @property authority `host:port` to dial directly, or `null` when the host is
 *   reachable only through a relay. An IPv6 literal arrives already bracketed and
 *   is kept verbatim.
 * @property code the pairing code, in display form.
 * @property hostName the host's display name, when it was included.
 * @property protocolVersion the version the host speaks, when it was included.
 * @property baseUrl a reverse tunnel's base URL, when the host is behind one. It
 *   is a *base*, not an authority, because the room is a path segment:
 *   `https://relay.example.com/r/ABCD1234`.
 */
data class PairingTarget(
    val authority: String?,
    val code: String,
    val hostName: String?,
    val protocolVersion: Int?,
    val baseUrl: String?,
)

/**
 * Parsing and building for `mizar://pair?...`.
 *
 * The codec, query escaping, relay room and dial-URL rules live in `Mizar-Core`
 * (`pairing_build`, `pairing_parse`, `pairing_self_hosted`, `pairing_url`,
 * `pairing_relay_web_socket_url`, `pairing_relay_http_url`,
 * `pairing_is_usable_base_url`) so Android, iOS and the host agree byte for byte.
 * This object keeps the public Kotlin names and model.
 */
object PairingUri {

    /** Build the URI a QR code carries, or `null` when there is nowhere to dial. */
    fun build(
        authority: String,
        code: String,
        hostName: String,
        protocolVersion: Int,
        baseUrl: String? = null,
    ): String? = withCore { core ->
        core.pairingBuild(
            authority = authority,
            code = code,
            hostName = hostName,
            protocolVersion = protocolVersion.toLong(),
            baseUrl = baseUrl,
        )
    }

    /**
     * Parse a pairing URI.
     *
     * Returns `null` for anything unrecognised rather than throwing: a scanned code
     * is untrusted input from a camera, and a different QR in front of the lens is a
     * normal thing to meet.
     */
    fun parse(input: String): PairingTarget? = MizarCore.handle.pairingParse(input)?.let { target ->
        PairingTarget(
            authority = target.authority,
            code = target.code,
            hostName = target.hostName,
            protocolVersion = target.protocolVersion?.toInt(),
            baseUrl = target.baseUrl,
        )
    }

    /**
     * Whether a base URL is one this client can dial.
     *
     * A scanned code is untrusted input, and this URL decides where a device token
     * gets sent. Restricting the scheme to what the protocol actually speaks keeps
     * a crafted QR from pointing the app somewhere it would never otherwise go.
     */
    fun isUsableBaseUrl(value: String): Boolean =
        MizarCore.handle.pairingIsUsableBaseUrl(value)

    /**
     * The WebSocket URL for a relay base URL.
     *
     * The room is a path segment and must survive: losing `/r/ROOM` connects to the
     * relay and reaches nobody.
     */
    fun relayWebSocketUrl(baseUrl: String): String? = withCore { core ->
        core.pairingRelayWebSocketUrl(baseUrl = baseUrl, path = MIZAR_WEBSOCKET_PATH)
    }

    /**
     * The pairing HTTP URL for a relay base URL.
     *
     * `Mizar-Core` appends the path as written, including a double slash when
     * the base ends in `/`. A self-hosted pairing link can carry a trailing
     * slash (`/r/<room>/`), and the relay answers that doubled path with 404,
     * so this adapter trims it before handing the base to the core codec.
     */
    fun relayHttpUrl(baseUrl: String, path: String): String? = withCore { core ->
        core.pairingRelayHttpUrl(baseUrl = baseUrl.trimEnd('/'), path = path)
    }

    /**
     * A URL for one authority.
     *
     * The host is checked explicitly: `ws:///path` is a perfectly valid URI with an
     * *empty* host, so a blank or malformed authority would otherwise produce
     * something that looks dialable and fails later with a confusing error.
     */
    fun url(authority: String, path: String, scheme: String): String? = withCore { core ->
        core.pairingUrl(authority = authority, path = path, scheme = scheme)
    }

    /** The WebSocket URL for a direct authority. */
    fun webSocketUrl(authority: String, secure: Boolean = false): String? =
        url(authority, MIZAR_WEBSOCKET_PATH, if (secure) "wss" else "ws")

    /** The HTTP URL for a direct authority. */
    fun httpUrl(authority: String, path: String, secure: Boolean = false): String? =
        url(authority, path, if (secure) "https" else "http")
}
