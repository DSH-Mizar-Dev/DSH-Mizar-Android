package me.shirazu.mizar.kit

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.shirazu.mizar.kit.core.CORE_JSON
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.coreString
import me.shirazu.mizar.kit.core.parseCoreArray
import uniffi.mizar_ffi.PreviewHistoryCore
import java.io.File

/**
 * What each session's preview page is showing.
 *
 * Membership, duplicate-path replacement, insertion order and the 50-row cap
 * live in `Mizar-Core`'s `PreviewHistoryCore`; this file keeps the Android
 * models, the storage interface and the on-disk Android index shape.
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

/**
 * The preview history per session, kept across launches.
 *
 * Each conversation keeps an ordered list, newest first, capped at 50. A file
 * opened again moves to the front; it does not become a second row. Clearing a
 * session removes that list only; cached preview bytes live outside this store.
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

    private val core = PreviewHistoryCore()
    private var loaded = false

    /** What a session was last showing, or `null` when nothing has been opened there. */
    @Synchronized
    fun last(sessionId: String): PreviewTarget? = list(sessionId).firstOrNull()?.target

    /** The session's opens, newest view first. */
    @Synchronized
    fun list(sessionId: String): List<PreviewHistoryItem> {
        ensureLoaded()
        // The core owns membership, dedupe and the 50-row cap; Android's UI has
        // always shown the newest viewedAt first even if an older timestamp is
        // remembered later, so keep that projection stable here.
        return decodeItems(core.listJson(sessionId)).sortedByDescending { it.viewedAt }
    }

    /**
     * Record that a file was opened.
     *
     * An existing row with the same target id, or the same normalized path in
     * this session, is removed before the new row is placed first. The list is
     * then kept newest-first and trimmed to the core's 50-row cap.
     */
    @Synchronized
    fun remember(target: PreviewTarget, at: Long = System.currentTimeMillis()) {
        ensureLoaded()
        core.remember(
            sessionId = target.sessionId,
            hostId = target.hostId,
            path = target.path,
            detail = target.detail,
            viewedAtMs = at,
        )
        writeAll()
    }

    /** Drop one remembered open. The cached bytes are left alone. */
    @Synchronized
    fun remove(id: String, sessionId: String): Boolean {
        ensureLoaded()
        val removed = core.remove(id, sessionId)
        if (removed) writeAll()
        return removed
    }

    /** Forget one session's preview history. Cached bytes are untouched. */
    @Synchronized
    fun clear(sessionId: String) {
        forget(sessionId)
    }

    /** Forget one session's preview history, for a conversation that no longer exists. */
    @Synchronized
    fun forget(sessionId: String) {
        ensureLoaded()
        if (core.clearSession(sessionId)) writeAll()
    }

    /** Forget every session's preview history. Cached bytes are untouched. */
    @Synchronized
    fun forgetAll() {
        ensureLoaded()
        core.forgetAll()
        runCatching { storage.remove() }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val text = runCatching { storage.read() }.getOrNull()
        if (text.isNullOrBlank()) return
        val decoded = PreviewHistoryJson.decode(text)
        // Replay oldest first so the core's newest-first insertion order matches
        // the stored array order.
        for ((sessionId, items) in decoded.entries) {
            for (item in items.reversed()) {
                core.remember(
                    sessionId = sessionId,
                    hostId = item.target.hostId,
                    path = item.target.path,
                    detail = item.target.detail,
                    viewedAtMs = item.viewedAt,
                )
            }
        }
        if (decoded.migratedFromLegacy) writeAll()
    }

    private fun writeAll() {
        val text = PreviewHistoryJson.encodeFromCore(core)
        runCatching { storage.write(text) }
    }

    private fun decodeItems(json: String): List<PreviewHistoryItem> {
        val rows = parseCoreArray(json) ?: return emptyList()
        return rows.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val sessionId = obj.coreString("sessionId") ?: return@mapNotNull null
            val hostId = obj.coreString("hostId") ?: return@mapNotNull null
            val path = obj.coreString("path") ?: return@mapNotNull null
            val detail = obj.coreString("detail")
            val viewedAt = obj["viewedAtMs"]?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() } ?: 0L
            PreviewHistoryItem(
                target = PreviewTarget(
                    sessionId = sessionId,
                    hostId = hostId,
                    file = DeliveredFile(path = path, description = detail),
                ),
                viewedAt = viewedAt,
            )
        }
    }

    companion object {
        /** How many opens one session remembers. */
        const val LIMIT: Int = 50

        /** A store persisted in [file] through [FilePreviewHistoryStorage]. */
        fun file(file: File, limit: Int = LIMIT): PreviewHistoryStore =
            PreviewHistoryStore(FilePreviewHistoryStorage(file), limit)
    }
}

