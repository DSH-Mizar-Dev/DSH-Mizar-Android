package me.shirazu.dshmizar.store

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.shirazu.mizar.kit.PreviewCacheKey
import me.shirazu.mizar.kit.PreviewTarget
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Metadata for one file kept by [PreviewCacheStore].
 *
 * The bytes themselves live beside the index at a path derived from the key:
 * sanitized host id / session id / SHA-256 of the path. None of the human-readable
 * fields are ever parsed as paths, so a model-written path cannot escape the cache
 * directory.
 */
@Serializable
data class PreviewCacheEntry(
    val hostId: String,
    val sessionId: String,
    val path: String,
    val name: String,
    val byteSize: Long,
    val savedAt: Long,
    val lastUsedAt: Long = 0L,
) {
    val key: PreviewCacheKey get() = PreviewCacheKey(hostId = hostId, sessionId = sessionId, path = path)
}

@Serializable
internal data class PreviewCacheIndex(
    val version: Int = 1,
    val entries: List<PreviewCacheEntry> = emptyList(),
)

/**
 * Persistent on-disk copy of files the operator has previewed.
 *
 * Ported from iOS `FilePreviewCache`: bytes live under `filesDir/preview-cache`
 * (not `cacheDir`), keyed by `PreviewTarget.cacheKey` so the same path on another
 * computer or in another session is a different file. The store is disposable
 * through [clear] and bounded by an LRU byte cap, default 128 MiB.
 *
 * Writes are atomic: the new bytes are copied to a temporary file, the old file
 * (if any) is moved aside, the index is replaced atomically, and only after the
 * index commits are evicted files deleted. A failed or oversized write leaves
 * the previous entries intact. All public operations are serialized on one
 * monitor; call [put] with a source file that may be deleted by the caller
 * afterwards because the bytes are copied, never moved.
 */
