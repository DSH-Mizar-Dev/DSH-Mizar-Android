package me.shirazu.mizar.kit

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.MizarCoreException
import uniffi.mizar_ffi.MizarErrorInfo
import uniffi.mizar_ffi.PairingRouteInfo

/**
 * One way a pairing attempt can reach the computer.
 *
 * The plan ordering, per-route timeouts, dial URLs, descriptions and failure
 * wording live in `Mizar-Core` (`pairing_routes`, `pairing_route_*`,
 * `pairing_failure`, `pairing_describe_status`); the shell keeps the Kotlin
 * model and the transport loop.
 */
sealed interface PairingRoute {

    /** How long this route may take. */
    val timeoutMillis: Long

    /** The address to name when this route is logged or explained. */
    val address: String

    /** Straight to `host:port` — the same Wi-Fi, or a tailnet. */
    data class Direct(val authority: String) : PairingRoute {
        override val timeoutMillis: Long
            get() = withCore { core -> core.pairingRouteTimeoutSeconds(toCoreInfo()) * 1_000L }
        override val address: String get() = authority
    }

    /** Through a reverse tunnel; the room is part of the base URL. */
    data class Relay(val baseUrl: String) : PairingRoute {
        override val timeoutMillis: Long
            get() = withCore { core -> core.pairingRouteTimeoutSeconds(toCoreInfo()) * 1_000L }
        override val address: String get() = baseUrl
    }

    companion object {
        /** Enough for a direct address on a network that is going to answer at all. */
        const val DIRECT_TIMEOUT_MILLIS = 6_000L

        /** A relay that is reachable but slow is worth waiting for. */
        const val RELAY_TIMEOUT_MILLIS = 20_000L

        /**
         * The routes to try, in order.
         *
         * Direct first because the operator's own network is faster and involves
         * nobody else; the relay behind it because it is the route that still
         * works when the first one cannot.
         */
        fun plan(authority: String?, baseUrl: String?): List<PairingRoute> {
            val routed = withCore { core ->
                core.pairingRoutes(
                    authority = authority?.takeIf { it.isNotBlank() },
                    baseUrl = baseUrl?.takeIf { it.isNotBlank() },
                )
            }
            return routed.map { it.toPairingRoute() }
        }
    }
}

internal fun PairingRoute.toCoreInfo(): PairingRouteInfo = when (this) {
    is PairingRoute.Direct -> PairingRouteInfo.Direct(authority)
    is PairingRoute.Relay -> PairingRouteInfo.Relay(baseUrl)
}

internal fun PairingRouteInfo.toPairingRoute(): PairingRoute = when (this) {
    is PairingRouteInfo.Direct -> PairingRoute.Direct(authority)
    is PairingRouteInfo.Relay -> PairingRoute.Relay(baseUrl)
}

internal fun MizarErrorInfo.toMizarError(): MizarError =
    MizarError(code = code, message = message, retryable = retryable)

/** Which route answered, and the pairing it produced. */
data class PairingOutcome(
    val host: PairedHost,
    val route: PairingRoute,
)

/**
 * Every route a pairing tried, and why it stopped.
 *
 * One error rather than only the last failure, because the list of routes is what
 * turns "pairing failed" into a diagnosis: a pairing that never left the phone and
 * one that reached the relay and was refused look identical on screen.
 *
 * @property attempts every route that was dialled, in order.
 * @property finalError the answer to act on: the host's refusal when it answered,
 *   otherwise the last route's transport error.
 */
class PairingFailure(
    val attempts: List<Attempt>,
    val finalError: Throwable,
) : Exception(finalError.message, finalError) {

    /** One route that did not pair. */
    data class Attempt(val route: PairingRoute, val error: Throwable) {
        /** How this attempt reads in a log line. */
        val line: String get() = "${route.label} — ${error.message ?: error::class.simpleName}"
    }

    /** One line per route, for `activity.log`. */
    fun lines(): List<String> = attempts.map { it.line }
}

/** How a route reads in a log line, e.g. `direct 10.0.0.5:19390`. */
val PairingRoute.label: String
    get() = withCore { core -> core.pairingRouteDescription(toCoreInfo()) }
