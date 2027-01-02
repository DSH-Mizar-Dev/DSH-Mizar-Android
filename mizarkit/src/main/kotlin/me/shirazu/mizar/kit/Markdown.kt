package me.shirazu.mizar.kit

import me.shirazu.mizar.kit.core.withCore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.coreArray
import me.shirazu.mizar.kit.core.coreInt
import me.shirazu.mizar.kit.core.coreString
import me.shirazu.mizar.kit.core.parseCoreArray

/** How a run of markdown text should be drawn. */
enum class MarkdownStyle { BOLD, ITALIC, CODE, CODE_BLOCK, HEADING, LIST_ITEM, QUOTE, LINK }

/** One styled run, as offsets into [MarkdownDocument.text]. */
data class MarkdownSpan(
    val start: Int,
    val end: Int,
    val style: MarkdownStyle,
    /**
     * Where a [MarkdownStyle.LINK] run points, when the source said.
     *
     * The label is what gets drawn; this is what a tap has to open. Kept here rather
     * than re-parsed by the UI so there is one place that understands `[label](url)`
     * (the destination is still never drawn -- see the parser's note).
     */
    val url: String? = null,
)

/**
 * A parsed message.
 *
 * @property text the source text with markers removed, which is what gets drawn.
 * @property spans the styling, in offset order and never overlapping.
 * @property plain whether parsing was given up on and the text is verbatim.
 */
data class MarkdownDocument(
    val text: String,
    val spans: List<MarkdownSpan>,
    val plain: Boolean,
)

/**
 * The panel's markdown, parsed without a library.
 *
 * Block parsing runs in `Mizar-Core` (`markdown_parse_json`) so Android and iOS
 * share fence, heading, list, quote, table and image rules. The shell keeps the
 * inline span model and Compose rendering; `parse` never throws and never loses
 * a non-empty message.
 */
object Markdown {

    /**
     * Whether the text is worth parsing at all.
     *
     * A cheap character scan, ported from the iOS client: most replies are plain
     * sentences, and running a parser over every one of them to discover that is
     * work for nothing.
     */
    fun looksLikeMarkdown(text: String): Boolean =
        text.contains("**") ||
            text.contains('`') ||
            LINE_MARKER_GATE.containsMatchIn(text) ||
            text.contains("](")

    /**
     * Parse, or return the text verbatim when there is nothing to parse.
     *
     * @param source the message body.
     */
    fun parse(source: String): MarkdownDocument {
        synchronized(parseCache) { parseCache[source]?.let { return it } }
        val parsed = parseUncached(source)
        synchronized(parseCache) { parseCache[source] = parsed }
        return parsed
    }

    private fun parseUncached(source: String): MarkdownDocument {
        if (!looksLikeMarkdown(source)) return MarkdownDocument(source, emptyList(), plain = true)

        return try {
            val document = parseBlocks(source)
            // **Never lose a message.** A body that parses to nothing — the degenerate
            // case being a lone ``` fence, whose markers are the whole message — is
            // drawn verbatim instead of disappearing. Losing text is the one failure
            // this parser must not have.
            if (document.text.isBlank() && source.isNotBlank()) {
                MarkdownDocument(source, emptyList(), plain = true)
            } else {
                document
            }
        } catch (_: Throwable) {
            // A parser that can fail a message is worse than one that cannot style it.
            MarkdownDocument(source, emptyList(), plain = true)
        }
    }

    private fun parseBlocks(source: String): MarkdownDocument {
        val json = withCore { core -> core.markdownParseJson(source) }
        val blocks = parseCoreArray(json) ?: return MarkdownDocument(source, emptyList(), plain = true)
        val out = StringBuilder()
        val spans = mutableListOf<MarkdownSpan>()

        fun separator() {
            if (out.isNotEmpty()) out.append('\n')
        }

        for (element in blocks) {
            val block = element as? JsonObject ?: continue
            when (block.coreString("kind")) {
                "paragraph" -> {
                    val text = block.coreString("text").orEmpty()
                    if (text.isNotEmpty()) {
                        separator()
                        appendInlineText(text, out, spans)
                    }
                }

                "heading" -> {
                    val text = block.coreString("text").orEmpty()
                    if (text.isNotEmpty()) {
                        separator()
                        val start = out.length
                        out.append(text)
                        spans += MarkdownSpan(start, out.length, MarkdownStyle.HEADING)
                    }
                }

                "list" -> {
                    val items = block.coreArray("items")
                    for (item in items) {
                        val obj = item as? JsonObject ?: continue
                        val text = obj.coreString("text").orEmpty()
                        if (text.isEmpty()) continue
                        separator()
                        val start = out.length
                        out.append(text)
                        spans += MarkdownSpan(start, out.length, MarkdownStyle.LIST_ITEM)
                    }
                }

                "quote" -> {
                    val text = block.coreString("text").orEmpty()
                    if (text.isNotEmpty()) {
                        separator()
                        val lines = text.split('\n')
                        for ((index, line) in lines.withIndex()) {
                            if (index > 0) out.append('\n')
                            val start = out.length
                            out.append(line)
                            if (out.length > start) {
                                spans += MarkdownSpan(start, out.length, MarkdownStyle.QUOTE)
                            }
                        }
                    }
                }

                "code" -> {
                    val text = block.coreString("text").orEmpty()
                    if (text.isNotEmpty()) {
                        separator()
                        val start = out.length
                        out.append(text)
                        spans += MarkdownSpan(start, out.length, MarkdownStyle.CODE_BLOCK)
                    }
                }

                "table" -> {
                    val table = block["table"] as? JsonObject ?: continue
                    val header = (table["header"] as? JsonArray)?.joinToString(" | ") { cellText(it) }.orEmpty()
                    val rows = table["rows"] as? JsonArray
                    val lines = buildList {
                        if (header.isNotEmpty()) add(header)
                        rows?.forEach { row ->
                            val cells = (row as? JsonArray)?.joinToString(" | ") { cellText(it) }.orEmpty()
                            if (cells.isNotEmpty()) add(cells)
                        }
                    }
                    if (lines.isNotEmpty()) {
                        separator()
                        out.append(lines.joinToString("\n"))
                    }
                }

                "divider" -> {
                    separator()
                    out.append("---")
                }

                "image" -> {
                    val alt = block.coreString("alt").orEmpty()
                    val path = block.coreString("path").orEmpty()
                    separator()
                    out.append("![$alt]($path)")
                }
            }
        }
        return MarkdownDocument(
            text = out.toString(),
            spans = spans.sortedBy { it.start },
            plain = false,
        )
    }

