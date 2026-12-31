package me.shirazu.mizar.kit.core

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import me.shirazu.mizar.kit.SessionIndex
import me.shirazu.mizar.kit.SessionRow
import me.shirazu.mizar.kit.WorkspaceRow
import me.shirazu.mizar.kit.WIRE_JSON
import uniffi.mizar_ffi.CatalogRequestInfo
import uniffi.mizar_ffi.DirectoryDecisionInfo
import uniffi.mizar_ffi.DirectorySnapshotInfo
import uniffi.mizar_ffi.SessionDirectoryCore

/**
 * Kotlin adapter over `Mizar-Core`'s [SessionDirectoryCore].
 *
 * The core owns host rows, historical rows, titles, workspaces, overlay rows,
 * catalog cursor and the prepared/committed request sequence. Android's persisted
 * [SessionIndex] carries epoch milliseconds and a flat workspace-path list, so this
 * adapter translates dates and workspace shapes at the boundary and keeps the
 * stored file format intact.
 */
class DirectoryCore {
    private val core = SessionDirectoryCore()

    fun snapshot(): DirectorySnapshotInfo = core.snapshot()

    fun clearAll(): DirectorySnapshotInfo = core.clearAll()

    fun setScope(engine: String?, surface: String?): DirectorySnapshotInfo =
        core.setScope(engine, surface)

    fun setHostId(hostId: String): DirectorySnapshotInfo = core.setHostId(hostId)

    fun adoptIndex(index: SessionIndex, nowMillis: Long): DirectorySnapshotInfo =
        core.adoptIndex(index.toCoreIndexJson(), coreReferenceSeconds(nowMillis))

    fun currentIndex(hostId: String, nowMillis: Long): SessionIndex? = runCatching {
        decodeCoreIndex(core.currentIndexJson(hostId, coreReferenceSeconds(nowMillis)))
    }.getOrNull()

    fun setHostRows(rows: List<SessionRow>): DirectorySnapshotInfo =
        core.setHostRows(rowsJson(rows))

    fun setWorkspaces(rows: List<WorkspaceRow>?): DirectorySnapshotInfo {
        val json = rows?.let { list ->
            WIRE_JSON.encodeToString(ListSerializer(WorkspaceRow.serializer()), list)
        }
        return core.setWorkspaces(json)
    }

    fun setTitle(sessionId: String, title: String): DirectorySnapshotInfo =
        core.setTitle(sessionId, title)

    fun mergeTitles(rows: List<SessionRow>): DirectorySnapshotInfo =
        core.mergeTitles(rowsJson(rows))

    fun setRunning(sessionId: String, running: Boolean): DirectorySnapshotInfo =
        core.setRunning(sessionId, running)

    fun setOverlay(entriesJson: String, markSessionsKnown: Boolean): DirectorySnapshotInfo =
        core.setOverlay(entriesJson, markSessionsKnown)

    fun setSessionsKnown(known: Boolean): DirectorySnapshotInfo = core.setSessionsKnown(known)

    fun setHasStoredIndex(has: Boolean): DirectorySnapshotInfo = core.setHasStoredIndex(has)

    fun noteWritten(nowMillis: Long): DirectorySnapshotInfo =
        core.noteWritten(coreReferenceSeconds(nowMillis))

    fun isLegacyScope(scopeKey: String): Boolean = core.isLegacyScope(scopeKey)

    fun noteLegacyScope(scopeKey: String) = core.noteLegacyScope(scopeKey)

    fun beginRequest(scopeKey: String, hostId: String): CatalogRequestInfo =
        core.beginRequest(scopeKey, hostId)

    fun prepareCatalog(
        requestId: ULong,
        currentScopeKey: String?,
        resultJson: String,
        allowCursorAdvance: Boolean,
        nowMillis: Long,
    ): DirectoryDecisionInfo = core.prepareCatalog(
        requestId,
        currentScopeKey,
        resultJson,
        allowCursorAdvance,
        coreReferenceSeconds(nowMillis),
    )

    fun prepareLegacyList(
        requestId: ULong,
        currentScopeKey: String?,
        items: List<SessionRow>,
        workspaceItems: List<WorkspaceRow>?,
        workspacesComplete: Boolean,
        nowMillis: Long,
    ): DirectoryDecisionInfo = core.prepareLegacyList(
        requestId,
        currentScopeKey,
        rowsJson(items),
        workspaceItems?.let { list ->
            WIRE_JSON.encodeToString(ListSerializer(WorkspaceRow.serializer()), list)
        },
        workspacesComplete,
        coreReferenceSeconds(nowMillis),
    )

    fun rejectPrepared(requestId: ULong) = core.rejectPrepared(requestId)

    fun commitPrepared(requestId: ULong, currentScopeKey: String?): DirectorySnapshotInfo? =
        core.commitPrepared(requestId, currentScopeKey)

    private fun rowsJson(rows: List<SessionRow>): String =
        WIRE_JSON.encodeToString(ListSerializer(SessionRow.serializer()), rows)

