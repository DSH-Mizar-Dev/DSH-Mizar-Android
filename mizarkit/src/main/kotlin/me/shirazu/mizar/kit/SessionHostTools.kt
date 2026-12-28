package me.shirazu.mizar.kit

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject

/**
 * The P1-2 host tools: background tasks, the detailed working-tree read and one
 * file's unified diff.
 *
 * Ported from iOS `SessionBackgroundTask.swift` and `WorkspaceGit.swift`. The wire
 * shapes follow the desktop host (`crates/agi-mizar/src/server.rs` and `git.rs`):
 * timestamps are epoch milliseconds, optional fields are omitted or `null` on the
 * wire, and an unknown status must not throw an otherwise useful answer away.
 */

// ── session.backgroundTasks ──────────────────────────────────────────────────

/**
 * How far a background task has got.
 *
 * Unknown wire values degrade to [FAILED], matching iOS: a newer host cannot throw
 * the whole frame away, and a finished job must never be drawn as still running.
 */
@Serializable(with = SessionBackgroundTaskStatusSerializer::class)
enum class SessionBackgroundTaskStatus(val wire: String) {
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    KILLED("killed"),
    ;

    val isRunning: Boolean get() = this == RUNNING

    companion object {
        /**
         * Read the host's status spelling, including the aliases iOS accepts.
         *
         * `in_progress`/`pending`/`started` are running, `complete`/`done`/`success`/
         * `succeeded` completed, `cancelled`/`canceled`/`stopped`/`terminated` killed;
         * anything else (including absent) is [FAILED].
         */
        fun fromWire(raw: String?): SessionBackgroundTaskStatus {
            val normalized = raw?.trim()?.lowercase(java.util.Locale.ROOT) ?: return FAILED
            return when (normalized) {
                "running", "in_progress", "in-progress", "pending", "started" -> RUNNING
                "completed", "complete", "done", "success", "succeeded" -> COMPLETED
                "killed", "cancelled", "canceled", "stopped", "terminated" -> KILLED
                "failed", "error", "failure" -> FAILED
                else -> FAILED
            }
        }
    }
}

/** One background task a session is running, or has finished. */
@Serializable(with = SessionBackgroundTaskSerializer::class)
data class SessionBackgroundTask(
    val id: String,
    val kind: String = "",
    val label: String = "",
    val status: SessionBackgroundTaskStatus = SessionBackgroundTaskStatus.FAILED,
    /** Epoch **milliseconds**, as the host sends it. */
    val startedAt: Long = 0L,
    /** Epoch **milliseconds**, once the task settled. */
    val finishedAt: Long? = null,
    val detail: String? = null,
    val exitCode: Int? = null,
) {
    val isRunning: Boolean get() = status.isRunning

    /** Alias with the unit in the name, for callers formatting durations. */
    val startedAtMillis: Long get() = startedAt
    val finishedAtMillis: Long? get() = finishedAt

    companion object {
        /** Running tasks first, newest start first; finished tasks by end (or start) time. */
        fun ordered(tasks: List<SessionBackgroundTask>): List<SessionBackgroundTask> {
            val running = tasks.filter { it.isRunning }.sortedByDescending { it.startedAt }
            val finished = tasks.filterNot { it.isRunning }
                .sortedByDescending { it.finishedAt ?: it.startedAt }
            return running + finished
        }

        /**
         * Overlay newer observations on an existing list without walking a terminal
         * status back to running.
         *
         * Mirrors desktop `agi-engine-dsh/src/jobs.rs::merge`: a task keeps its first
         * non-empty label/kind/start, progress moves forward, and a settled row only
         * accepts another settlement that is at least as new. The result is ordered
         * by [ordered].
         */
        fun merge(
            existing: List<SessionBackgroundTask>,
            incoming: List<SessionBackgroundTask>,
        ): List<SessionBackgroundTask> {
            val jobs = LinkedHashMap<String, SessionBackgroundTask>()
            for (task in existing) upsert(jobs, task)
            for (task in incoming) upsert(jobs, task)
            return ordered(jobs.values.toList())
        }

        private fun upsert(
            jobs: MutableMap<String, SessionBackgroundTask>,
            incoming: SessionBackgroundTask,
        ) {
            val existing = jobs[incoming.id]
            if (existing == null) {
                jobs[incoming.id] = incoming
                return
            }
            var merged = existing
            if (merged.label.isEmpty() && incoming.label.isNotEmpty()) {
                merged = merged.copy(label = incoming.label)
            }
            if (merged.kind.isEmpty() && incoming.kind.isNotEmpty()) {
                merged = merged.copy(kind = incoming.kind)
            }
            if (merged.startedAt == 0L && incoming.startedAt != 0L) {
                merged = merged.copy(startedAt = incoming.startedAt)
            }
            if (!adoptsProgress(merged, incoming)) {
                jobs[incoming.id] = merged
                return
            }
            merged = merged.copy(
                status = incoming.status,
                finishedAt = incoming.finishedAt ?: merged.finishedAt,
                detail = incoming.detail ?: merged.detail,
                exitCode = incoming.exitCode ?: merged.exitCode,
            )
            jobs[incoming.id] = merged
        }

        /** A running row accepts any observation; a settled row never returns to running. */
        private fun adoptsProgress(
            existing: SessionBackgroundTask,
            incoming: SessionBackgroundTask,
        ): Boolean {
            val existingDone = !existing.isRunning
            val incomingDone = !incoming.isRunning
            return when {
                !existingDone -> true
                !incomingDone -> false
                else -> {
                    val existingAt = existing.finishedAt ?: existing.startedAt
                    val incomingAt = incoming.finishedAt ?: incoming.startedAt
                    incomingAt >= existingAt
                }
            }
        }
    }
}