class PreviewCacheStore(
    private val rootDirectory: File,
    maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    ) : this(
        rootDirectory = File(context.filesDir, DIRECTORY_NAME),
        maxStorageBytes = maxStorageBytes,
    )

    private val maxStorageBytes: Long = maxStorageBytes.coerceAtLeast(0L)
    private val lock = Any()
    private var entries: List<PreviewCacheEntry> = readIndex(rootDirectory)

    /** Bumped after every successful put/remove/clear so observers can refresh. */
    @Volatile
    var revision: Long = 0L
        private set

    // MARK: - Writes

    /**
     * Copy [sourceFile] into the cache for [target].
     *
     * The source is left untouched. Returns false when the target/key is invalid,
     * the source cannot be read, the bytes exceed the whole cache cap, or any
     * disk/index write fails; in every false case the previous entries are kept.
     */
    fun put(
        target: PreviewTarget,
        sourceFile: File,
        name: String = target.name,
    ): Boolean = synchronized(lock) {
        val key = target.cacheKey
        if (key.hostId.isEmpty() || key.sessionId.isEmpty() || key.path.isEmpty()) return false
        if (maxStorageBytes <= 0L || !sourceFile.isFile || !sourceFile.canRead()) return false
        val destination = fileFor(key)
        val destinationDirectory = destination.parentFile ?: return false
        if (!destinationDirectory.isDirectory &&
            !destinationDirectory.mkdirs() &&
            !destinationDirectory.isDirectory
        ) {
            return false
        }
        val temporary = runCatching {
            File.createTempFile("preview.", ".part", destinationDirectory)
        }.getOrNull() ?: return false
        val copied = copyWithCap(sourceFile, temporary, maxStorageBytes)
        if (copied == null) {
            runCatching { temporary.delete() }
            return false
        }
        val now = clock()
        val entry = PreviewCacheEntry(
            hostId = key.hostId,
            sessionId = key.sessionId,
            path = key.path,
            name = name.ifBlank { target.name },
            byteSize = copied,
            savedAt = now,
            lastUsedAt = now,
        )
        val others = entries.filter { it.key != key }
        var total = others.sumOf { it.byteSize } + entry.byteSize
        val remaining = others.toMutableList()
        val victims = mutableListOf<PreviewCacheEntry>()
        while (total > maxStorageBytes) {
            val victim = remaining.minWithOrNull(
                compareBy<PreviewCacheEntry> { it.lastUsedAt }.thenBy { it.savedAt },
            ) ?: break
            remaining.remove(victim)
            victims += victim
            total -= victim.byteSize
        }
        if (total > maxStorageBytes) {
            runCatching { temporary.delete() }
            return false
        }
        val finalEntries = remaining + entry

        var backup: File? = null
        if (destination.exists()) {
            backup = runCatching {
                val candidate = File.createTempFile("preview.", ".bak", destinationDirectory)
                candidate.delete()
                atomicallyMove(destination, candidate)
                candidate
            }.getOrNull()
            if (backup == null) {
                runCatching { temporary.delete() }
                return false
            }
        }
        val moved = runCatching { atomicallyMove(temporary, destination) }.isSuccess
        if (!moved) {
            backup?.let { old -> runCatching { atomicallyMove(old, destination) } }
            runCatching { temporary.delete() }
            return false
        }
        val indexed = runCatching { writeIndex(finalEntries) }.isSuccess
        if (!indexed) {
            runCatching { destination.delete() }
            backup?.let { old -> runCatching { atomicallyMove(old, destination) } }
            return false
        }
        backup?.let { old -> runCatching { old.delete() } }
        victims.forEach { victim -> deleteEntryFile(victim) }
        entries = finalEntries
        revision += 1L
        true
    }

    // MARK: - Reads

    /**
     * The cached file for [target], or null when absent/stale.
     *
     * A hit refreshes `lastUsedAt` (and best-effort persists the index) so LRU
     * eviction keeps files the operator opens recently.
     */
    fun get(target: PreviewTarget): File? = get(target.cacheKey)

    fun get(key: PreviewCacheKey): File? = synchronized(lock) {
        val index = entries.indexOfFirst { it.key == key }
        if (index < 0) return null
        val entry = entries[index]
        val file = fileFor(key)
        if (!file.isFile || file.length() != entry.byteSize) {
            val remaining = entries.filterIndexed { position, _ -> position != index }
            entries = remaining
            runCatching { writeIndex(remaining) }
            return null
        }
        val touchedAt = maxOf(entry.lastUsedAt, clock())
        if (touchedAt != entry.lastUsedAt) {
            val updated = entry.copy(lastUsedAt = touchedAt)
            val next = entries.toMutableList().also { it[index] = updated }
            entries = next
            runCatching { writeIndex(next) }
        }
        file
    }

    /** Whether bytes for [target] are present without changing LRU order. */
    fun has(target: PreviewTarget): Boolean = has(target.cacheKey)

    fun has(key: PreviewCacheKey): Boolean = synchronized(lock) {
        val entry = entries.firstOrNull { it.key == key } ?: return false
        val file = fileFor(key)
        file.isFile && file.length() == entry.byteSize
    }

    /** The stored metadata for [target], when its bytes are still present. */
    fun entry(target: PreviewTarget): PreviewCacheEntry? = synchronized(lock) {
        val entry = entries.firstOrNull { it.key == target.cacheKey } ?: return null
        val file = fileFor(entry.key)
        if (file.isFile && file.length() == entry.byteSize) entry else null
    }

    /** Bytes occupied by cached files, excluding the index and temporary files. */
    fun totalBytes(): Long = synchronized(lock) {
        entries.sumOf { entry ->
            val file = fileFor(entry.key)
            if (file.isFile) file.length() else 0L
        }
    }

    // MARK: - Removal

    /** Remove one cached file. Returns false when absent or the index cannot be written. */
    fun remove(target: PreviewTarget): Boolean = remove(target.cacheKey)

    fun remove(key: PreviewCacheKey): Boolean = synchronized(lock) {
        val entry = entries.firstOrNull { it.key == key } ?: return false
        val remaining = entries.filterNot { it.key == key }
        if (runCatching { writeIndex(remaining) }.isFailure) return false
        entries = remaining
        deleteEntryFile(entry)
        revision += 1L
        true
    }

    /** Delete every cached byte and the index. Returns whether the directory is gone. */
    fun clear(): Boolean = synchronized(lock) {
        val deleted = runCatching {
            if (rootDirectory.exists()) rootDirectory.deleteRecursively() else true
        }.getOrDefault(false)
        entries = emptyList()
        revision += 1L
        deleted
    }

    // MARK: - Internals

    private fun copyWithCap(source: File, target: File, cap: Long): Long? {
        return try {
            var total = 0L
            source.inputStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > cap) return null
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (target.isFile && target.length() == total) total else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeIndex(entriesToWrite: List<PreviewCacheEntry>) {
        if (!rootDirectory.isDirectory &&
            !rootDirectory.mkdirs() &&
            !rootDirectory.isDirectory
        ) {
            throw IOException("preview-cache root directory could not be created")
        }
        val target = File(rootDirectory, INDEX_FILE_NAME)
        val temporary = File.createTempFile("index.json.", ".tmp", rootDirectory)
        try {
            val payload = JSON.encodeToString(
                PreviewCacheIndex.serializer(),
                PreviewCacheIndex(version = INDEX_VERSION, entries = entriesToWrite),
            )
            FileOutputStream(temporary).use { output ->
                output.write(payload.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            atomicallyMove(temporary, target)
        } finally {
            if (temporary.exists()) runCatching { temporary.delete() }
        }
    }

    private fun deleteEntryFile(entry: PreviewCacheEntry) {
        val file = fileFor(entry.key)
        runCatching { if (file.exists()) file.delete() }
        var directory = file.parentFile
        while (directory != null && directory != rootDirectory) {
            val children = directory.listFiles()
            if (children == null || children.isNotEmpty()) break
            if (!directory.delete()) break
            directory = directory.parentFile
        }
    }

    private fun fileFor(key: PreviewCacheKey): File = companionFileFor(rootDirectory, key)

    companion object {
        const val DIRECTORY_NAME: String = "preview-cache"
        const val INDEX_FILE_NAME: String = "index.json"
        const val DEFAULT_MAX_STORAGE_BYTES: Long = 128L * 1024 * 1024
        private const val INDEX_VERSION = 1

        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun readIndex(root: File): List<PreviewCacheEntry> {
            val indexFile = File(root, INDEX_FILE_NAME)
            if (!indexFile.isFile) return emptyList()
            val decoded = runCatching {
                JSON.decodeFromString(
                    PreviewCacheIndex.serializer(),
                    indexFile.readText(Charsets.UTF_8),
                )
            }.getOrNull() ?: return emptyList()
            val byKey = LinkedHashMap<PreviewCacheKey, PreviewCacheEntry>()
            for (entry in decoded.entries) {
                if (entry.hostId.isEmpty() || entry.sessionId.isEmpty() || entry.path.isEmpty()) continue
                if (entry.byteSize < 0L) continue
                val normalized = if (entry.lastUsedAt > 0L) entry else entry.copy(lastUsedAt = entry.savedAt)
                val file = companionFileFor(root, normalized.key)
                if (!file.isFile || file.length() != normalized.byteSize) continue
                byKey[normalized.key] = normalized
            }
            return byKey.values.toList()
        }

        /**
         * Where one cached file lives.
         *
         * This is the historical Android layout: sanitized host id / sanitized
         * session id / SHA-256 of the path. Newer shared code names files with a
         * short hash prefix and basename, so keeping this scheme is required for
         * previews cached by earlier builds to remain readable.
         */
        private fun companionFileFor(root: File, key: PreviewCacheKey): File {
            val hostDirectory = File(root, safeComponent(key.hostId))
            val sessionDirectory = File(hostDirectory, safeComponent(key.sessionId))
            return File(sessionDirectory, sha256Hex(key.path.toByteArray(Charsets.UTF_8)))
        }

        private fun safeComponent(raw: String): String {
            if (raw.isEmpty()) return "empty"
            val builder = StringBuilder()
            var index = 0
            while (index < raw.length) {
                val codePoint = raw.codePointAt(index)
                index += Character.charCount(codePoint)
                val asciiAlphanumeric = codePoint in 'a'.code..'z'.code ||
                    codePoint in 'A'.code..'Z'.code ||
                    codePoint in '0'.code..'9'.code ||
                    codePoint == '-'.code
                if (asciiAlphanumeric) {
                    builder.appendCodePoint(codePoint)
                } else {
                    builder.append('_').append(codePoint.toString(16).padStart(8, '0'))
                }
            }
            val encoded = builder.toString()
            if (encoded.length <= 120) return encoded
            return encoded.take(100) + "_" + sha256Hex(raw.toByteArray(Charsets.UTF_8)).take(16)
        }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { byte -> "%02x".format(byte) }

        private fun atomicallyMove(source: File, target: File) {
            try {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        }
    }
}
