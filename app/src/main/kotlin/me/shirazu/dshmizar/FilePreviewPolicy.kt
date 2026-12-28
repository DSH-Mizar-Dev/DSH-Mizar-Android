package me.shirazu.dshmizar

import android.webkit.MimeTypeMap
import kotlin.math.abs
import kotlin.math.sqrt

enum class FilePreviewKind {
    MARKDOWN,
    TEXT,
    IMAGE,
    PDF,
    DOCX,
    OTHER,
}

/**
 * One local-file link resolved through the same classifier the preview uses.
 *
 * Body links, file rows and share paths all ask [FilePreviewPolicy.localFileLink]
 * instead of parsing `file:`/URL fragments themselves.
 */
data class LocalFileLink(
    /** The decoded path sent to `file.read`/`file.stat`. */
    val path: String,
    /** The last path component, used for the title and the type check. */
    val name: String,
    val kind: FilePreviewKind,
) {
    val supported: Boolean get() = kind != FilePreviewKind.OTHER
}

/**
 * One classifier for delivered files, body links and the share copy.
 *
 * File extensions choose the internal renderer. The host's preview hint is useful
 * context, but a client and a host can disagree about a new format, so the phone
 * makes its own decision from the same name every entry point sees.
 */
internal object FilePreviewPolicy {
    const val MAX_SOURCE_BYTES = 64L * 1024 * 1024
    const val MAX_TEXT_PREVIEW_BYTES = 256 * 1024
    const val MAX_DOCX_XML_BYTES = 2 * 1024 * 1024
    const val MAX_DOCX_TEXT_CHARS = 500_000

    /**
     * Rendered PDF page bitmaps retained in the sliding window around the page
     * being read.
     *
     * This is a memory budget, not a page-count limit: every page of a document is
     * listed by `FilePreviewScreen` and rendered only when its lazy row approaches
     * the viewport. Pages that fall outside this window are dropped from memory and
     * rendered again if the reader scrolls back. The size covers a typical
     * viewport of two or three pages plus one prefetched neighbour on each side.
     */
    const val MAX_PDF_LOADED_PAGES = 5

    /** How many neighbouring pages are requested around the visible page. */
    const val PDF_PREFETCH_PAGES = 1

    /** The largest bitmap rendered for any single PDF page, in pixels. */
    const val MAX_PDF_PIXELS = 8_000_000L

    fun kindOf(name: String): FilePreviewKind {
        val base = name.substringAfterLast('/').substringAfterLast('\\').lowercase()
        if (base in NAMED_TEXT_FILES) return FilePreviewKind.TEXT
        val extension = base.substringAfterLast('.', "")
        return when (extension) {
            "md", "markdown" -> FilePreviewKind.MARKDOWN
            "txt", "log", "json", "jsonc", "yaml", "yml", "toml", "ini", "cfg", "conf", "env", "csv",
            "kt", "kts", "java", "py", "pyi", "ts", "tsx", "js", "jsx", "mjs", "cjs", "css", "scss", "less",
            "html", "htm", "xml", "svg", "plist",
            "swift", "rs", "go", "c", "h", "cc", "cpp", "cxx", "hpp", "hh", "m", "mm", "cs", "rb", "php",
            "lua", "dart", "scala", "groovy", "gradle", "properties", "sh", "bash", "zsh", "bat", "cmd",
            "ps1", "sql", "diff", "patch", "mk",
            -> FilePreviewKind.TEXT
            "png", "jpg", "jpeg", "webp", "gif", "bmp" -> FilePreviewKind.IMAGE
            "pdf" -> FilePreviewKind.PDF
            "docx" -> FilePreviewKind.DOCX
            else -> FilePreviewKind.OTHER
        }
    }

    fun isSupported(name: String): Boolean = kindOf(name) != FilePreviewKind.OTHER

    fun isLocalFileLink(target: String): Boolean {
        val value = target.trim()
        if (value.isEmpty() || value.startsWith("#")) return false
        if (value.startsWith("file:", ignoreCase = true)) return true
        val scheme = value.substringBefore(':', missingDelimiterValue = "")
        return scheme.isEmpty()
    }

