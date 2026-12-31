package me.shirazu.dshmizar.ui.conversation

import me.shirazu.mizar.kit.core.withCore
import kotlinx.serialization.json.JsonObject
import me.shirazu.mizar.kit.core.MizarCore
import me.shirazu.mizar.kit.core.coreInt
import me.shirazu.mizar.kit.core.coreString
import me.shirazu.mizar.kit.core.parseCoreArray

/**
 * A single-pass, dependency-free source highlighter for the file preview page,
 * Markdown code blocks and the code surface.
 *
 * The lexer, language detection and UTF-16 span computation live in
 * `Mizar-Core` (`mizar-text`), shared with iOS; this file keeps the Android
 * language enum, line model and the byte-budget presentation contract.
 */

/** A language the preview highlighter knows. */
enum class CodeSyntaxLanguage(val wire: String) {
    KOTLIN("kotlin"),
    JAVA("java"),
    JAVASCRIPT("javascript"),
    TYPESCRIPT("typescript"),
    PYTHON("python"),
    JSON("json"),
    XML("html"),
    HTML("html"),
    CSS("css"),
    SHELL("shell"),
    MARKDOWN("markdown"),
    YAML("yaml"),
    PLAIN("plain"),
    ;

    /**
     * The name drawn in the preview subtitle and on a code block.
     *
     * Resolved from `Mizar-Core` once, lazily, so a draw or scroll frame never
     * enters FFI just to label the language.
     */
    val displayName: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        withCore { core -> core.codeSyntaxLanguageDisplayName(wire) }
    }

    companion object {
        private fun fromWire(wire: String?): CodeSyntaxLanguage = when (wire) {
            "kotlin" -> KOTLIN
            "java" -> JAVA
            "javascript" -> JAVASCRIPT
            "typescript" -> TYPESCRIPT
            "python" -> PYTHON
            "json" -> JSON
            "html" -> HTML
            "css" -> CSS
            "shell" -> SHELL
            "markdown" -> MARKDOWN
            "yaml" -> YAML
            else -> PLAIN
        }

        /** The language of a file name or path, including extension-less dotfiles. */
        fun fromFileName(fileName: String): CodeSyntaxLanguage {
            val wire = withCore { core ->
                core.codeSyntaxLanguageDetectFileName(fileName)
            }
            if (wire == "html" && !fileName.lowercase().endsWith(".html") && !fileName.lowercase().endsWith(".htm")) {
                return XML
            }
            return fromWire(wire)
        }

        /** The language of a Markdown fence info string (`kotlin`, `ts`, `py{1,3}`). */
        fun fromHint(languageHint: String?): CodeSyntaxLanguage {
            val wire = withCore { core ->
                core.codeSyntaxLanguageDetectHint(languageHint)
            }
            return fromWire(wire)
        }
    }
}

/** What a coloured span means; the preview draws each kind from the theme. */
enum class CodeTokenKind {
    KEYWORD,
    TYPE,
    STRING,
    COMMENT,
    NUMBER,
    FUNCTION,
    PROPERTY,
    ATTRIBUTE,
    TAG,
    HEADING,
}

/** One coloured range in UTF-16 code units. Spans are ordered and never overlap. */
data class CodeTokenSpan(
    val kind: CodeTokenKind,
    val start: Int,
    val end: Int,
)

/**
 * One source line with line-local token spans.
 *
 * [number] starts at 1; [tokens] are offsets into [text], so a line can be drawn
 * with a fixed gutter without the gutter ever entering the text's coordinate
 * space or a selection.
 */
data class CodeLine(
    val number: Int,
    val text: String,
    val tokens: List<CodeTokenSpan>,
)

object SourceSyntaxHighlighter {
    /** The most UTF-8 bytes of a file that are coloured. */
    const val DEFAULT_BYTE_LIMIT: Int = 262_144