/** The `session.backgroundTasks` answer. */
@Serializable(with = SessionBackgroundTasksFrameSerializer::class)
data class SessionBackgroundTasksFrame(
    val sessionId: String = "",
    val tasks: List<SessionBackgroundTask> = emptyList(),
)

object SessionBackgroundTaskStatusSerializer : KSerializer<SessionBackgroundTaskStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("SessionBackgroundTaskStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: SessionBackgroundTaskStatus) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): SessionBackgroundTaskStatus =
        SessionBackgroundTaskStatus.fromWire(decoder.decodeString())
}

// ── session.workspaceGitDetail / session.workspaceGitDiff ────────────────────

/**
 * One changed file's kind of change against HEAD.
 *
 * An unknown value decodes as [MODIFIED] so a newer host does not blank the list,
 * matching iOS `WorkspaceGitFileStatus`.
 */
@Serializable(with = WorkspaceGitFileStatusSerializer::class)
enum class WorkspaceGitFileStatus(val wire: String) {
    MODIFIED("modified"),
    ADDED("added"),
    DELETED("deleted"),
    RENAMED("renamed"),
    COPIED("copied"),
    UNTRACKED("untracked"),
    ;

    companion object {
        fun fromWire(raw: String?): WorkspaceGitFileStatus =
            entries.firstOrNull { it.wire == raw } ?: MODIFIED
    }
}

/** One file in a working tree's change list. */
@Serializable(with = WorkspaceGitFileEntrySerializer::class)
data class WorkspaceGitFileEntry(
    val path: String = "",
    val oldPath: String? = null,
    val status: WorkspaceGitFileStatus = WorkspaceGitFileStatus.MODIFIED,
    val additions: Int = 0,
    val deletions: Int = 0,
    val isBinary: Boolean = false,
) {
    val id: String get() = path
}

/** The detailed working-tree answer behind `session.workspaceGitDetail`. */
@Serializable(with = WorkspaceGitDetailSerializer::class)
data class WorkspaceGitDetail(
    val branch: String? = null,
    val detached: Boolean = false,
    val head: String? = null,
    val files: Int = 0,
    val additions: Int = 0,
    val deletions: Int = 0,
    val truncated: Boolean = false,
    val entries: List<WorkspaceGitFileEntry> = emptyList(),
) {
    /** The same figures in the summary shape `session.workspaceGit` uses. */
    val summary: WorkspaceGitStatus
        get() = WorkspaceGitStatus(files = files, additions = additions, deletions = deletions)
}

