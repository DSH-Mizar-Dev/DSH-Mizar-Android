package me.shirazu.mizar.kit

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * What each session's preview page is showing.
 *
 * Ported from iOS `PreviewTarget.swift` without the file-system dependency baked
 * into the store: the rules live here (one capped, newest-first list per session;
 * opening a file again moves it to the front; clearing history removes the list
 * only and never touches cached bytes), while the bytes of the index are read and
 * written through an injectable [PreviewHistoryStorage].
 */

/** One session's preview: which file, from which computer. */
data class PreviewTarget(
    /** The conversation it belongs to. */
    val sessionId: String,
    /** The computer it was read from: the same path on another machine is another file. */
    val hostId: String,
    /** The file itself. */
    val file: DeliveredFile,
) {
    val path: String get() = file.path
    val name: String get() = file.name
    val detail: String? get() = file.description
    val kind: PreviewKind get() = PreviewKind.fromFileName(file.name)

    val id: String get() = "$hostId|$sessionId|$path"

    /** The cache key this target reads through; history never owns or deletes its bytes. */
    val cacheKey: PreviewCacheKey get() = PreviewCacheKey(hostId = hostId, sessionId = sessionId, path = path)
}

/** The key one cached preview's bytes live under, kept separately from history. */
data class PreviewCacheKey(
    val hostId: String,
    val sessionId: String,
    val path: String,
)

/** One file the operator opened in a session, newest view first in the store. */
data class PreviewHistoryItem(
    val target: PreviewTarget,
    /** When it was opened, epoch milliseconds. */
    val viewedAt: Long,
) {
    val id: String get() = target.id

    companion object {
        /** The placeholder timestamp the legacy single-entry index migrates with. */
        const val DISTANT_PAST: Long = Long.MIN_VALUE
    }
}

/**
 * Where the preview-history index is read from and written to.
 *
 * Deliberately has no delete/cache operation: the bytes in `FilePreviewCache` are
 * managed elsewhere, and clearing history must not touch them.
 */
interface PreviewHistoryStorage {
    /** The last persisted JSON text, or `null` when nothing has been written yet. */
    fun read(): String?

    /** Persist the whole index. Implementations may swallow I/O failures. */
    fun write(json: String)

    /** Drop the persisted index, for "forget everything". */
    fun remove() {}
}

/** In-memory storage, useful for tests and for a store that only needs process lifetime. */
class InMemoryPreviewHistoryStorage(initial: String? = null) : PreviewHistoryStorage {
    private var persisted: String? = initial

    override fun read(): String? = persisted

    override fun write(json: String) {
        persisted = json
    }

    override fun remove() {
        persisted = null
    }
}

/**
 * A tiny JVM-only file backend for [PreviewHistoryStorage].
 *
 * Uses `java.io.File` only, so the same class compiles against `android.jar`.
 * Read/write failures are swallowed the same way iOS treats an unwritable index:
 * the preview still works, it just is not remembered across launches.
 */
class FilePreviewHistoryStorage(private val file: File) : PreviewHistoryStorage {
    override fun read(): String? = try {
        if (!file.isFile) {
            null
        } else {
            file.inputStream().bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    } catch (_: Exception) {
        null
    }

    override fun write(json: String) {
        try {
            file.parentFile?.mkdirs()
            file.outputStream().bufferedWriter(Charsets.UTF_8).use { it.write(json) }
        } catch (_: Exception) {
            // An index that cannot be written is an index that does not exist.
        }
    }

    override fun remove() {
        try {
            if (file.exists()) file.delete()
        } catch (_: Exception) {
            // Ignore: the caller has already cleared the in-memory cache.
        }
    }
}

/** The JSON codec for the history index, including the legacy single-target shape. */
data class DecodedPreviewHistory(
    val entries: Map<String, List<PreviewHistoryItem>>,
    val migratedFromLegacy: Boolean,
)

/** Encodes/decodes the per-session history index with tolerant readers. */
object PreviewHistoryJson {
    fun encode(entries: Map<String, List<PreviewHistoryItem>>): String {
        val root = JsonObject(
            entries.mapValues { (_, items) ->
                JsonArray(items.map { encodeItem(it) })
            },
        )
        return root.toString()
    }

