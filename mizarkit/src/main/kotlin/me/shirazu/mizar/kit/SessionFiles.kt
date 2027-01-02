package me.shirazu.mizar.kit

import me.shirazu.mizar.kit.core.withCore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.coreArray
import me.shirazu.mizar.kit.core.coreBool
import me.shirazu.mizar.kit.core.coreInt
import me.shirazu.mizar.kit.core.coreString
import me.shirazu.mizar.kit.core.parseCoreArray
import me.shirazu.mizar.kit.core.parseCoreJson

/**
 * One session's own files: what it delivered, what it wrote or edited, and
 * what the operator has already opened.
 *
 * The folding rules live in `Mizar-Core` (`mizar-session`): path normalization,
 * git path matching and the delivered/modified bucket merge all run through
 * `files_normalize_path`, `files_match_git_index` and
 * `files_aggregate_outputs_json`. This file keeps the Kotlin models and the
 * preview-history tagging the app already draws.
 */

/**
 * The kinds of file preview this client can draw.
 *
 * Mirrors the Android app's `FilePreviewPolicy.kindOf` classification without
 * pulling any Android type into the kit: the extension decides, and the host's
 * preview hint is never the authority. Unknown extensions stay [OTHER] so the
 * file is still listed as a deliverable, just not pretended previewable.
 */
enum class PreviewKind(val badge: String) {
    MARKDOWN("MD"),
    TEXT("TXT"),
    IMAGE("IMG"),
    PDF("PDF"),
    DOCX("DOC"),
    OTHER("FILE"),
    ;

    /** Whether the preview page has a viewer for this kind. */
    val isPreviewable: Boolean get() = this != OTHER

    companion object {
        /** The kind a file name (with or without its directory) implies. */
        fun fromFileName(fileName: String): PreviewKind {
            val name = fileName.substringAfterLast('/').substringAfterLast('\\')
            val extension = name.substringAfterLast('.', "").lowercase()
            return when (extension) {
                "md", "markdown" -> MARKDOWN
                "txt", "log", "json", "yaml", "yml", "toml", "ini", "csv",
                "kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "css", "html", "xml",
                "sh", "bat", "ps1", "sql", "gradle", "properties",
                -> TEXT
                "png", "jpg", "jpeg", "webp", "gif", "bmp" -> IMAGE
                "pdf" -> PDF
                "docx" -> DOCX
                else -> OTHER
            }
        }

        /** Map the kernel's wire kind back to the shell model. */
        internal fun fromWire(kind: String?): PreviewKind = when (kind) {
            "markdown" -> MARKDOWN
            "pdf" -> PDF
            "word" -> DOCX
            "image" -> IMAGE
            "text", "source" -> TEXT
            else -> OTHER
        }
    }
}

/** One file this session produced or changed. */
data class SessionOutputFile(
    /** Normalized path, or a fallback key when a legacy host named only a basename. */
    val id: String,
    /** The best known path for display. */
    val path: String,
    /**
     * A path `file.stat` / `file.read` can ask for.
     *
     * `null` only for a basename-only modified action that matched neither a
     * delivered file nor a single git path.
     */
    val previewPath: String?,
    val fileName: String,
    val directory: String?,
    val kind: PreviewKind,
    val delivered: DeliveredFile?,
    val isModified: Boolean,
    val isCreated: Boolean,
    val addedLines: Int,
    val deletedLines: Int,
    val latestTurn: Int?,
) {
    /** Whether the model formally delivered this file. */
    val isDelivered: Boolean get() = delivered != null

    /** The model's delivery note, when it wrote one. */
    val detail: String? get() = delivered?.description

    /** Whether the line counts are real changes rather than a `+0 -0` artifact. */
    val hasLineDelta: Boolean get() = addedLines != 0 || deletedLines != 0

    /**
     * The `+增 -删` label, or `null` when both counts are zero.
     *
     * The row then shows 新建 / 已修改 from [isCreated] / [isModified] instead of a
     * fake `+0 -0`.
     */
    val lineDeltaText: String?
        get() = if (hasLineDelta) "+$addedLines -$deletedLines" else null
}

/** One remembered preview, plus whether its bytes are still on this phone. */
data class SessionPreviewRecord(
    val item: PreviewHistoryItem,
    val isCachedOffline: Boolean,
) {
    val id: String get() = item.id
}