/** The host's answer to `session.workspaceGitDetail`. `detail == null` means no repository. */
@Serializable(with = SessionWorkspaceGitDetailResultSerializer::class)
data class SessionWorkspaceGitDetailResult(
    val sessionId: String = "",
    val detail: WorkspaceGitDetail? = null,
)

/** One file's unified patch, as the host computed it. */
@Serializable(with = WorkspaceGitFileDiffSerializer::class)
data class WorkspaceGitFileDiff(
    val path: String = "",
    val status: WorkspaceGitFileStatus = WorkspaceGitFileStatus.MODIFIED,
    val additions: Int = 0,
    val deletions: Int = 0,
    val isBinary: Boolean = false,
    val truncated: Boolean = false,
    /** Unified diff text; empty when [isBinary] or when there is nothing to show. */
    val patch: String = "",
)

/** The host's answer to `session.workspaceGitDiff`. `diff == null` means no diff to report. */
@Serializable(with = SessionWorkspaceGitDiffResultSerializer::class)
data class SessionWorkspaceGitDiffResult(
    val sessionId: String = "",
    val diff: WorkspaceGitFileDiff? = null,
)

object WorkspaceGitFileStatusSerializer : KSerializer<WorkspaceGitFileStatus> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("WorkspaceGitFileStatus", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: WorkspaceGitFileStatus) {
        encoder.encodeString(value.wire)
    }

    override fun deserialize(decoder: Decoder): WorkspaceGitFileStatus =
        WorkspaceGitFileStatus.fromWire(decoder.decodeString())
}

object SessionBackgroundTaskSerializer :
    HostToolElementSerializer<SessionBackgroundTask>("SessionBackgroundTask") {
    override fun toJson(value: SessionBackgroundTask): JsonElement = encodeBackgroundTask(value)
    override fun fromJson(element: JsonElement): SessionBackgroundTask? =
        decodeBackgroundTask(element)
}

object SessionBackgroundTasksFrameSerializer :
    HostToolElementSerializer<SessionBackgroundTasksFrame>("SessionBackgroundTasksFrame") {
    override fun toJson(value: SessionBackgroundTasksFrame): JsonElement = encodeBackgroundTasksFrame(value)
    override fun fromJson(element: JsonElement): SessionBackgroundTasksFrame? =
        decodeBackgroundTasksFrame(element)
}

object WorkspaceGitFileEntrySerializer :
    HostToolElementSerializer<WorkspaceGitFileEntry>("WorkspaceGitFileEntry") {
    override fun toJson(value: WorkspaceGitFileEntry): JsonElement = encodeGitFileEntry(value)
    override fun fromJson(element: JsonElement): WorkspaceGitFileEntry? =
        decodeGitFileEntry(element)
}

object WorkspaceGitDetailSerializer :
    HostToolElementSerializer<WorkspaceGitDetail>("WorkspaceGitDetail") {
    override fun toJson(value: WorkspaceGitDetail): JsonElement = encodeGitDetail(value)
    override fun fromJson(element: JsonElement): WorkspaceGitDetail? = decodeGitDetail(element)
}

object SessionWorkspaceGitDetailResultSerializer :
    HostToolElementSerializer<SessionWorkspaceGitDetailResult>("SessionWorkspaceGitDetailResult") {
    override fun toJson(value: SessionWorkspaceGitDetailResult): JsonElement =
        encodeWorkspaceGitDetailResult(value)

    override fun fromJson(element: JsonElement): SessionWorkspaceGitDetailResult? =
        decodeWorkspaceGitDetailResult(element)
}

object WorkspaceGitFileDiffSerializer :
    HostToolElementSerializer<WorkspaceGitFileDiff>("WorkspaceGitFileDiff") {
    override fun toJson(value: WorkspaceGitFileDiff): JsonElement = encodeGitFileDiff(value)
    override fun fromJson(element: JsonElement): WorkspaceGitFileDiff? = decodeGitFileDiff(element)
}