/**
 * Storage adapter for the Android per-session index shape, including the legacy
 * single-target shape. Membership, ordering and the cap are owned by
 * [PreviewHistoryCore]; these helpers only translate the persisted JSON.
 */
internal object PreviewHistoryJson {

    data class Decoded(
        val entries: Map<String, List<PreviewHistoryItem>>,
        val migratedFromLegacy: Boolean,
    )

    fun encodeFromCore(core: PreviewHistoryCore): String {
        val root = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        for (sessionId in core.sessionIds()) {
            val items = parseCoreArray(core.listJson(sessionId)) ?: continue
            if (items.isEmpty()) continue
            root[sessionId] = JsonArray(
                items.mapNotNull { element ->
                    val obj = element as? JsonObject ?: return@mapNotNull null
                    val hostId = obj.coreString("hostId") ?: return@mapNotNull null
                    val path = obj.coreString("path") ?: return@mapNotNull null
                    val detail = obj.coreString("detail")
                    val viewedAt = obj["viewedAtMs"]?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() } ?: 0L
                    val file = buildMap<String, kotlinx.serialization.json.JsonElement> {
                        put("path", JsonPrimitive(path))
                        if (detail != null) put("description", JsonPrimitive(detail))
                    }
                    val target = buildMap<String, kotlinx.serialization.json.JsonElement> {
                        put("sessionId", JsonPrimitive(sessionId))
                        put("hostId", JsonPrimitive(hostId))
                        put("file", JsonObject(file))
                    }
                    JsonObject(
                        mapOf(
                            "target" to JsonObject(target),
                            "viewedAt" to JsonPrimitive(viewedAt),
                        ),
                    )
                },
            )
        }
        return JsonObject(root).toString()
    }

    fun decode(text: String): Decoded {
        val root = runCatching { CORE_JSON.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: return Decoded(emptyMap(), migratedFromLegacy = false)
        val entries = LinkedHashMap<String, List<PreviewHistoryItem>>()
        var migrated = false
        for ((sessionId, value) in root) {
            when (value) {
                is JsonArray -> {
                    val items = value.mapNotNull(::decodeItem)
                    if (items.isNotEmpty()) entries[sessionId] = items
                }

                is JsonObject -> {
                    // A build that stored one target per session wrote `[String: PreviewTarget]`.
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
        return Decoded(entries = entries, migratedFromLegacy = migrated)
    }

    fun decodeItem(element: kotlinx.serialization.json.JsonElement): PreviewHistoryItem? {
        val obj = element as? JsonObject ?: return null
        val target = obj["target"]?.let { decodeTarget(it) } ?: return null
        val viewedAt = obj["viewedAt"].let { (it as? JsonPrimitive)?.content?.toLongOrNull() }
            ?: PreviewHistoryItem.DISTANT_PAST
        return PreviewHistoryItem(target = target, viewedAt = viewedAt)
    }

    fun decodeTarget(
        element: kotlinx.serialization.json.JsonElement,
        fallbackSessionId: String? = null,
    ): PreviewTarget? {
        val obj = element as? JsonObject ?: return null
        val sessionId = obj.coreString("sessionId") ?: fallbackSessionId ?: return null
        val hostId = obj.coreString("hostId") ?: return null
        val file = obj["file"] as? JsonObject ?: return null
        val path = file.coreString("path") ?: return null
        val description = file.coreString("description") ?: file.coreString("detail")
        return PreviewTarget(
            sessionId = sessionId,
            hostId = hostId,
            file = DeliveredFile(path = path, description = description),
        )
    }
}
