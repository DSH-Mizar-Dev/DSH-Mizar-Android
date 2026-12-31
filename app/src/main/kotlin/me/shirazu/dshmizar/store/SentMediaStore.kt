package me.shirazu.dshmizar.store

import me.shirazu.mizar.kit.core.withCore
import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.shirazu.dshmizar.DraftAttachment
import me.shirazu.dshmizar.StagedAttachment
import me.shirazu.mizar.kit.ConversationAttachment
import me.shirazu.mizar.kit.attachmentDisplayName
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * One attachment inside a [SentMediaBundle].
 *
 * The bytes live in the store's private directory and are named by the optional
 * `*FileName` fields. `byteSize` and `name` describe what the host was sent, so a
 * user bubble can rebuild its [ConversationAttachment] metadata without asking
 * the host or decoding base64 from history.
 */
@Serializable
data class SentMediaItem(
    /** Stable identity, also used to name this item's copies on disk. */
    val id: String,
    /** Whether this was sent as an image. */
    val isImage: Boolean,
    /** The file name shown to the operator. */
    val name: String,
    /** The IANA media type, e.g. `image/jpeg`. */
    val mediaType: String,
    /** The byte size of the uploaded file, for display and metadata recovery. */
    val byteSize: Long,
    /** Corrected pixel width for images, when known. */
    val pixelWidth: Int? = null,
    /** Corrected pixel height for images, when known. */
    val pixelHeight: Int? = null,
    /** The display image, or the original copy for a file. */
    val displayFileName: String? = null,
    /** The preview thumbnail, when the caller supplied one. */
    val thumbnailFileName: String? = null,
    /** The untouched original copy kept beside any derived display copy. */
    val originalFileName: String? = null,
    /** When this item was recorded, in epoch milliseconds. */
    val createdAt: Long = 0L,
    /** Lowercase hex SHA-256 of the original copy, used to deduplicate retries. */
    val sha256: String? = null,
) {
    /** `image` or `file`, matching [ConversationAttachment.kind]. */
    val kind: String get() = if (isImage) "image" else "file"

    /** Alias matching [ConversationAttachment.bytes]. */
    val bytes: Long get() = byteSize

    /** Width divided by height, or 1 when either dimension is unknown. */
    val aspectRatio: Float
        get() {
            val width = pixelWidth
            val height = pixelHeight
            if (width == null || height == null || width <= 0 || height <= 0) return 1f
            return width.toFloat() / height.toFloat()
        }

    /** The lowercased file extension derived from the name or media type. */
    val fileExtension: String
        get() = extensionFromName(name) ?: extensionFromMediaType(mediaType) ?: ""

    /**
     * Metadata for the host transcript's attachment list.
     *
     * `id` stays null: this is the phone's local archive, not a host attachment id.
     */
    fun toConversationAttachment(): ConversationAttachment = ConversationAttachment(
        kind = kind,
        name = name,
        bytes = byteSize,
        mediaType = mediaType,
        id = null,
    )
}

/**
 * One media send: what was attached, keyed by session and prompt text.
 */
@Serializable
data class SentMediaBundle(
    /** Stable identity of this send. */
    val id: String,
    /** The conversation this send belongs to. */
    val sessionId: String,
    /** The normalized prompt text shown in the conversation. */
    val promptKey: String,
    /** Whether the operator sent media with no words of their own. */
    val isMediaOnlyPlaceholder: Boolean,
    /** When this send was recorded; also orders LRU eviction. */
    val createdAt: Long,
    /** The stored attachments, in their original order. */
    val items: List<SentMediaItem>,
    /** Last explicit access via [SentMediaStore.touch] or [SentMediaStore.lease]. */
    val lastAccessedAtMillis: Long? = null,
) {
    /** Sum of the original byte sizes of this bundle's items. */
    val totalByteSize: Long get() = items.sumOf { it.byteSize }
}

/**
 * One file to archive after the host accepted a send.
 *
 * [file] is the staged upload file (or the original file); [displayFile] and
 * [thumbnailFile] are optional derived copies. Everything is copied, never moved,
 * so callers can keep using or deleting their upload drafts independently.
 */