object SessionWorkspaceGitDiffResultSerializer :
    HostToolElementSerializer<SessionWorkspaceGitDiffResult>("SessionWorkspaceGitDiffResult") {
    override fun toJson(value: SessionWorkspaceGitDiffResult): JsonElement =
        encodeWorkspaceGitDiffResult(value)

    override fun fromJson(element: JsonElement): SessionWorkspaceGitDiffResult? =
        decodeWorkspaceGitDiffResult(element)
}

// ── Entitlement gate ─────────────────────────────────────────────────────────

/**
 * Whether the detailed Git list and diff viewer are unlocked for this connection.
 *
 * Mirrors iOS `AppModel.workspaceGitDetailUnlocked`: never on the on-device local
 * agent, and otherwise only for a paid relay account, a LAN link, or a self-hosted
 * relay. Callers must check this **before** calling `workspaceGitDetail` or
 * `workspaceGitDiff` so a locked connection issues no network request at all.
 */
fun workspaceGitDetailUnlocked(
    isLocalAgent: Boolean,
    isPaid: Boolean,
    isLocalNetwork: Boolean,
    isSelfHosted: Boolean,
): Boolean = !isLocalAgent && (isPaid || isLocalNetwork || isSelfHosted)

/**
 * Gate + request helper for `session.workspaceGitDetail`.
 *
 * Returns `null` without touching the connection when locked. `null` from an
 * unlocked connection means the host is older than the method (`NOT_IMPLEMENTED`)
 * or the session has no repository — callers that need to distinguish "locked"
 * from "unsupported" should consult [workspaceGitDetailUnlocked] themselves.
 */
suspend fun MizarConnection.workspaceGitDetailIfUnlocked(
    sessionId: String,
    isLocalAgent: Boolean,
    isPaid: Boolean,
    isLocalNetwork: Boolean,
    isSelfHosted: Boolean,
): SessionWorkspaceGitDetailResult? {
    if (!workspaceGitDetailUnlocked(isLocalAgent, isPaid, isLocalNetwork, isSelfHosted)) return null
    return workspaceGitDetail(sessionId)
}

/** Gate + request helper for `session.workspaceGitDiff`; locked means zero round trips. */
suspend fun MizarConnection.workspaceGitDiffIfUnlocked(
    sessionId: String,
    path: String,
    isLocalAgent: Boolean,
    isPaid: Boolean,
    isLocalNetwork: Boolean,
    isSelfHosted: Boolean,
): SessionWorkspaceGitDiffResult? {
    if (!workspaceGitDetailUnlocked(isLocalAgent, isPaid, isLocalNetwork, isSelfHosted)) return null
    return workspaceGitDiff(sessionId, path)
}

// ── Unified diff parser ──────────────────────────────────────────────────────

/**
 * Turns a unified `git diff` patch into renderable rows with line numbers.
 *
 * Ported from iOS `SessionWorkspaceGitCard.swift`'s `UnifiedDiffParser`. Noisy Git
 * headers (`diff --git`, `index`, `---`, `+++`, mode/rename lines) are dropped;
 * hunk headers keep their function context; `\ No newline at end of file` lines
 * become [UnifiedDiffLine.Kind.META]; binary placeholder lines become
 * [UnifiedDiffLine.Kind.FILE_HEADER]. Line wrapping is a presentation choice and
 * the full line text is preserved. Binary and truncation flags for a file live on
 * [WorkspaceGitFileDiff] (`isBinary`, `truncated`).
 */
object UnifiedDiffParser {

    enum class LineKind {
        FILE_HEADER,
        HUNK_HEADER,
        CONTEXT,
        ADDITION,
        DELETION,
        META,
    }

    data class UnifiedDiffLine(
        val id: Int,
        val kind: LineKind,
        val text: String,
        val oldLine: Int?,
        val newLine: Int?,
    )

    /** A repository path split into its base name and optional directory. */
    data class SplitPath(
        val fileName: String,
        val directory: String?,
    )