    fun decode(text: String): DecodedPreviewHistory {
        val root = runCatching { WIRE_JSON.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: return DecodedPreviewHistory(emptyMap(), migratedFromLegacy = false)
        val entries = LinkedHashMap<String, List<PreviewHistoryItem>>()
        var migrated = false
        for ((sessionId, value) in root) {
            when (value) {
                is JsonArray -> {
                    val items = value.mapNotNull { decodeItem(it) }
                    if (items.isNotEmpty()) entries[sessionId] = items
                }

                is JsonObject -> {
                    // A build that stored one target per session wrote `[String: PreviewTarget]`.
                    // Each becomes a single history row so the last file still opens.
                    val target = decodeTarget(value, fallbackSessionId = sessionId)
                    if (target != null) {
                        entries[sessionId] = listOf(
                            PreviewHistoryItem(target = target, viewedAt = PreviewHistoryItem.DISTANT_PAST),
                        )
                        migrated = true
                    }
                }

                else -> Unit
            }
        }
        return DecodedPreviewHistory(entries = entries, migratedFromLegacy = migrated)
    }

    fun encodeItem(item: PreviewHistoryItem): JsonObject = jsonObjectOf(
        "target" to encodeTarget(item.target),
        "viewedAt" to jsonLong(item.viewedAt),
    )

    fun decodeItem(element: JsonElement): PreviewHistoryItem? {
        val obj = element as? JsonObject ?: return null
        val target = obj["target"]?.let { decodeTarget(it) } ?: return null
        val viewedAt = obj["viewedAt"].longValue() ?: PreviewHistoryItem.DISTANT_PAST
        return PreviewHistoryItem(target = target, viewedAt = viewedAt)
    }

    fun encodeTarget(target: PreviewTarget): JsonObject = jsonObjectOf(
        "sessionId" to jsonString(target.sessionId),
        "hostId" to jsonString(target.hostId),
        "file" to jsonObjectOf(
            "path" to jsonString(target.path),
            "description" to target.detail?.let(::jsonString),
        ),
    )

    fun decodeTarget(element: JsonElement, fallbackSessionId: String? = null): PreviewTarget? {
        val obj = element as? JsonObject ?: return null
        val sessionId = obj["sessionId"].stringValue() ?: fallbackSessionId ?: return null
        val hostId = obj["hostId"].stringValue() ?: return null
        val file = obj["file"] as? JsonObject ?: return null
        val path = file["path"].stringValue() ?: return null
        val description = file["description"].stringValue() ?: file["detail"].stringValue()
        return PreviewTarget(
            sessionId = sessionId,
            hostId = hostId,
            file = DeliveredFile(path = path, description = description),
        )
    }
}

/**
 * The preview history per session, kept across launches.
 *
 * Each conversation keeps an ordered list, newest `viewedAt` first, capped at
 * [limit] (50 by default). A file opened again moves to the front; it does not
 * become a second row. Clearing a session removes that list only; cached preview
 * bytes live outside this store and are never touched here.
 */
class PreviewHistoryStore(
    private val storage: PreviewHistoryStorage = InMemoryPreviewHistoryStorage(),
    private val limit: Int = LIMIT,
) {
    /**
     * Callback-based construction, for callers that already have simple file
     * helpers rather than a [PreviewHistoryStorage] object.
     */
    constructor(
        load: () -> String?,
        save: (String) -> Unit,
        limit: Int = LIMIT,
    ) : this(
        storage = object : PreviewHistoryStorage {
            override fun read(): String? = load()
            override fun write(json: String) = save(json)
        },
        limit = limit,
    )

    private var entries: MutableMap<String, MutableList<PreviewHistoryItem>>? = null

    /** What a session was last showing, or `null` when nothing has been opened there. */
    @Synchronized
    fun last(sessionId: String): PreviewTarget? = list(sessionId).firstOrNull()?.target

    /** The session's opens, newest first. */
    @Synchronized
    fun list(sessionId: String): List<PreviewHistoryItem> =
        load()[sessionId]?.toList() ?: emptyList()

    /**
     * Record that a file was opened.
     *
     * An existing row with the same target id, or the same normalized path in
     * this session, is removed before the new row is placed first. The list is
     * then kept newest-first and trimmed to [limit].
     */
    @Synchronized
    fun remember(target: PreviewTarget, at: Long = System.currentTimeMillis()) {
        val all = load()
        val items = (all[target.sessionId] ?: emptyList()).toMutableList()
        val path = SessionFilesAggregator.normalizePath(target.path)
        items.removeAll { item ->
            item.id == target.id || SessionFilesAggregator.normalizePath(item.target.path) == path
        }
        items.add(0, PreviewHistoryItem(target = target, viewedAt = at))
        val ordered = items.sortedByDescending { it.viewedAt }
        val trimmed = if (ordered.size > limit) ordered.take(limit) else ordered
        all[target.sessionId] = trimmed.toMutableList()
        write(all)
    }

    /** Drop one remembered open. The cached bytes are left alone. */
    @Synchronized
    fun remove(id: String, sessionId: String): Boolean {
        val all = load()
        val current = all[sessionId] ?: return false
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        if (next.isEmpty()) {
            all.remove(sessionId)
        } else {
            all[sessionId] = next.toMutableList()
        }
        write(all)
        return true
    }

    /** Forget one session's preview history. Cached bytes are untouched. */
    @Synchronized
    fun clear(sessionId: String) {
        forget(sessionId)
    }

    /** Forget one session's preview history, for a conversation that no longer exists. */
    @Synchronized
    fun forget(sessionId: String) {
        val all = load()
        if (all.remove(sessionId) == null) return
        write(all)
    }

    /** Forget every session's preview history. Cached bytes are untouched. */
    @Synchronized
    fun forgetAll() {
        entries = LinkedHashMap()
        runCatching { storage.remove() }
    }

    private fun load(): MutableMap<String, MutableList<PreviewHistoryItem>> {
        entries?.let { return it }
        val text = runCatching { storage.read() }.getOrNull()
        val decoded = if (text.isNullOrBlank()) {
            DecodedPreviewHistory(emptyMap(), migratedFromLegacy = false)
        } else {
            PreviewHistoryJson.decode(text)
        }
        val loaded = LinkedHashMap<String, MutableList<PreviewHistoryItem>>()
        for ((sessionId, items) in decoded.entries) {
            val ordered = items.sortedByDescending { it.viewedAt }
            val trimmed = if (ordered.size > limit) ordered.take(limit) else ordered
            if (trimmed.isNotEmpty()) loaded[sessionId] = trimmed.toMutableList()
        }
        entries = loaded
        if (decoded.migratedFromLegacy) {
            write(loaded)
        }
        return loaded
    }

    private fun write(all: Map<String, List<PreviewHistoryItem>>) {
        // An index that cannot be written is an index that does not exist, not a
        // failure the operator should see: the preview still works.
        runCatching { storage.write(PreviewHistoryJson.encode(all)) }
    }

    companion object {
        /** How many opens one session remembers. */
        const val LIMIT: Int = 50

        /** A store persisted in [file] through [FilePreviewHistoryStorage]. */
        fun file(file: File, limit: Int = LIMIT): PreviewHistoryStore =
            PreviewHistoryStore(FilePreviewHistoryStorage(file), limit)
    }
}