/** The pills above the files page. */
enum class SessionFilesFilter {
    ALL,
    DELIVERED,
    MODIFIED,
    PREVIEW_HISTORY,
}

/** The files page's model: outputs first, then the preview history. */
data class SessionFilesSnapshot(
    val outputs: List<SessionOutputFile>,
    val previewHistory: List<SessionPreviewRecord>,
) {
    val deliveredOutputs: List<SessionOutputFile> get() = outputs.filter { it.isDelivered }
    val modifiedOutputs: List<SessionOutputFile> get() = outputs.filter { it.isModified || it.isCreated }

    val deliveredCount: Int get() = deliveredOutputs.size
    val modifiedCount: Int get() = modifiedOutputs.size
    val previewCount: Int get() = previewHistory.size
    val outputCount: Int get() = outputs.size

    /** The output rows a filter pill selects. Preview history is a separate section. */
    fun filteredOutputs(filter: SessionFilesFilter): List<SessionOutputFile> = when (filter) {
        SessionFilesFilter.ALL -> outputs
        SessionFilesFilter.DELIVERED -> deliveredOutputs
        SessionFilesFilter.MODIFIED -> modifiedOutputs
        SessionFilesFilter.PREVIEW_HISTORY -> emptyList()
    }

    /** The preview history rows a filter pill selects. */
    fun filteredHistory(filter: SessionFilesFilter): List<SessionPreviewRecord> = when (filter) {
        SessionFilesFilter.PREVIEW_HISTORY -> previewHistory
        else -> emptyList()
    }

    /** The badge count for a filter pill. */
    fun count(filter: SessionFilesFilter): Int = when (filter) {
        SessionFilesFilter.ALL -> outputCount
        SessionFilesFilter.DELIVERED -> deliveredCount
        SessionFilesFilter.MODIFIED -> modifiedCount
        SessionFilesFilter.PREVIEW_HISTORY -> previewCount
    }

    /** The short history shown in the "全部" view; the full list switches to its own pill. */
    fun recentPreviewHistory(limit: Int = PREVIEW_HISTORY_PREVIEW_LIMIT): List<SessionPreviewRecord> =
        previewHistory.take(limit.coerceAtLeast(0))

    companion object {
        /** How many preview rows the "全部" view shows before "查看全部 N 条". */
        const val PREVIEW_HISTORY_PREVIEW_LIMIT: Int = 5

        val EMPTY: SessionFilesSnapshot = SessionFilesSnapshot(emptyList(), emptyList())
    }
}

/** Pure folding of a session's turns, narrative, and preview history. */
object SessionFilesAggregator {

    /**
     * A path the phone can compare across a delivered card, a narrative action,
     * and a git entry.
     */
    fun normalizePath(raw: String, workspaceRoot: String? = null): String =
        withCore { core -> core.filesNormalizePath(raw, workspaceRoot) }

    /**
     * The git path a preview path names, when it names one.
     *
     * @return the matching entry from [gitPaths] as given, or `null`.
     */
    fun matchGitPath(
        previewPath: String,
        gitPaths: Collection<String>,
        workspaceRoot: String? = null,
    ): String? {
        val paths = gitPaths.toList()
        val index = matchIndex(previewPath, paths, workspaceRoot)
        return if (index in paths.indices) paths[index] else null
    }

    /**
     * The same matching rule over the working tree's file entries.
     *
     * @return the matching [WorkspaceGitFileEntry] (with its line counts), or
     *   `null` when the preview path names none.
     */
    @JvmName("matchGitPathEntry")
    fun matchGitPath(
        previewPath: String,
        entries: Collection<WorkspaceGitFileEntry>,
        workspaceRoot: String? = null,
    ): WorkspaceGitFileEntry? = matchGitEntry(previewPath, entries, workspaceRoot) { it.path }

    /**
     * The same matching rule over typed git entries, so a later Git detail model
     * can be matched without flattening it to a path first.
     */
    fun <T> matchGitEntry(
        previewPath: String,
        entries: Collection<T>,
        workspaceRoot: String? = null,
        pathOf: (T) -> String,
    ): T? {
        val list = entries.toList()
        val paths = list.map(pathOf)
        val index = matchIndex(previewPath, paths, workspaceRoot)
        return if (index in list.indices) list[index] else null
    }