data class SentMediaSource(
    val file: File,
    val name: String,
    val kind: String = "file",
    val mediaType: String? = null,
    val isImage: Boolean = kind == "image",
    val pixelWidth: Int? = null,
    val pixelHeight: Int? = null,
    val displayFile: File? = null,
    val thumbnailFile: File? = null,
    /** A separate original copy; defaults to [file] when omitted. */
    val originalFile: File? = null,
    /** Override for the reported sent byte size; defaults to the source file length. */
    val byteSize: Long? = null,
)

/** Adapter from the picker staging record to the archive source. */
fun StagedAttachment.toSentMediaSource(): SentMediaSource = SentMediaSource(
    file = file,
    name = name,
    kind = kind,
    mediaType = mediaType,
    isImage = kind == "image",
    pixelWidth = pixelWidth,
    pixelHeight = pixelHeight,
    displayFile = displayFile,
    thumbnailFile = thumbnailFile,
)

/** Adapter from a composer/upload draft to the archive source. */
fun DraftAttachment.toSentMediaSource(): SentMediaSource = SentMediaSource(
    file = file,
    name = name,
    kind = kind,
    mediaType = mediaType,
    isImage = kind == "image",
    pixelWidth = pixelWidth,
    pixelHeight = pixelHeight,
    displayFile = displayFile,
    thumbnailFile = thumbnailFile,
)

/**
 * Trim outer whitespace and normalize line endings for prompt matching.
 */
fun normalizePromptKey(text: String): String = withCore { core ->
    core.sentMediaPromptKey(text.replace("\r\n", "\n").replace('\r', '\n'))
}

/**
 * Strip the `[File: name]` + host path blocks the desktop appends to a user
 * message for each file attachment.
 *
 * The phone archives media under what the operator typed, while the transcript
 * text carries the host's own fallback path parts (`[File: e2e-doc.txt]\n/tmp/...`).
 * Without stripping those trailing blocks the local bubble can never find its
 * own archived bytes after a file or mixed image+file send.
 */
fun stripHostFilePlaceholders(text: String): String {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    var end = lines.size
    while (end >= 2) {
        val header = lines[end - 2].trim()
        val path = lines[end - 1].trim()
        val isPlaceholder = header.startsWith("[File: ") && header.endsWith("]") &&
            header.length > "[File: ]".length
        val isHostPath = path.startsWith("/") ||
            (path.length > 2 && path[1] == ':' && (path[2] == '\\' || path[2] == '/'))
        if (!isPlaceholder || !isHostPath) break
        end -= 2
        while (end > 0 && lines[end - 1].isBlank()) end--
    }
    if (end == lines.size) return normalized
    return lines.subList(0, end).joinToString("\n").trimEnd()
}

/** The key used to match a conversation user message with locally sent media. */
fun sentPromptKey(text: String): String = normalizePromptKey(stripHostFilePlaceholders(text))

/**
 * Whether [text] is the host's synthetic attachment-only placeholder.
 *
 * Accepts `[Photo]`, `[File]`, `[File: name]`, and the multi-line summaries the
 * host writes when one prompt carries several attachments. Text merely containing
 * a placeholder (`see [Photo]`) is not a placeholder.
 */
fun isAutoPlaceholderPrompt(text: String): Boolean {
    val normalized = normalizePromptKey(text)
    if (normalized.isEmpty()) return false
    val lines = normalized.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return false
    return lines.all { line ->
        line == "[Photo]" ||
            line == "[File]" ||
            (line.startsWith("[File: ") && line.endsWith("]") && line.length > "[File: ]".length)
    }
}

/** Whether [text] can only have come from a media-only send (blank or placeholder). */
fun isMediaOnlyPrompt(text: String): Boolean {
    val normalized = normalizePromptKey(text)
    return normalized.isEmpty() || isAutoPlaceholderPrompt(normalized)
}

@Serializable
internal data class SentMediaIndex(
    val version: Int = 1,
    val bundles: List<SentMediaBundle> = emptyList(),
)