    private val noisyHeaders = listOf(
        "diff --git ",
        "index ",
        "--- ",
        "+++ ",
        "new file mode ",
        "deleted file mode ",
        "old mode ",
        "new mode ",
        "similarity index ",
        "rename from ",
        "rename to ",
        "copy from ",
        "copy to ",
    )

    /** Parse a patch into display rows. */
    fun parse(patch: String): List<UnifiedDiffLine> {
        val result = mutableListOf<UnifiedDiffLine>()
        var oldLine = 0
        var newLine = 0
        var inHunk = false
        var nextId = 0

        fun append(kind: LineKind, text: String, old: Int?, new: Int?) {
            result += UnifiedDiffLine(
                id = nextId,
                kind = kind,
                text = text,
                oldLine = old,
                newLine = new,
            )
            nextId += 1
        }

        for (raw in patch.split("\n")) {
            var line = raw
            if (line.endsWith("\r")) line = line.dropLast(1)
            if (line.isEmpty()) continue

            if (line.startsWith("@@")) {
                val range = parseHunkRange(line)
                if (range != null) {
                    oldLine = range.first
                    newLine = range.second
                    inHunk = true
                    append(LineKind.HUNK_HEADER, line.trim(), old = null, new = null)
                }
                continue
            }

            if (line.startsWith("\\")) {
                append(LineKind.META, line.trim(), old = null, new = null)
                continue
            }

            if (isNoisyGitHeader(line)) continue

            if (line.startsWith("Binary files ") || line.startsWith("Only in ")) {
                append(LineKind.FILE_HEADER, line, old = null, new = null)
                continue
            }

            if (!inHunk) continue

            when {
                line.startsWith("+") -> {
                    append(LineKind.ADDITION, line.substring(1), old = null, new = newLine)
                    newLine += 1
                }

                line.startsWith("-") -> {
                    append(LineKind.DELETION, line.substring(1), old = oldLine, new = null)
                    oldLine += 1
                }

                line.startsWith(" ") -> {
                    append(LineKind.CONTEXT, line.substring(1), old = oldLine, new = newLine)
                    oldLine += 1
                    newLine += 1
                }

                else -> {
                    // Malformed or unexpected hunk body: keep it quiet rather than
                    // dropping content the operator may need to read.
                    append(LineKind.META, line, old = null, new = null)
                }
            }
        }
        return result
    }

    /**
     * Split a repository path into its file name and optional directory.
     *
     * `a/b/Foo.swift` becomes `SplitPath("Foo.swift", "a/b")`; `README.md` becomes
     * `SplitPath("README.md", null)`.
     */
    fun splitPath(path: String): SplitPath {
        val trimmed = path.trim()
        val slash = trimmed.lastIndexOf('/')
        if (slash < 0) return SplitPath(fileName = trimmed, directory = null)
        val file = trimmed.substring(slash + 1)
        var directory = trimmed.substring(0, slash)
        while (directory.endsWith("/")) directory = directory.dropLast(1)
        return SplitPath(
            fileName = if (file.isEmpty()) trimmed else file,
            directory = directory.ifEmpty { null },
        )
    }

    private fun isNoisyGitHeader(line: String): Boolean =
        noisyHeaders.any { line.startsWith(it) }

    /** Read `@@ -oldStart[,count] +newStart[,count] @@` into a (old, new) pair. */
    private fun parseHunkRange(line: String): Pair<Int, Int>? {
        val start = line.indexOf("@@")
        if (start < 0) return null
        val end = line.indexOf("@@", startIndex = start + 2)
        if (end < 0) return null
        val inner = line.substring(start + 2, end).trim()
        val tokens = inner.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size < 2) return null
        val oldStart = parseRangeStart(tokens[0], '-') ?: return null
        val newStart = parseRangeStart(tokens[1], '+') ?: return null
        return oldStart to newStart
    }

    private fun parseRangeStart(token: String, prefix: Char): Int? {
        if (token.isEmpty() || token[0] != prefix) return null
        val body = token.substring(1)
        val first = body.substringBefore(',')
        return first.toIntOrNull()
    }
}

