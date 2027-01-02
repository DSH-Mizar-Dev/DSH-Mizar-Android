package me.shirazu.mizar.kit.net

import me.shirazu.mizar.kit.core.withCore
import me.shirazu.mizar.kit.core.MizarCore
import uniffi.mizar_ffi.CandidateInfo
import uniffi.mizar_ffi.SignalMessageInfo

/**
 * Signaling JSON, candidates and NAT-PMP/UPnP codecs for MizarNet.
 *
 * Canonical sorted-key JSON, candidate ordering and UPnP XML construction all
 * run in `Mizar-Core`; the shell keeps the WebSocket and UDP transports.
 */
object MizarNetSignal {

    fun encode(message: SignalMessageInfo): String =
        withCore { core -> core.mizarNetSignalEncode(message) }

    fun decode(text: String): SignalMessageInfo? = runCatching {
        withCore { core -> core.mizarNetSignalDecode(text) }
    }.getOrNull()

    fun sortCandidates(candidates: List<CandidateInfo>): List<CandidateInfo> =
        withCore { core -> core.mizarNetSortCandidates(candidates) }

    fun natpmpRequest(internalPort: Int, suggested: Int, lifetime: Long): ByteArray =
        withCore { core ->
            core.mizarNetNatpmpRequest(internalPort.toUShort(), suggested.toUShort(), lifetime.toUInt())
        }

    fun natpmpDecode(data: ByteArray) =
        withCore { core -> core.mizarNetNatpmpDecode(data) }

    fun upnpEscape(value: String): String =
        withCore { core -> core.mizarNetUpnpEscape(value) }

    fun upnpSoapEnvelope(
        action: String,
        serviceType: String,
        argumentNames: List<String>,
        argumentValues: List<String>,
    ): String? = runCatching {
        withCore { core ->
            core.mizarNetUpnpSoapEnvelope(action, serviceType, argumentNames, argumentValues)
        }
    }.getOrNull()

    fun upnpAddPortMappingBody(
        serviceType: String,
        externalPort: Int,
        internalPort: Int,
        localAddress: String,
        lifetime: Long,
    ): String = withCore { core ->
        core.mizarNetUpnpAddPortMappingBody(
            serviceType,
            externalPort.toUShort(),
            internalPort.toUShort(),
            localAddress,
            lifetime.toUInt(),
        )
    }

    fun upnpErrorCode(xml: String): String =
        withCore { core -> core.mizarNetUpnpErrorCode(xml) }

    fun upnpParseDescription(xml: String, location: String) =
        withCore { core -> core.mizarNetUpnpParseDescription(xml, location) }

    fun upnpSsdpSearch(): String =
        withCore { core -> core.mizarNetUpnpSsdpSearch() }

    fun upnpSsdpLocation(text: String): String? =
        withCore { core -> core.mizarNetUpnpSsdpLocation(text) }

    fun upnpRenewIntervalMs(lifetime: Long): Long =
        withCore { core -> core.mizarNetUpnpRenewIntervalMs(lifetime.toUInt()).toLong() }

    fun upnpServiceTypes(): List<String> =
        withCore { core -> core.mizarNetUpnpServiceTypes() }
}