    private fun matchIndex(
        previewPath: String,
        paths: List<String>,
        workspaceRoot: String?,
    ): Int {
        val json = JsonArray(paths.map { kotlinx.serialization.json.JsonPrimitive(it) }).toString()
        val index = withCore { core ->
            core.filesMatchGitIndex(previewPath, json, workspaceRoot)
        }
        return index.toInt()
    }

    /**
     * Fold one session into the files page's snapshot.
     *
     * Delivered files and write/edit actions that share a normalized path
     * become one row. Delivered rows come first, most recent delivery first;
     * modified-only rows follow, most recent action first. Preview history is
     * copied in the order it was given and tagged with the cache set.
     */
    fun aggregate(
        turns: List<ConversationTurn>,
        narrative: NarrativeState?,
        previewHistory: List<PreviewHistoryItem>,
        cachedIds: Set<String>,
        workspaceRoot: String? = null,
        gitPaths: Collection<String> = emptyList(),
    ): SessionFilesSnapshot {
        val history = previewHistory.map { item ->
            SessionPreviewRecord(item = item, isCachedOffline = cachedIds.contains(item.id))
        }
        val turnsJson = JsonArray(
            turns.map { turn ->
                val files = JsonArray(
                    turn.deliverables.map { file ->
                        JsonObject(
                            buildMap<String, kotlinx.serialization.json.JsonElement> {
                                put("path", kotlinx.serialization.json.JsonPrimitive(file.path))
                                if (file.description != null) {
                                    put("detail", kotlinx.serialization.json.JsonPrimitive(file.description))
                                }
                            },
                        )
                    },
                )
                JsonObject(
                    buildMap<String, kotlinx.serialization.json.JsonElement> {
                        put("turn", turn.turn?.let { kotlinx.serialization.json.JsonPrimitive(it) } ?: JsonNull)
                        put("lastTurn", JsonNull)
                        put("files", files)
                    },
                )
            },
        ).toString()
        val narrativeJson = if (narrative == null) {
            "null"
        } else {
            JsonArray(narrative.segments.map { NarrativeJson.encodeSegment(it) }).toString()
        }
        val gitJson = JsonArray(
            gitPaths.map { kotlinx.serialization.json.JsonPrimitive(it) },
        ).toString()
        val outputJson = withCore { core ->
            core.filesAggregateOutputsJson(
                turnsJson = turnsJson,
                narrativeJson = narrativeJson,
                workspaceRoot = workspaceRoot,
                gitPathsJson = gitJson,
            )
        }
        val outputs = parseCoreArray(outputJson)?.mapNotNull(::decodeOutput).orEmpty()
        return SessionFilesSnapshot(outputs = outputs, previewHistory = history)
    }

    private fun decodeOutput(element: kotlinx.serialization.json.JsonElement): SessionOutputFile? {
        val obj = element as? JsonObject ?: return null
        val id = obj.coreString("id") ?: return null
        val path = obj.coreString("path") ?: return null
        val previewPath = obj.coreString("previewPath")
        val fileName = obj.coreString("fileName") ?: path.substringAfterLast('/')
        val directory = obj.coreString("directory")
        val kind = PreviewKind.fromWire(obj.coreString("kind"))
        val deliveredElement = obj["delivered"] as? JsonObject
        val delivered = deliveredElement?.let { delivered ->
            val deliveredPath = delivered.coreString("path") ?: return@let null
            DeliveredFile(
                path = deliveredPath,
                description = delivered.coreString("detail"),
            )
        }
        return SessionOutputFile(
            id = id,
            path = path,
            previewPath = previewPath,
            fileName = fileName,
            directory = directory,
            kind = kind,
            delivered = delivered,
            isModified = obj.coreBool("isModified") ?: false,
            isCreated = obj.coreBool("isCreated") ?: false,
            addedLines = obj.coreInt("addedLines")?.toInt() ?: 0,
            deletedLines = obj.coreInt("deletedLines")?.toInt() ?: 0,
            latestTurn = obj.coreInt("latestTurn")?.toInt(),
        )
    }
}