// ── Serializers / wire codec ─────────────────────────────────────────────────

/** Shared JSON-only serializer bridge for the P1-2 host-tool models. */
abstract class HostToolElementSerializer<T>(
    private val serialName: String,
) : KSerializer<T> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor(serialName)

    protected abstract fun toJson(value: T): JsonElement
    protected abstract fun fromJson(element: JsonElement): T?

    override fun serialize(encoder: Encoder, value: T) {
        val json = encoder as? JsonEncoder
            ?: throw SerializationException("$serialName is JSON-only")
        json.encodeJsonElement(toJson(value))
    }

    override fun deserialize(decoder: Decoder): T {
        val json = decoder as? JsonDecoder
            ?: throw SerializationException("$serialName is JSON-only")
        return fromJson(json.decodeJsonElement())
            ?: throw SerializationException("malformed $serialName")
    }
}

private fun JsonElement?.epochMillis(): Long? =
    this.longValue() ?: this.doubleValue()?.takeIf { it.isFinite() }?.toLong()

private fun JsonElement?.exitCodeValue(): Int? =
    this.intValue() ?: this.doubleValue()?.takeIf {
        it.isFinite() && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE
    }?.toInt()

private fun decodeBackgroundTask(element: JsonElement): SessionBackgroundTask? {
    val obj = element as? JsonObject ?: return null
    val id = obj["id"].stringValue() ?: return null
    val detail = obj["detail"].stringValue()?.trim()?.takeIf { it.isNotEmpty() }
    return SessionBackgroundTask(
        id = id,
        kind = obj["kind"].stringValue() ?: "",
        label = obj["label"].stringValue() ?: "",
        status = SessionBackgroundTaskStatus.fromWire(obj["status"].stringValue()),
        startedAt = obj["startedAt"].epochMillis() ?: 0L,
        finishedAt = obj["finishedAt"].epochMillis(),
        detail = detail,
        exitCode = obj["exitCode"].exitCodeValue(),
    )
}

private fun encodeBackgroundTask(value: SessionBackgroundTask): JsonObject = jsonObjectOf(
    "id" to jsonString(value.id),
    "kind" to jsonString(value.kind),
    "label" to jsonString(value.label),
    "status" to jsonString(value.status.wire),
    "startedAt" to jsonLong(value.startedAt),
    "finishedAt" to value.finishedAt?.let(::jsonLong),
    "detail" to value.detail?.let(::jsonString),
    "exitCode" to value.exitCode?.let(::jsonInt),
)

private fun decodeBackgroundTasksFrame(element: JsonElement): SessionBackgroundTasksFrame? {
    val obj = element as? JsonObject ?: return null
    val decoded = (obj["tasks"] as? JsonArray)
        ?.mapNotNull { decodeBackgroundTask(it) }
        .orEmpty()
    return SessionBackgroundTasksFrame(
        sessionId = obj["sessionId"].stringValue() ?: "",
        // The frame always carries the reading order: running (newest first), then
        // finished by end (or start) time.
        tasks = SessionBackgroundTask.ordered(decoded),
    )
}

private fun encodeBackgroundTasksFrame(value: SessionBackgroundTasksFrame): JsonObject = jsonObjectOf(
    "sessionId" to jsonString(value.sessionId),
    "tasks" to JsonArray(value.tasks.map { encodeBackgroundTask(it) }),
)

private fun decodeGitFileEntry(element: JsonElement): WorkspaceGitFileEntry? {
    val obj = element as? JsonObject ?: return null
    return WorkspaceGitFileEntry(
        path = obj["path"].stringValue() ?: "",
        oldPath = obj["oldPath"].stringValue(),
        status = WorkspaceGitFileStatus.fromWire(obj["status"].stringValue()),
        additions = obj["additions"].intValue() ?: 0,
        deletions = obj["deletions"].intValue() ?: 0,
        isBinary = obj["isBinary"].boolValue() ?: false,
    )
}