/**
 * Persistent local archive of media the operator sent successfully.
 *
 * The host stores uploaded attachments against the user message, but a transcript
 * reload often carries only the placeholder text and never the bytes. This store
 * copies the display image, thumbnail and original file into private app storage
 * under `filesDir/sent-media` (not `cacheDir`, so clearing caches does not erase
 * sent media) and records an index keyed by `sessionId + promptKey`. Nothing here
 * is ever uploaded.
 *
 * All public operations are serialized on one monitor. Callers should invoke
 * [record] off the main thread because it streams files to disk. The primary
 * constructor takes an injected directory and has no Android dependency; the
 * [Context] constructor is the production default.
 *
 * Shared core owns media-only detection and prompt-key trimming. The persisted
 * archive stays Android-shaped (epoch-ms dates, original/display/thumbnail names,
 * per-item SHA-256, lease timestamps and the versioned `SentMediaIndex` wrapper);
 * the core `SentMediaBundle` codec is the iOS reference-date bare array and would
 * drop those fields.
 */
class SentMediaStore(
    private val rootDirectory: File,
    maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    private val moveAtomically: (File, File) -> Unit = ::atomicallyMove,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    constructor(
        context: Context,
        maxStorageBytes: Long = DEFAULT_MAX_STORAGE_BYTES,
    ) : this(
        rootDirectory = File(context.filesDir, "sent-media"),
        maxStorageBytes = maxStorageBytes,
    )

    private val maxStorageBytes: Long = maxStorageBytes.coerceAtLeast(0L)
    private val lock = Any()
    private var entries: List<SentMediaBundle> = readIndex(rootDirectory)
    private val leaseCounts = mutableMapOf<String, Int>()
    private val deferredDeletes = mutableMapOf<String, MutableList<File>>()

    /** Bumped after every successful mutation so UI observers can refresh cheaply. */
    @Volatile
    var revision: Long = 0L
        private set

    // MARK: - Recording

    /**
     * Archive the media for a send that succeeded.
     *
     * Files are copied, never moved. The index is written atomically; on any
     * failure (unreadable source, zero-byte file, failed index write) the store
     * leaves the previous index and files untouched and returns `null`.
     *
     * @param sessionId conversation that received the send.
     * @param promptText the prompt key the conversation will show; trimmed here.
     * @param sourceFiles the attachments that were sent.
     * @param nowMillis timestamp used for `createdAt` and LRU ordering.
     * @param rawUserText what the operator typed, when the caller knows it; when
     *   omitted, a blank or synthetic placeholder [promptText] counts as media-only.
     * @return the recorded bundle, or `null` when nothing was stored or the new
     *   bundle was immediately evicted by the storage cap.
     */
    fun record(
        sessionId: String,
        promptText: String,
        sourceFiles: List<SentMediaSource>,
        nowMillis: Long = clock(),
        rawUserText: String? = null,
    ): SentMediaBundle? = synchronized(lock) {
        if (sessionId.isEmpty() || sourceFiles.isEmpty()) return null
        val normalizedPrompt = normalizePromptKey(promptText)
        val userTyped = rawUserText != null && rawUserText.trim().isNotEmpty()
        val mediaOnly = if (rawUserText != null) {
            me.shirazu.mizar.kit.core.withCore { core ->
                core.sentMediaIsMediaOnly(rawUserText)
            }
        } else {
            isMediaOnlyPrompt(normalizedPrompt)
        }

        val sessionDirectory = sessionDirectory(sessionId)
        if (!sessionDirectory.isDirectory && !sessionDirectory.mkdirs() && !sessionDirectory.isDirectory) {
            return null
        }

        val staged = mutableListOf<File>()
        val items = mutableListOf<SentMediaItem>()
        var failed = false
        for (source in sourceFiles) {
            val item = runCatching { stageItem(source, sessionDirectory, nowMillis, staged) }.getOrNull()
            if (item == null) {
                failed = true
                break
            }
            items.add(item)
        }
        if (failed) {
            cleanupStaged(staged, sessionDirectory)
            return null
        }

        val promptKey = when {
            normalizedPrompt.isEmpty() -> placeholderPromptText(items)
            isAutoPlaceholderPrompt(normalizedPrompt) && !userTyped -> placeholderPromptText(items)
            else -> normalizedPrompt
        }
        val previous = entries
        val duplicateIndex = previous.indexOfFirst { bundle ->
            bundle.sessionId == sessionId &&
                bundle.promptKey == promptKey &&
                sameAttachments(bundle.items, items)
        }
        val bundle = SentMediaBundle(
            id = if (duplicateIndex >= 0) previous[duplicateIndex].id else UUID.randomUUID().toString(),
            sessionId = sessionId,
            promptKey = promptKey,
            isMediaOnlyPlaceholder = mediaOnly,
            createdAt = nowMillis,
            items = items,
            lastAccessedAtMillis = null,
        )
        val candidates = if (duplicateIndex >= 0) {
            previous.filterIndexed { index, _ -> index != duplicateIndex } + bundle
        } else {
            previous + bundle
        }
        val (finalEntries, victims) = selectEvictions(candidates, maxStorageBytes)

        val persisted = runCatching { writeIndex(finalEntries) }
        if (persisted.isFailure) {
            cleanupStaged(staged, sessionDirectory)
            return null
        }

        entries = finalEntries
        if (duplicateIndex >= 0) {
            retireBundleFiles(previous[duplicateIndex], bundle.id)
        }
        victims.forEach { deleteBundleAssets(it) }
        revision += 1L

        if (finalEntries.any { it.id == bundle.id }) bundle else null
    }

    // MARK: - Lookup

    /**
     * All bundles recorded for a prompt text in one session, oldest first.
     *
     * A blank query matches the session's media-only placeholder sends. Queries
     * are matched after trimming and line-ending normalization, and synthetic
     * placeholder spellings are matched against the canonical labels derived from
     * the stored items.
     */
    fun bundles(sessionId: String, promptText: String): List<SentMediaBundle> = synchronized(lock) {
        bundlesLocked(sessionId, promptText)
    }

    /** All bundles in one session, oldest first. */
    fun bundles(sessionId: String): List<SentMediaBundle> = synchronized(lock) {
        if (sessionId.isEmpty()) return emptyList()
        entries.filter { it.sessionId == sessionId }.sortedBy { it.createdAt }
    }

    /** A snapshot of every bundle across all sessions, oldest first. */
    fun allBundles(): List<SentMediaBundle> = synchronized(lock) {
        entries.sortedBy { it.createdAt }
    }

    /**
     * One bundle for a prompt text, counted from the newest matching send.
     *
     * `occurrenceFromEnd == 0` is the most recent send with this text, `1` the
     * one before it, and so on. A session only ever matches its own sends.
     */
    fun bundle(
        sessionId: String,
        promptText: String,
        occurrenceFromEnd: Int = 0,
    ): SentMediaBundle? = synchronized(lock) {
        val matches = bundlesLocked(sessionId, promptText)
        if (occurrenceFromEnd < 0 || occurrenceFromEnd >= matches.size) return null
        matches[matches.size - 1 - occurrenceFromEnd]
    }

    /** One bundle by its stable id. */
    fun bundleById(bundleId: String): SentMediaBundle? = synchronized(lock) {
        entries.firstOrNull { it.id == bundleId }
    }

    // MARK: - Files

    /** The full-fidelity local copy for an item, preferring the original. */
    fun itemFile(item: SentMediaItem, sessionId: String): File? = synchronized(lock) {
        resolveFileLocked(sessionId, item.originalFileName)
            ?: resolveFileLocked(sessionId, item.displayFileName)
            ?: resolveFileLocked(sessionId, item.thumbnailFileName)
    }

    /** The display image (or the original copy for a file), falling back to the original. */
    fun displayFile(item: SentMediaItem, sessionId: String): File? = synchronized(lock) {
        resolveFileLocked(sessionId, item.displayFileName)
            ?: resolveFileLocked(sessionId, item.originalFileName)
    }

    /** The preview thumbnail, when one was supplied at record time. */
    fun thumbnailFile(item: SentMediaItem, sessionId: String): File? = synchronized(lock) {
        resolveFileLocked(sessionId, item.thumbnailFileName)
    }

    /** The untouched original upload copy, when it still exists on disk. */
    fun originalFile(item: SentMediaItem, sessionId: String): File? = synchronized(lock) {
        resolveFileLocked(sessionId, item.originalFileName)
    }

    // MARK: - Access / leases

    /**
     * Mark a bundle as recently used for LRU eviction.
     *
     * Lookup and file accessors are intentionally side-effect free; call this
     * when the UI actually presents a bundle so its last-access time is fresher
     * than its `createdAt`.
     */
    fun touch(bundleId: String, nowMillis: Long = clock()): Boolean = synchronized(lock) {
        val index = entries.indexOfFirst { it.id == bundleId }
        if (index < 0) return false
        val current = entries[index]
        val updated = current.copy(lastAccessedAtMillis = maxOf(nowMillis, current.createdAt))
        entries = entries.toMutableList().also { it[index] = updated }
        true
    }

    /**
     * Pin a bundle while a viewer is reading its files.
     *
     * A leased bundle is skipped by LRU eviction (and by duplicate replacement
     * cleanup) until [Lease.close] is called. Close the lease when the preview,
     * gallery or share sheet no longer needs the file paths.
     */
    fun lease(bundleId: String): Lease? = synchronized(lock) {
        val index = entries.indexOfFirst { it.id == bundleId }
        if (index < 0) return null
        leaseCounts[bundleId] = (leaseCounts[bundleId] ?: 0) + 1
        val current = entries[index]
        val updated = current.copy(lastAccessedAtMillis = maxOf(clock(), current.createdAt))
        entries = entries.toMutableList().also { it[index] = updated }
        Lease(this, bundleId)
    }

    class Lease internal constructor(
        private val store: SentMediaStore,
        val bundleId: String,
    ) : AutoCloseable {
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            store.release(bundleId)
        }
    }

    private fun release(bundleId: String) = synchronized(lock) {
        val current = leaseCounts[bundleId] ?: 0
        if (current <= 1) {
            leaseCounts.remove(bundleId)
            val pending = deferredDeletes.remove(bundleId)
            if (!pending.isNullOrEmpty()) deleteFiles(pending)
            trimToCapLocked()
        } else {
            leaseCounts[bundleId] = current - 1
        }
        Unit
    }

    // MARK: - Removal and accounting

    /** Remove every bundle and asset file belonging to one session. */
    fun forgetSession(sessionId: String): Boolean = synchronized(lock) {
        if (sessionId.isEmpty()) return false
        val removed = entries.filter { it.sessionId == sessionId }
        if (removed.isEmpty()) {
            deleteDirectory(sessionDirectory(sessionId))
            return true
        }
        val remaining = entries.filterNot { it.sessionId == sessionId }
        if (runCatching { writeIndex(remaining) }.isFailure) return false
        entries = remaining
        removed.forEach { bundle ->
            leaseCounts.remove(bundle.id)
            deferredDeletes.remove(bundle.id)
        }
        deleteDirectory(sessionDirectory(sessionId))
        revision += 1L
        true
    }

    /** Remove every stored bundle and asset file. */
    fun clear(): Boolean = synchronized(lock) {
        entries = emptyList()
        leaseCounts.clear()
        deferredDeletes.clear()
        val deleted = runCatching {
            if (rootDirectory.exists()) rootDirectory.deleteRecursively() else true
        }.getOrDefault(false)
        revision += 1L
        deleted
    }

    /** Bytes currently occupied by stored asset files, excluding the index. */
    fun storedBytes(): Long = synchronized(lock) {
        entries.sumOf { bundleStoredBytes(it) }
    }

    // MARK: - Internals

    private fun bundlesLocked(sessionId: String, promptText: String): List<SentMediaBundle> {
        if (sessionId.isEmpty()) return emptyList()
        val query = sentPromptKey(promptText)
        return entries
            .filter { it.sessionId == sessionId && matchesPrompt(it, query) }
            .sortedBy { it.createdAt }
    }

    private fun matchesPrompt(bundle: SentMediaBundle, query: String): Boolean {
        if (query == bundle.promptKey) return true
        if (query.isEmpty()) return bundle.isMediaOnlyPlaceholder
        if (!isAutoPlaceholderPrompt(query)) return false
        if (!bundle.isMediaOnlyPlaceholder) return false
        val canonical = placeholderPromptText(bundle.items)
        if (canonical == query) return true
        // A caller that builds the optimistic bubble from the first attachment
        // alone (as iOS `promptText` does) still matches a multi-item summary.
        val queryLines = query.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val canonicalLines = canonical.split('\n')
        return queryLines.isNotEmpty() &&
            queryLines.size <= canonicalLines.size &&
            canonicalLines.take(queryLines.size) == queryLines
    }

    private fun stageItem(
        source: SentMediaSource,
        sessionDirectory: File,
        nowMillis: Long,
        staged: MutableList<File>,
    ): SentMediaItem? {
        val baseFile = source.file
        if (!isReadableNonEmptyFile(baseFile)) return null
        val originalSource = source.originalFile ?: baseFile
        if (!isReadableNonEmptyFile(originalSource)) return null
        val displaySource = source.displayFile
        if (displaySource != null && !isReadableNonEmptyFile(displaySource)) return null
        val thumbnailSource = source.thumbnailFile
        if (thumbnailSource != null && !isReadableNonEmptyFile(thumbnailSource)) return null

        val id = UUID.randomUUID().toString()
        val image = source.isImage || source.kind.equals("image", ignoreCase = true)
        val name = attachmentDisplayName(source.name.ifBlank { if (image) "photo.jpg" else "attachment" })
        val mediaType = resolvedMediaType(source.mediaType, name, image)
        val extension = extensionFor(name, mediaType, if (image) "jpg" else "bin")

        val originalName = "$id-original.$extension"
        val digest = MessageDigest.getInstance("SHA-256")
        val originalCopy = copyFile(originalSource, File(sessionDirectory, originalName), digest) ?: return null
        staged.add(originalCopy)
        val sha256 = digest.digest().joinToString("") { byte -> "%02x".format(byte) }

        var displayName = originalName
        if (displaySource != null && !sameFile(displaySource, originalSource)) {
            val displayExtension = extensionFromName(displaySource.name) ?: extension
            val targetName = "$id-display.$displayExtension"
            val copied = copyFile(displaySource, File(sessionDirectory, targetName)) ?: return null
            staged.add(copied)
            displayName = targetName
        }

        var thumbnailName: String? = null
        if (thumbnailSource != null) {
            thumbnailName = when {
                sameFile(thumbnailSource, originalSource) -> originalName
                displaySource != null && sameFile(thumbnailSource, displaySource) -> displayName
                else -> {
                    val thumbnailExtension = extensionFromName(thumbnailSource.name) ?: "jpg"
                    val targetName = "$id-thumb.$thumbnailExtension"
                    val copied = copyFile(thumbnailSource, File(sessionDirectory, targetName)) ?: return null
                    staged.add(copied)
                    targetName
                }
            }
        }

        val width = source.pixelWidth?.takeIf { it > 0 }
        val height = source.pixelHeight?.takeIf { it > 0 }
        val byteSize = source.byteSize?.takeIf { it >= 0L } ?: baseFile.length()
        return SentMediaItem(
            id = id,
            isImage = image,
            name = name,
            mediaType = mediaType,
            byteSize = byteSize,
            pixelWidth = if (image) width else null,
            pixelHeight = if (image) height else null,
            displayFileName = displayName,
            thumbnailFileName = thumbnailName,
            originalFileName = originalName,
            createdAt = nowMillis,
            sha256 = sha256,
        )
    }

    private fun copyFile(source: File, target: File, digest: MessageDigest? = null): File? {
        return try {
            source.inputStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        output.write(buffer, 0, read)
                        digest?.update(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (target.isFile && target.length() > 0L) {
                target
            } else {
                runCatching { target.delete() }
                null
            }
        } catch (_: Throwable) {
            runCatching { target.delete() }
            null
        }
    }

    private fun cleanupStaged(staged: List<File>, sessionDirectory: File) {
        staged.forEach { file -> runCatching { file.delete() } }
        pruneEmptySessionDirectory(sessionDirectory)
    }

    private fun selectEvictions(
        candidates: List<SentMediaBundle>,
        maxBytes: Long,
    ): Pair<List<SentMediaBundle>, List<SentMediaBundle>> {
        val remaining = candidates.toMutableList()
        val victims = mutableListOf<SentMediaBundle>()
        var total = remaining.sumOf { bundleStoredBytes(it) }
        while (total > maxBytes) {
            var victimIndex = -1
            var victimOrder = Long.MAX_VALUE
            for ((index, bundle) in remaining.withIndex()) {
                if ((leaseCounts[bundle.id] ?: 0) > 0) continue
                val order = maxOf(bundle.createdAt, bundle.lastAccessedAtMillis ?: bundle.createdAt)
                if (victimIndex < 0 || order < victimOrder) {
                    victimIndex = index
                    victimOrder = order
                }
            }
            if (victimIndex < 0) break
            val victim = remaining.removeAt(victimIndex)
            total -= bundleStoredBytes(victim)
            victims.add(victim)
        }
        return remaining to victims
    }

    private fun trimToCapLocked() {
        val (finalEntries, victims) = selectEvictions(entries, maxStorageBytes)
        if (victims.isEmpty()) return
        if (runCatching { writeIndex(finalEntries) }.isFailure) return
        entries = finalEntries
        victims.forEach { deleteBundleAssets(it) }
        revision += 1L
    }

    private fun retireBundleFiles(bundle: SentMediaBundle, leaseKey: String) {
        val files = bundleFiles(bundle)
        if (files.isEmpty()) return
        if ((leaseCounts[leaseKey] ?: 0) > 0) {
            deferredDeletes.getOrPut(leaseKey) { mutableListOf() }.addAll(files)
        } else {
            deleteFiles(files)
        }
    }

    private fun deleteBundleAssets(bundle: SentMediaBundle) {
        deleteFiles(bundleFiles(bundle))
    }

    private fun deleteFiles(files: Collection<File>) {
        val parents = files.mapNotNull { it.parentFile }.toSet()
        files.forEach { file -> runCatching { file.delete() } }
        parents.forEach { parent -> pruneEmptySessionDirectory(parent) }
    }

    private fun bundleStoredBytes(bundle: SentMediaBundle): Long =
        bundleFiles(bundle).sumOf { file -> file.length() }

    private fun bundleFiles(bundle: SentMediaBundle): List<File> {
        val directory = sessionDirectory(bundle.sessionId)
        return bundle.items
            .flatMap { item ->
                listOfNotNull(item.originalFileName, item.displayFileName, item.thumbnailFileName)
            }
            .distinct()
            .filter { isSafeFileName(it) }
            .map { name -> File(directory, name) }
            .filter { file -> file.isFile }
    }

    private fun resolveFileLocked(sessionId: String, fileName: String?): File? {
        if (sessionId.isEmpty() || fileName.isNullOrEmpty() || !isSafeFileName(fileName)) return null
        val directory = sessionDirectory(sessionId)
        val candidate = File(directory, fileName)
        if (!candidate.isFile) return null
        return runCatching {
            val directoryPath = directory.canonicalFile.path + File.separator
            if (candidate.canonicalFile.path.startsWith(directoryPath)) candidate else null
        }.getOrNull()
    }

    private fun pruneEmptySessionDirectory(directory: File) {
        if (directory == rootDirectory) return
        runCatching {
            if (directory.isDirectory && directory.listFiles()?.isEmpty() == true) directory.delete()
        }
    }

    private fun deleteDirectory(directory: File) {
        runCatching {
            if (directory.exists()) directory.deleteRecursively()
        }
    }

    private fun sessionDirectory(sessionId: String): File =
        File(rootDirectory, safeComponent(sessionId))

    private fun writeIndex(bundleList: List<SentMediaBundle>) {
        if (!rootDirectory.isDirectory && !rootDirectory.mkdirs() && !rootDirectory.isDirectory) {
            throw IOException("sent-media root directory could not be created")
        }
        val target = File(rootDirectory, INDEX_FILE_NAME)
        val temporary = File.createTempFile("index.json.", ".tmp", rootDirectory)
        try {
            val payload = JSON.encodeToString(
                SentMediaIndex.serializer(),
                SentMediaIndex(version = INDEX_VERSION, bundles = bundleList),
            )
            FileOutputStream(temporary).use { output ->
                output.write(payload.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            moveAtomically(temporary, target)
        } finally {
            if (temporary.exists()) runCatching { temporary.delete() }
        }
    }

    companion object {
        const val DEFAULT_MAX_STORAGE_BYTES: Long = 256L * 1024 * 1024
        const val INDEX_FILE_NAME: String = "index.json"
        private const val INDEX_VERSION = 1

        private val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private fun readIndex(rootDirectory: File): List<SentMediaBundle> {
            val indexFile = File(rootDirectory, INDEX_FILE_NAME)
            if (!indexFile.isFile) return emptyList()
            return runCatching {
                JSON.decodeFromString(SentMediaIndex.serializer(), indexFile.readText(Charsets.UTF_8)).bundles
            }.getOrDefault(emptyList())
        }

        private fun placeholderPromptText(items: List<SentMediaItem>): String =
            items.joinToString("\n") { item ->
                if (item.isImage) "[Photo]" else "[File: ${item.name}]"
            }

        private fun sameAttachments(left: List<SentMediaItem>, right: List<SentMediaItem>): Boolean {
            if (left.size != right.size) return false
            return left.zip(right).all { (a, b) ->
                a.isImage == b.isImage &&
                    a.name == b.name &&
                    a.mediaType == b.mediaType &&
                    a.byteSize == b.byteSize &&
                    (a.sha256 == null || b.sha256 == null || a.sha256 == b.sha256) &&
                    a.pixelWidth == b.pixelWidth &&
                    a.pixelHeight == b.pixelHeight
            }
        }

        private fun isReadableNonEmptyFile(file: File): Boolean =
            file.isFile && file.canRead() && file.length() > 0L

        private fun sameFile(left: File, right: File): Boolean =
            runCatching { left.canonicalFile == right.canonicalFile }
                .getOrDefault(left.absoluteFile == right.absoluteFile)

        private fun isSafeFileName(name: String): Boolean =
            name.isNotEmpty() &&
                name != "." &&
                name != ".." &&
                !name.contains('/') &&
                !name.contains('\\') &&
                !name.contains('\u0000') &&
                File(name).name == name

        private fun resolvedMediaType(raw: String?, name: String, isImage: Boolean): String {
            raw?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            val mapped = when (extensionFromName(name)) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "heic", "heif" -> "image/heic"
                "pdf" -> "application/pdf"
                "txt" -> "text/plain"
                "md" -> "text/markdown"
                "json" -> "application/json"
                "zip" -> "application/zip"
                else -> null
            }
            if (mapped != null) return mapped
            return if (isImage) "image/jpeg" else "application/octet-stream"
        }

        private fun extensionFor(name: String, mediaType: String, fallback: String): String =
            extensionFromName(name) ?: extensionFromMediaType(mediaType) ?: fallback

        /**
         * A deterministic single path component with no separators or dots.
         *
         * Keeps ASCII letters, digits and `-`; every other code point (including
         * `_`, `.` and `/`) is escaped so two different session ids cannot collide
         * on the filesystem and `../../x` stays inside the store root.
         */
        private fun safeComponent(raw: String): String {
            if (raw.isEmpty()) return "session"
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

    }
}

private fun extensionFromName(name: String): String? {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension.isEmpty() || extension.length > 16) return null
    if (!extension.all { ch -> ch in 'a'..'z' || ch in '0'..'9' }) return null
    return extension
}

private fun extensionFromMediaType(mediaType: String?): String? {
    val raw = mediaType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
    return when (raw) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/heic", "image/heif" -> "heic"
        "application/pdf" -> "pdf"
        "text/plain" -> "txt"
        "text/markdown", "text/x-markdown" -> "md"
        "application/json" -> "json"
        "application/zip" -> "zip"
        else -> null
    }
}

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