    fun localPath(target: String): String {
        val value = target.trim().substringBefore('#').substringBefore('?')
        val withoutScheme = if (value.startsWith("file:", ignoreCase = true)) {
            value.substringAfter("file:", "")
        } else {
            value
        }
        return runCatching {
            java.net.URLDecoder.decode(withoutScheme.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(withoutScheme).removePrefix("//")
    }

    fun fileName(target: String): String =
        localPath(target).trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
            .ifBlank { "file" }

    /**
     * Resolve a local link target, or `null` when it is a web link or blank.
     *
     * The returned [LocalFileLink.name] is the preview title and [kind] is chosen
     * through [kindOf], so a link and a delivered file with the same extension
     * always open the same renderer.
     */
    fun localFileLink(target: String): LocalFileLink? {
        if (!isLocalFileLink(target)) return null
        val path = localPath(target).trim()
        if (path.isEmpty()) return null
        val name = fileName(target)
        return LocalFileLink(path = path, name = name, kind = kindOf(name))
    }

    fun safeShareName(name: String): String {
        val cleaned = name
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .map { character ->
                if (character.isISOControl() || character in "\\/:*?\"<>|") '_' else character
            }
            .joinToString("")
            .trim()
            .trim('.')
        return cleaned.ifBlank { "file" }.take(160)
    }

    fun mediaType(name: String): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        val known = when (extension) {
            "md", "markdown" -> "text/markdown"
            "txt", "log" -> "text/plain"
            "json" -> "application/json"
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> null
        }
        return known
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"
    }

    /**
     * The render scale for one PDF page under the per-page pixel budget.
     *
     * At most [maxScale] (the renderer's 2x sharpness cap) and never more than
     * [maxPixels] pixels across the whole bitmap, so a huge page is downscaled
     * instead of allocating a bitmap past the memory ceiling. Invalid dimensions
     * or budgets return 0.0 rather than inventing a scale.
     */
    fun pdfPageScale(
        pageWidth: Int,
        pageHeight: Int,
        maxPixels: Long = MAX_PDF_PIXELS,
        maxScale: Double = 2.0,
    ): Double {
        if (pageWidth <= 0 || pageHeight <= 0 || maxPixels <= 0 || maxScale <= 0.0) return 0.0
        val basePixels = pageWidth.toDouble() * pageHeight.toDouble()
        if (basePixels <= 0.0) return 0.0
        val capped = sqrt(maxPixels.toDouble() / basePixels)
        return minOf(maxScale, capped)
    }

    /**
     * Keep the bitmap window around [focusIndex], dropping far pages first.
     *
     * The returned map is ordered nearest-first, which is also the order a caller
     * should keep its cache in when it serializes the window.
     */
    fun <T> retainPdfPages(
        pages: Map<Int, T>,
        focusIndex: Int,
        limit: Int = MAX_PDF_LOADED_PAGES,
    ): Map<Int, T> {
        if (limit <= 0 || pages.isEmpty()) return emptyMap()
        val ordered = pages.entries.sortedWith(
            compareBy<Map.Entry<Int, T>> { abs(it.key - focusIndex) }.thenBy { it.key },
        )
        val result = LinkedHashMap<Int, T>()
        for (entry in ordered.take(limit)) result[entry.key] = entry.value
        return result
    }

    /**
     * The pages the viewer should request for a visible page range.
     *
     * Pages already loaded, in flight, or failed are excluded; the page count
     * bounds the result so a document of any length is requested a window at a
     * time rather than all at once.
     */
    fun pdfPagesNeeded(
        visible: IntRange,
        pageCount: Int,
        loaded: Set<Int>,
        loading: Set<Int>,
        failed: Set<Int>,
        prefetch: Int = PDF_PREFETCH_PAGES,
    ): List<Int> {
        if (pageCount <= 0 || visible.isEmpty()) return emptyList()
        val reach = prefetch.coerceAtLeast(0)
        val from = (visible.first - reach).coerceAtLeast(0)
        val to = (visible.last + reach).coerceAtMost(pageCount - 1)
        if (from > to) return emptyList()
        return (from..to).filter { it !in loaded && it !in loading && it !in failed }
    }

    private val NAMED_TEXT_FILES = setOf(
        "dockerfile",
        "containerfile",
        "makefile",
        "gnumakefile",
        ".gitignore",
        ".gitattributes",
        ".gitmodules",
    )
}