    companion object {
        /** `SessionIndex` epoch milliseconds to Swift reference-date seconds. */
        fun coreReferenceSeconds(epochMillis: Long): Double =
            epochMillis / 1000.0 - 978_307_200.0

        fun coreReferenceSecondsNow(): Double =
            coreReferenceSeconds(System.currentTimeMillis())

        fun epochMillis(referenceSeconds: Double): Long =
            ((referenceSeconds + 978_307_200.0) * 1000.0).toLong()

        /** The shared kernel's legacy merge, expressed over the Android model. */
        fun mergeLegacy(
            index: SessionIndex,
            legacy: List<SessionRow>,
            agentId: String?,
            nowMillis: Long,
        ): SessionIndex? = runCatching {
            val merged = withCore { core ->
                core.sessionDirectoryMergeLegacyJson(
                    indexJson = index.toCoreIndexJson(),
                    legacyJson = WIRE_JSON.encodeToString(
                        ListSerializer(SessionRow.serializer()),
                        legacy,
                    ),
                    agentId = agentId,
                    atReferenceSeconds = coreReferenceSeconds(nowMillis),
                )
            }
            decodeCoreIndex(merged)
        }.getOrNull()

        fun applyLegacyList(
            index: SessionIndex,
            legacy: List<SessionRow>,
            agentId: String?,
            nowMillis: Long,
        ): SessionIndex? = runCatching {
            val applied = withCore { core ->
                core.sessionDirectoryApplyLegacyListJson(
                    indexJson = index.toCoreIndexJson(),
                    legacyJson = WIRE_JSON.encodeToString(
                        ListSerializer(SessionRow.serializer()),
                        legacy,
                    ),
                    agentId = agentId,
                    atReferenceSeconds = coreReferenceSeconds(nowMillis),
                )
            }
            decodeCoreIndex(applied)
        }.getOrNull()

        fun archive(
            sessionId: String,
            index: SessionIndex,
            nowMillis: Long,
        ): SessionIndex? = runCatching {
            val archived = withCore { core ->
                core.sessionDirectoryArchiveJson(
                    sessionId,
                    index.toCoreIndexJson(),
                    coreReferenceSeconds(nowMillis),
                )
            }
            decodeCoreIndex(archived)
        }.getOrNull()

        fun applyCatalog(
            resultJson: String,
            index: SessionIndex,
            agentId: String?,
            nowMillis: Long,
        ): SessionIndex? = runCatching {
            val applied = withCore { core ->
                core.sessionDirectoryApplyCatalogJson(
                    resultJson,
                    index.toCoreIndexJson(),
                    agentId,
                    coreReferenceSeconds(nowMillis),
                )
            }
            decodeCoreIndex(applied)
        }.getOrNull()
    }
}

private fun SessionIndex.toCoreIndexJson(): String {
    val workspaces = if (workspacePaths.isEmpty()) null else JsonArray(
        workspacePaths.map { path ->
            JsonObject(
                mapOf(
                    "workspaceId" to JsonPrimitive(path),
                    "path" to JsonPrimitive(path),
                    "title" to JsonPrimitive(path.trimEnd('/').substringAfterLast('/').ifEmpty { path }),
                ),
            )
        },
    )
    val root = JsonObject(
        buildMap<String, kotlinx.serialization.json.JsonElement> {
            put("hostId", JsonPrimitive(hostId))
            put(
                "sessions",
                WIRE_JSON.encodeToJsonElement(
                    ListSerializer(SessionRow.serializer()),
                    sessions,
                ),
            )
            put(
                "titles",
                WIRE_JSON.encodeToJsonElement(
                    MapSerializer(String.serializer(), String.serializer()),
                    titles,
                ),
            )
            put("updatedAt", JsonPrimitive(DirectoryCore.coreReferenceSeconds(updatedAtMillis)))
            if (workspaces != null) put("workspaces", workspaces)
        },
    )
    return root.toString()
}

private fun decodeCoreIndex(json: String): SessionIndex? {
    val root = parseCoreObject(json) ?: return null
    val hostId = root.coreString("hostId") ?: return null
    val sessions = root["sessions"]?.let { element ->
        WIRE_JSON.decodeFromString(ListSerializer(SessionRow.serializer()), element.toString())
    }.orEmpty()
    val titles = root["titles"]?.let { element ->
        WIRE_JSON.decodeFromString(MapSerializer(String.serializer(), String.serializer()), element.toString())
    }.orEmpty()
    val workspaces = root["workspaces"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.let { element ->
        WIRE_JSON.decodeFromString(ListSerializer(WorkspaceRow.serializer()), element.toString())
    }.orEmpty()
    val updated = root.coreDouble("updatedAt")?.let(DirectoryCore::epochMillis) ?: System.currentTimeMillis()
    return SessionIndex(
        hostId = hostId,
        sessions = sessions,
        titles = titles,
        workspacePaths = workspaces.map { it.path },
        updatedAtMillis = updated,
    )
}
