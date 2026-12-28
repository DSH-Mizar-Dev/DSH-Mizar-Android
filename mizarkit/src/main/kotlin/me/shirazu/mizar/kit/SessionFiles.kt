package me.shirazu.mizar.kit

/**
 * One session's own files: what it delivered, what it wrote or edited, and
 * what the operator has already opened.
 *
 * Ported from iOS `SessionFiles.swift`. The decisions that would be wrong if a
 * view made them — which path is the same file, which row wins, whether a line
 * delta is real — live here as pure values so the JVM suite can pin them.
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
     *
     * Spaces go, a leading `./` goes, and a non-empty workspace root is stripped
     * so `/repo/a/b.swift` and `a/b.swift` are the same file. Case is preserved,
     * matching iOS: the host owns filesystem case semantics.
     */
    fun normalizePath(raw: String, workspaceRoot: String? = null): String {
        var value = raw.trim()
        while (value.startsWith("./")) {
            value = value.removePrefix("./")
        }
        val root = normalizedRoot(workspaceRoot)
        if (root != null) {
            if (value == root) return ""
            val prefix = "$root/"
            if (value.startsWith(prefix)) {
                value = value.removePrefix(prefix)
            }
        }
        while (value.startsWith("./")) {
            value = value.removePrefix("./")
        }
        return value
    }

    /**
     * The git path a preview path names, when it names one.
     *
     * Exact after normalization wins. An absolute preview path may also match
     * the suffix `/<entry>` when the workspace root was not available to strip.
     * Several suffix hits resolve to the longest unique path.
     *
     * @return the matching entry from [gitPaths] as given, or `null`.
     */
    fun matchGitPath(
        previewPath: String,
        gitPaths: Collection<String>,
        workspaceRoot: String? = null,
    ): String? = matchGitEntry(previewPath, gitPaths, workspaceRoot) { it }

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
        val normalized = normalizePath(previewPath, workspaceRoot)
        if (normalized.isNotEmpty()) {
            entries.firstOrNull { normalizePath(pathOf(it), workspaceRoot) == normalized }
                ?.let { return it }
        }
        val raw = previewPath.trim()
        if (!raw.startsWith("/")) return null
        val matches = entries.filter { entry ->
            val entryPath = pathOf(entry).trim()
            entryPath.isNotEmpty() && raw.endsWith("/$entryPath")
        }
        val longest = matches.maxByOrNull { pathOf(it).length } ?: return null
        val longestLength = pathOf(longest).length
        val tied = matches.filter { pathOf(it).length == longestLength }
        return if (tied.size == 1) longest else null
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
        val fold = Fold(workspaceRoot, gitPaths)
        fold.recordDelivered(turns)
        if (narrative != null) {
            for (segment in narrative.orderedSegments) {
                fold.record(segment.items, segment.turn)
            }
        }
        val outputs = fold.orderedOutputs()
        val history = previewHistory.map { item ->
            SessionPreviewRecord(item = item, isCachedOffline = cachedIds.contains(item.id))
        }
        return SessionFilesSnapshot(outputs = outputs, previewHistory = history)
    }

    // MARK: - Folding

    private class Fold(
        private val workspaceRoot: String?,
        private val gitPaths: Collection<String>,
    ) {
        private val buckets = LinkedHashMap<String, Bucket>()
        private var appearance = 0

        fun recordDelivered(turns: List<ConversationTurn>) {
            for (turn in turns) {
                val turnNumber = turn.turn
                for (file in turn.deliverables) {
                    appearance += 1
                    val normalized = normalizePath(file.path, workspaceRoot)
                    val key = if (normalized.isEmpty()) fallbackKey(file.name) else normalized
                    val bucket = buckets.getOrPut(key) { Bucket(key) }
                    val display = displayPath(normalized, file.path)
                    bucket.path = display
                    bucket.previewPath = display
                    val previous = bucket.deliveryAppearance
                    bucket.delivered = newerDetail(bucket.delivered, file, appearance, previous)
                    bucket.deliveryTurn = later(bucket.deliveryTurn, turnNumber)
                    bucket.deliveryAppearance = appearance
                    bucket.latestTurn = later(bucket.latestTurn, turnNumber)
                }
            }
        }

        fun record(actions: List<NarrativeAction>, turn: Int?) {
            for (action in actions) {
                if (action.kind == NarrativeActionKind.WRITE || action.kind == NarrativeActionKind.EDIT) {
                    appearance += 1
                    apply(action, turn)
                }
                if (action.children.isNotEmpty()) {
                    record(action.children, turn)
                }
            }
        }

        private fun apply(action: NarrativeAction, turn: Int?) {
            val resolved = resolve(action, buckets.values.map { it.path })
            val bucket = buckets.getOrPut(resolved.key) { Bucket(resolved.key) }
            if (bucket.path.isEmpty()) {
                bucket.path = resolved.display
            }
            if (bucket.previewPath == null) {
                bucket.previewPath = resolved.previewPath
            }
            if (action.kind == NarrativeActionKind.WRITE) {
                bucket.isCreated = true
            }
            if (action.kind == NarrativeActionKind.EDIT) {
                bucket.isModified = true
            }
            bucket.addedLines += action.addedLines ?: 0
            bucket.deletedLines += action.deletedLines ?: 0
            bucket.latestTurn = later(bucket.latestTurn, turn)
            bucket.touchTurn = later(bucket.touchTurn, turn)
            bucket.touchAppearance = appearance
            if (bucket.delivered == null && resolved.previewPath != null) {
                bucket.path = displayPath(
                    normalizePath(resolved.previewPath, workspaceRoot),
                    resolved.previewPath,
                )
            }
        }

        private fun resolve(action: NarrativeAction, sessionPaths: List<String>): ResolvedPath {
            val filePath = action.filePath?.trim()
            if (!filePath.isNullOrEmpty()) {
                return pathResult(filePath, workspaceRoot)
            }
            val target = action.target?.trim()
            if (!target.isNullOrEmpty() && target.contains('/')) {
                return pathResult(target, workspaceRoot)
            }
            val basename = target.orEmpty()
            if (basename.isNotEmpty()) {
                val match = uniquePath(basename, sessionPaths, workspaceRoot)
                    ?: uniquePath(basename, gitPaths, workspaceRoot)
                if (match != null) {
                    return pathResult(match, workspaceRoot)
                }
            }
            val name = basename.ifEmpty { "file" }
            return ResolvedPath(key = fallbackKey(name), display = name, previewPath = null)
        }

        fun orderedOutputs(): List<SessionOutputFile> {
            val delivered = buckets.values
                .filter { it.delivered != null }
                .sortedWith { lhs, rhs ->
                    compareRecency(
                        lhs.deliveryTurn,
                        lhs.deliveryAppearance,
                        rhs.deliveryTurn,
                        rhs.deliveryAppearance,
                    )
                }
            val modified = buckets.values
                .filter { it.delivered == null && (it.isModified || it.isCreated) }
                .sortedWith { lhs, rhs ->
                    compareRecency(
                        lhs.touchTurn,
                        lhs.touchAppearance,
                        rhs.touchTurn,
                        rhs.touchAppearance,
                    )
                }
            return (delivered + modified).map(::output)
        }
    }

    private class Bucket(val key: String) {
        var path: String = ""
        var previewPath: String? = null
        var delivered: DeliveredFile? = null
        var isModified: Boolean = false
        var isCreated: Boolean = false
        var addedLines: Int = 0
        var deletedLines: Int = 0
        var latestTurn: Int? = null
        var deliveryTurn: Int? = null
        var deliveryAppearance: Int = 0
        var touchTurn: Int? = null
        var touchAppearance: Int = 0
    }

    private data class ResolvedPath(
        val key: String,
        val display: String,
        val previewPath: String?,
    )

    private fun pathResult(raw: String, workspaceRoot: String?): ResolvedPath {
        val normalized = normalizePath(raw, workspaceRoot)
        val display = displayPath(normalized, raw)
        val key = if (normalized.isEmpty()) fallbackKey(lastPathComponent(raw)) else normalized
        return ResolvedPath(key = key, display = display, previewPath = display)
    }

    private fun uniquePath(
        basename: String,
        candidates: Collection<String>,
        workspaceRoot: String?,
    ): String? {
        val matches = LinkedHashMap<String, String>()
        for (candidate in candidates) {
            val normalized = normalizePath(candidate, workspaceRoot)
            if (normalized.isEmpty()) continue
            if (lastPathComponent(normalized) != basename) continue
            if (!matches.containsKey(normalized)) {
                matches[normalized] = candidate
            }
        }
        return if (matches.size == 1) matches.values.first() else null
    }

    /** Newest turn first. The same turn keeps the later appearance first. */
    private fun compareRecency(
        turn: Int?,
        appearance: Int,
        otherTurn: Int?,
        otherAppearance: Int,
    ): Int {
        val left = turn ?: Int.MIN_VALUE
        val right = otherTurn ?: Int.MIN_VALUE
        if (left != right) return right.compareTo(left)
        return otherAppearance.compareTo(appearance)
    }

    private fun output(bucket: Bucket): SessionOutputFile {
        val path = if (bucket.path.isEmpty()) bucket.key else bucket.path
        val (fileName, directory) = split(path)
        return SessionOutputFile(
            id = bucket.key,
            path = path,
            previewPath = bucket.previewPath,
            fileName = fileName,
            directory = directory,
            kind = PreviewKind.fromFileName(fileName),
            delivered = bucket.delivered,
            isModified = bucket.isModified,
            isCreated = bucket.isCreated,
            addedLines = bucket.addedLines,
            deletedLines = bucket.deletedLines,
            latestTurn = bucket.latestTurn,
        )
    }

    private fun split(path: String): Pair<String, String?> {
        val value = if (path.endsWith("/")) path.dropLast(1) else path
        val slash = value.lastIndexOf('/')
        val rawName = if (slash >= 0) value.substring(slash + 1) else value
        val fileName = rawName.ifEmpty { path }
        val rawDirectory = when {
            slash < 0 -> ""
            slash == 0 -> "/"
            else -> value.substring(0, slash)
        }
        val directory = if (rawDirectory.isEmpty() || rawDirectory == ".") null else rawDirectory
        return fileName to directory
    }

    private fun displayPath(normalized: String, raw: String): String {
        if (normalized.isNotEmpty()) return normalized
        val trimmed = raw.trim()
        return if (trimmed.isEmpty()) raw else trimmed
    }

    private fun newerDetail(
        existing: DeliveredFile?,
        incoming: DeliveredFile,
        appearance: Int,
        previous: Int,
    ): DeliveredFile {
        if (existing == null) return incoming
        return if (appearance >= previous) {
            DeliveredFile(incoming.path, incoming.description ?: existing.description)
        } else {
            DeliveredFile(existing.path, existing.description ?: incoming.description)
        }
    }

    private fun later(current: Int?, next: Int?): Int? = when {
        current == null -> next
        next == null -> current
        else -> maxOf(current, next)
    }

    private fun fallbackKey(name: String): String = "name:$name"

    private fun lastPathComponent(path: String): String {
        val value = if (path.endsWith("/")) path.dropLast(1) else path
        return value.substringAfterLast('/')
    }

    private fun normalizedRoot(workspaceRoot: String?): String? {
        var root = workspaceRoot?.trim() ?: return null
        if (root.isEmpty()) return null
        while (root.endsWith("/") && root.length > 1) {
            root = root.dropLast(1)
        }
        while (root.startsWith("./")) {
            root = root.removePrefix("./")
        }
        return root.ifEmpty { null }
    }
}