private fun encodeGitFileEntry(value: WorkspaceGitFileEntry): JsonObject = jsonObjectOf(
    "path" to jsonString(value.path),
    "oldPath" to value.oldPath?.let(::jsonString),
    "status" to jsonString(value.status.wire),
    "additions" to jsonInt(value.additions),
    "deletions" to jsonInt(value.deletions),
    "isBinary" to jsonBool(value.isBinary),
)

private fun decodeGitDetail(element: JsonElement): WorkspaceGitDetail? {
    val obj = element as? JsonObject ?: return null
    return WorkspaceGitDetail(
        branch = obj["branch"].stringValue(),
        detached = obj["detached"].boolValue() ?: false,
        head = obj["head"].stringValue(),
        files = obj["files"].intValue() ?: 0,
        additions = obj["additions"].intValue() ?: 0,
        deletions = obj["deletions"].intValue() ?: 0,
        truncated = obj["truncated"].boolValue() ?: false,
        entries = (obj["entries"] as? JsonArray)
            ?.mapNotNull { decodeGitFileEntry(it) }
            .orEmpty(),
    )
}

private fun encodeGitDetail(value: WorkspaceGitDetail): JsonObject = jsonObjectOf(
    "branch" to value.branch?.let(::jsonString),
    "detached" to jsonBool(value.detached),
    "head" to value.head?.let(::jsonString),
    "files" to jsonInt(value.files),
    "additions" to jsonInt(value.additions),
    "deletions" to jsonInt(value.deletions),
    "truncated" to jsonBool(value.truncated),
    "entries" to JsonArray(value.entries.map { encodeGitFileEntry(it) }),
)

private fun decodeWorkspaceGitDetailResult(element: JsonElement): SessionWorkspaceGitDetailResult? {
    val obj = element as? JsonObject ?: return null
    val detail = obj["detail"]?.let { decodeGitDetail(it) }
    return SessionWorkspaceGitDetailResult(
        sessionId = obj["sessionId"].stringValue() ?: "",
        detail = detail,
    )
}

private fun encodeWorkspaceGitDetailResult(value: SessionWorkspaceGitDetailResult): JsonObject =
    jsonObjectOf(
        "sessionId" to jsonString(value.sessionId),
        "detail" to value.detail?.let { encodeGitDetail(it) },
    )

private fun decodeGitFileDiff(element: JsonElement): WorkspaceGitFileDiff? {
    val obj = element as? JsonObject ?: return null
    return WorkspaceGitFileDiff(
        path = obj["path"].stringValue() ?: "",
        status = WorkspaceGitFileStatus.fromWire(obj["status"].stringValue()),
        additions = obj["additions"].intValue() ?: 0,
        deletions = obj["deletions"].intValue() ?: 0,
        isBinary = obj["isBinary"].boolValue() ?: false,
        truncated = obj["truncated"].boolValue() ?: false,
        patch = obj["patch"].stringValue() ?: "",
    )
}

private fun encodeGitFileDiff(value: WorkspaceGitFileDiff): JsonObject = jsonObjectOf(
    "path" to jsonString(value.path),
    "status" to jsonString(value.status.wire),
    "additions" to jsonInt(value.additions),
    "deletions" to jsonInt(value.deletions),
    "isBinary" to jsonBool(value.isBinary),
    "truncated" to jsonBool(value.truncated),
    "patch" to jsonString(value.patch),
)

private fun decodeWorkspaceGitDiffResult(element: JsonElement): SessionWorkspaceGitDiffResult? {
    val obj = element as? JsonObject ?: return null
    val diff = obj["diff"]?.let { decodeGitFileDiff(it) }
    return SessionWorkspaceGitDiffResult(
        sessionId = obj["sessionId"].stringValue() ?: "",
        diff = diff,
    )
}

private fun encodeWorkspaceGitDiffResult(value: SessionWorkspaceGitDiffResult): JsonObject =
    jsonObjectOf(
        "sessionId" to jsonString(value.sessionId),
        "diff" to value.diff?.let { encodeGitFileDiff(it) },
    )