    /** Colour the whole source as [language], stopping at the byte budget. */
    fun tokenize(
        source: String,
        language: CodeSyntaxLanguage,
        byteLimit: Int = DEFAULT_BYTE_LIMIT,
    ): List<CodeTokenSpan> {
        if (language == CodeSyntaxLanguage.PLAIN || source.isEmpty() || byteLimit <= 0) return emptyList()
        val json = withCore { core ->
            core.codeHighlightTokenizeJson(source, language.wire, byteLimit.toULong())
        }
        val rows = parseCoreArray(json) ?: return emptyList()
        return rows.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val location = obj.coreInt("location")?.toInt() ?: return@mapNotNull null
            val length = obj.coreInt("length")?.toInt() ?: return@mapNotNull null
            val kind = when (obj.coreString("kind")) {
                "keyword" -> CodeTokenKind.KEYWORD
                "type" -> CodeTokenKind.TYPE
                "string" -> CodeTokenKind.STRING
                "comment" -> CodeTokenKind.COMMENT
                "number" -> CodeTokenKind.NUMBER
                "attribute" -> CodeTokenKind.ATTRIBUTE
                "function" -> CodeTokenKind.FUNCTION
                "property" -> CodeTokenKind.PROPERTY
                "tag" -> CodeTokenKind.TAG
                "heading" -> CodeTokenKind.HEADING
                "diffAddition", "diffDeletion", "diffHunk" -> CodeTokenKind.ATTRIBUTE
                else -> return@mapNotNull null
            }
            CodeTokenSpan(kind = kind, start = location, end = location + length)
        }
    }

    /** Colour the whole source, choosing the language from [fileName]. */
    fun tokenize(
        source: String,
        fileName: String,
        byteLimit: Int = DEFAULT_BYTE_LIMIT,
    ): List<CodeTokenSpan> = tokenize(source, CodeSyntaxLanguage.fromFileName(fileName), byteLimit)

    /**
     * Split [source] into numbered lines and colour each line's slice.
     *
     * An empty source has no lines; a trailing newline does not invent an empty
     * last line. A multi-line comment or string is split across the lines it
     * covers, so a line's spans always lie inside that line.
     */
    fun lines(
        source: String,
        language: CodeSyntaxLanguage,
        byteLimit: Int = DEFAULT_BYTE_LIMIT,
    ): List<CodeLine> {
        if (source.isEmpty()) return emptyList()
        val tokens = tokenize(source, language, byteLimit)
        val result = ArrayList<CodeLine>()
        var tokenCursor = 0
        var lineStart = 0
        var lineNumber = 1
        val length = source.length
        while (lineStart < length) {
            var newline = source.indexOf('\n', lineStart)
            val hasNewline = newline >= 0
            if (!hasNewline) newline = length
            var textEnd = newline
            if (textEnd > lineStart && source[textEnd - 1] == '\r') textEnd -= 1
            val text = source.substring(lineStart, textEnd)

            while (tokenCursor < tokens.size && tokens[tokenCursor].end <= lineStart) tokenCursor++
            val lineTokens = ArrayList<CodeTokenSpan>()
            var index = tokenCursor
            while (index < tokens.size && tokens[index].start < textEnd) {
                val token = tokens[index]
                val start = maxOf(token.start, lineStart)
                val end = minOf(token.end, textEnd)
                if (end > start) {
                    lineTokens.add(CodeTokenSpan(token.kind, start - lineStart, end - lineStart))
                }
                index++
            }
            result.add(CodeLine(lineNumber, text, lineTokens))
            if (!hasNewline) break
            lineStart = newline + 1
            lineNumber++
        }
        return result
    }

    /** Split [source] into numbered lines, choosing the language from [fileName]. */
    fun lines(
        source: String,
        fileName: String,
        byteLimit: Int = DEFAULT_BYTE_LIMIT,
    ): List<CodeLine> = lines(source, CodeSyntaxLanguage.fromFileName(fileName), byteLimit)
}