    private fun cellText(element: kotlinx.serialization.json.JsonElement): String =
        (element as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()

    /** Inline markers, resolved left to right within each paragraph line. */
    private fun appendInlineText(text: String, out: StringBuilder, spans: MutableList<MarkdownSpan>) {
        val lines = text.split('\n')
        for ((index, line) in lines.withIndex()) {
            if (index > 0) out.append('\n')
            appendInline(line, out, spans)
        }
    }

    private fun appendInline(line: String, out: StringBuilder, spans: MutableList<MarkdownSpan>) {
        var index = 0
        while (index < line.length) {
            val code = matchDelimited(line, index, "`", "`")
            if (code != null) {
                val start = out.length
                out.append(code.first)
                spans += MarkdownSpan(start, out.length, MarkdownStyle.CODE)
                index = code.second
                continue
            }

            val bold = matchDelimited(line, index, "**", "**")
            if (bold != null) {
                val start = out.length
                out.append(bold.first)
                spans += MarkdownSpan(start, out.length, MarkdownStyle.BOLD)
                index = bold.second
                continue
            }

            val link = LINK.find(line, index)
            if (link != null && link.range.first == index) {
                val start = out.length
                out.append(link.groupValues[1])
                spans += MarkdownSpan(
                    start,
                    out.length,
                    MarkdownStyle.LINK,
                    url = link.groupValues[2].trim().takeIf { it.isNotEmpty() },
                )
                index = link.range.last + 1
                continue
            }

            val italic = matchDelimited(line, index, "*", "*") ?: matchDelimited(line, index, "_", "_")
            if (italic != null && italic.first.isNotEmpty()) {
                val start = out.length
                out.append(italic.first)
                spans += MarkdownSpan(start, out.length, MarkdownStyle.ITALIC)
                index = italic.second
                continue
            }

            out.append(line[index])
            index += 1
        }
    }

    /**
     * Find `open` at [from] and the matching `close` after it.
     *
     * @returns the inner text and the index just past the closing marker, or `null`
     *   when the pair is not there — an unmatched marker is left as literal text.
     */
    private fun matchDelimited(line: String, from: Int, open: String, close: String): Pair<String, Int>? {
        if (!line.startsWith(open, from)) return null
        val contentStart = from + open.length
        if (open == "*" && line.startsWith("**", from)) return null
        val end = line.indexOf(close, contentStart)
        if (end < 0 || end == contentStart) return null
        return line.substring(contentStart, end) to (end + close.length)
    }

    /**
     * The gate for the line-anchored markers: a heading, a list item or a quote.
     *
     * A regular expression anchored on `^` or a newline, rather than the substrings
     * this started as (`"\n# "` and friends): those only matched a marker in the
     * *middle* of a message, so a body that was entirely a heading or a list — the
     * common case of a short reply — never reached the parser and was drawn with its
     * markers visible.
     */
    private val LINE_MARKER_GATE = Regex("(^|\\n)(?:#{1,6} |[-*+] |\\d+\\. |> )")
    private val LINK = Regex("\\[([^\\]]+)]\\(([^)]*)\\)")

    /** Bounded parse cache: composition may ask for the same reply on every frame. */
    private val parseCache = object : LinkedHashMap<String, MarkdownDocument>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, MarkdownDocument>?,
        ): Boolean = size > MAX_PARSE_CACHE_ENTRIES
    }
    private const val MAX_PARSE_CACHE_ENTRIES = 128
}
