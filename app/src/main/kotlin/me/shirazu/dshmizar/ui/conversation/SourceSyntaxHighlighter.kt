package me.shirazu.dshmizar.ui.conversation

/**
 * A single-pass, dependency-free source highlighter for the file preview page,
 * Markdown code blocks and the code surface.
 *
 * Ported in spirit from iOS `MizarKit/CodeSyntaxHighlighter.swift`: one
 * left-to-right walk over the text, no regular expressions, and a byte budget so
 * a large log stops being coloured past the readable prefix instead of stalling
 * the sheet. Offsets are Kotlin string indices (UTF-16 code units), the same unit
 * Compose's `AnnotatedString` uses, so a span can never drift over CJK or emoji.
 */

/** A language the preview highlighter knows. */
enum class CodeSyntaxLanguage(val displayName: String) {
    KOTLIN("Kotlin"),
    JAVA("Java"),
    JAVASCRIPT("JavaScript"),
    TYPESCRIPT("TypeScript"),
    PYTHON("Python"),
    JSON("JSON"),
    XML("XML"),
    HTML("HTML"),
    CSS("CSS"),
    SHELL("Shell"),
    MARKDOWN("Markdown"),
    YAML("YAML"),
    PLAIN("Plain Text"),
    ;

    companion object {
        /** The language of a file name or path, including extension-less dotfiles. */
        fun fromFileName(fileName: String): CodeSyntaxLanguage {
            val base = fileName.substringAfterLast('/').substringAfterLast('\\')
            val lower = base.lowercase()
            when (lower) {
                "dockerfile", "containerfile" -> return PLAIN
                "makefile", "gnumakefile" -> return PLAIN
                ".zshrc", ".bashrc", ".bash_profile", ".zprofile", ".profile", ".zlogin" -> return SHELL
                ".gitignore", ".gitattributes", ".gitmodules" -> return PLAIN
            }
            val extension = lower.substringAfterLast('.', "")
            return when (extension) {
                "kt", "kts" -> KOTLIN
                "java" -> JAVA
                "js", "jsx", "mjs", "cjs" -> JAVASCRIPT
                "ts", "tsx", "mts", "cts" -> TYPESCRIPT
                "py", "pyi" -> PYTHON
                "json", "jsonc" -> JSON
                "xml", "svg", "plist" -> XML
                "html", "htm" -> HTML
                "css", "scss", "less" -> CSS
                "sh", "bash", "zsh", "fish", "ksh" -> SHELL
                "md", "markdown" -> MARKDOWN
                "yml", "yaml" -> YAML
                else -> PLAIN
            }
        }

        /** The language of a Markdown fence info string (`kotlin`, `ts`, `py{1,3}`). */
        fun fromHint(languageHint: String?): CodeSyntaxLanguage {
            val raw = languageHint?.trim().orEmpty()
            if (raw.isEmpty()) return PLAIN
            val head = raw.split(' ', '\t', ',').firstOrNull().orEmpty()
            val key = head.substringBefore('{').trim().trim(':', ';').lowercase()
            return when (key) {
                "kt", "kts", "kotlin" -> KOTLIN
                "java" -> JAVA
                "js", "jsx", "javascript", "mjs", "cjs", "node" -> JAVASCRIPT
                "ts", "tsx", "typescript", "mts", "cts" -> TYPESCRIPT
                "py", "pyi", "python" -> PYTHON
                "json", "jsonc" -> JSON
                "xml", "svg", "plist" -> XML
                "html", "htm", "xhtml" -> HTML
                "css", "scss", "less" -> CSS
                "sh", "bash", "zsh", "shell", "shellscript" -> SHELL
                "md", "markdown" -> MARKDOWN
                "yml", "yaml" -> YAML
                else -> PLAIN
            }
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

    private data class TokenKey(
        val source: String,
        val language: CodeSyntaxLanguage,
        val byteLimit: Int,
    )

    private data class LinesKey(
        val source: String,
        val language: CodeSyntaxLanguage,
        val byteLimit: Int,
    )

    private val tokenCache = object : LinkedHashMap<TokenKey, List<CodeTokenSpan>>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<TokenKey, List<CodeTokenSpan>>?,
        ): Boolean = size > MAX_CACHE_ENTRIES
    }

    private val linesCache = object : LinkedHashMap<LinesKey, List<CodeLine>>(32, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<LinesKey, List<CodeLine>>?,
        ): Boolean = size > MAX_CACHE_ENTRIES
    }

    private const val MAX_CACHE_ENTRIES = 64

    /** Colour the whole source as [language], stopping at the byte budget. */
    fun tokenize(
        source: String,
        language: CodeSyntaxLanguage,
        byteLimit: Int = DEFAULT_BYTE_LIMIT,
    ): List<CodeTokenSpan> {
        if (language == CodeSyntaxLanguage.PLAIN || source.isEmpty() || byteLimit <= 0) return emptyList()
        val key = TokenKey(source, language, byteLimit)
        synchronized(tokenCache) { tokenCache[key]?.let { return it } }
        val limit = prefixEnd(source, byteLimit)
        if (limit <= 0) return emptyList()
        val lexer = Lexer(source, language, limit)
        lexer.run()
        val tokens = lexer.tokens
        synchronized(tokenCache) { tokenCache[key] = tokens }
        return tokens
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
        val key = LinesKey(source, language, byteLimit)
        synchronized(linesCache) { linesCache[key]?.let { return it } }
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
        synchronized(linesCache) { linesCache[key] = result }
        return result
    }

    /** Split [source] into numbered lines, choosing the language from [fileName]. */
    fun lines(
        source: String,
        fileName: String,
        byteLimit: Int = DEFAULT_BYTE_LIMIT,
    ): List<CodeLine> = lines(source, CodeSyntaxLanguage.fromFileName(fileName), byteLimit)

    private fun prefixEnd(source: String, byteLimit: Int): Int {
        var bytes = 0
        var index = 0
        var lastNewlineEnd = -1
        while (index < source.length) {
            val codePoint = source.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            val size = when {
                codePoint <= 0x7F -> 1
                codePoint <= 0x7FF -> 2
                codePoint <= 0xFFFF -> 3
                else -> 4
            }
            if (bytes + size > byteLimit) break
            bytes += size
            index += charCount
            if (codePoint == '\n'.code) lastNewlineEnd = index
        }
        if (index >= source.length) return source.length
        return if (lastNewlineEnd > 0) lastNewlineEnd else index
    }
}

private class Lexer(
    private val source: String,
    private val language: CodeSyntaxLanguage,
    private val limit: Int,
) {
    var pos: Int = 0
    val tokens: MutableList<CodeTokenSpan> = ArrayList()

    fun run() {
        when (language) {
            CodeSyntaxLanguage.KOTLIN, CodeSyntaxLanguage.JAVA -> scanCFamily()
            CodeSyntaxLanguage.JAVASCRIPT, CodeSyntaxLanguage.TYPESCRIPT -> scanScript()
            CodeSyntaxLanguage.PYTHON -> scanPython()
            CodeSyntaxLanguage.JSON -> scanJson()
            CodeSyntaxLanguage.XML, CodeSyntaxLanguage.HTML -> scanMarkup()
            CodeSyntaxLanguage.CSS -> scanCss()
            CodeSyntaxLanguage.SHELL -> scanShell()
            CodeSyntaxLanguage.MARKDOWN -> scanMarkdown()
            CodeSyntaxLanguage.YAML -> scanYaml()
            CodeSyntaxLanguage.PLAIN -> Unit
        }
    }

    // ── Shared primitives ────────────────────────────────────────────────

    private fun at(index: Int): Char = if (index in 0 until limit) source[index] else '\u0000'

    private fun startsWith(prefix: String, at: Int = pos): Boolean {
        if (at < 0 || at + prefix.length > limit) return false
        for (i in prefix.indices) if (source[at + i] != prefix[i]) return false
        return true
    }

    private fun emit(kind: CodeTokenKind, start: Int, end: Int) {
        if (end <= start || start < 0 || end > limit) return
        tokens.add(CodeTokenSpan(kind, start, end))
    }

    private fun isDigit(c: Char): Boolean = c in '0'..'9'
    private fun isHex(c: Char): Boolean = isDigit(c) || c in 'a'..'f' || c in 'A'..'F'
    private fun isIdentStart(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c == '_' || c.code >= 128

    private fun isIdentCont(c: Char): Boolean = isIdentStart(c) || isDigit(c)
    private fun isSpace(c: Char): Boolean = c == ' ' || c == '\t' || c == '\u000B' || c == '\u000C'

    private fun scanIdent() {
        while (isIdentCont(at(pos))) pos++
    }

    private fun scanLineComment() {
        val start = pos
        while (pos < limit && at(pos) != '\n' && at(pos) != '\r') pos++
        emit(CodeTokenKind.COMMENT, start, pos)
    }

    private fun scanBlockComment(nested: Boolean) {
        val start = pos
        pos += 2
        var depth = 1
        while (pos < limit && depth > 0) {
            if (nested && at(pos) == '/' && at(pos + 1) == '*') {
                depth++
                pos += 2
                continue
            }
            if (at(pos) == '*' && at(pos + 1) == '/') {
                depth--
                pos += 2
                continue
            }
            pos++
        }
        emit(CodeTokenKind.COMMENT, start, pos)
    }

    private fun scanQuoted(
        quote: Char,
        escapes: Boolean,
        triple: Boolean,
        multiline: Boolean,
        start: Int = pos,
    ) {
        pos += if (triple) 3 else 1
        while (pos < limit) {
            val c = at(pos)
            if (escapes && c == '\\') {
                pos = minOf(pos + 2, limit)
                continue
            }
            if (triple) {
                if (c == quote && at(pos + 1) == quote && at(pos + 2) == quote) {
                    pos += 3
                    emit(CodeTokenKind.STRING, start, pos)
                    return
                }
            } else if (c == quote) {
                pos++
                emit(CodeTokenKind.STRING, start, pos)
                return
            }
            if (!multiline && (c == '\n' || c == '\r')) break
            pos++
        }
        emit(CodeTokenKind.STRING, start, pos)
    }

    private fun scanNumber(allowCssUnit: Boolean = false) {
        val start = pos
        if (at(pos) == '0') {
            val mark = at(pos + 1)
            val base = when (mark) {
                'x', 'X' -> 16
                'b', 'B' -> 2
                'o', 'O' -> 8
                else -> 0
            }
            if (base != 0) {
                pos += 2
                val digitsStart = pos
                while (true) {
                    val c = at(pos)
                    val ok = when (base) {
                        16 -> isHex(c)
                        2 -> c == '0' || c == '1'
                        else -> c in '0'..'7'
                    }
                    if (ok) {
                        pos++
                    } else if (c == '_' && isDigit(at(pos + 1))) {
                        pos++
                    } else {
                        break
                    }
                }
                if (pos == digitsStart) pos = start + 1
                emit(CodeTokenKind.NUMBER, start, pos)
                return
            }
        }
        var sawDigit = false
        if (at(pos) == '.') {
            sawDigit = true
            pos++
        }
        while (isDigit(at(pos)) || (at(pos) == '_' && isDigit(at(pos + 1)))) {
            sawDigit = true
            pos++
        }
        if (at(pos) == '.' && isDigit(at(pos + 1))) {
            pos++
            while (isDigit(at(pos)) || (at(pos) == '_' && isDigit(at(pos + 1)))) {
                sawDigit = true
                pos++
            }
        }
        if (at(pos) == 'e' || at(pos) == 'E') {
            var cursor = pos + 1
            if (at(cursor) == '+' || at(cursor) == '-') cursor++
            if (isDigit(at(cursor))) {
                pos = cursor
                while (isDigit(at(pos)) || (at(pos) == '_' && isDigit(at(pos + 1)))) pos++
                sawDigit = true
            }
        }
        if (!sawDigit) {
            pos++
            return
        }
        if (allowCssUnit) {
            if (at(pos) == '%') {
                pos++
            } else if (isIdentStart(at(pos))) {
                val unitStart = pos
                while (isIdentCont(at(pos))) pos++
                if (pos - unitStart > 6) pos = unitStart
            }
        } else {
            // Numeric suffixes: 1L, 2.0f, 3u, 4UL, 5d.
            while (at(pos) in "fFdDlLuU") pos++
        }
        emit(CodeTokenKind.NUMBER, start, pos)
    }

    private fun looksLikeType(word: String): Boolean {
        if (word.isEmpty()) return false
        val first = word[0]
        if (!first.isUpperCase()) return false
        if (word.any { it.isLowerCase() }) return true
        return word.length in 2..5 && word.all { it.isUpperCase() || isDigit(it) || it == '_' }
    }

    private fun classifyIdent(
        keywords: Set<String>,
        types: Set<String>,
        caseInsensitive: Boolean = false,
    ) {
        val start = pos
        scanIdent()
        val raw = source.substring(start, pos)
        val word = if (caseInsensitive) raw.lowercase() else raw
        when {
            keywords.contains(word) -> emit(CodeTokenKind.KEYWORD, start, pos)
            at(pos) == '(' -> emit(CodeTokenKind.FUNCTION, start, pos)
            types.contains(word) || looksLikeType(raw) -> emit(CodeTokenKind.TYPE, start, pos)
        }
    }

    // ── Kotlin / Java ────────────────────────────────────────────────────

    private fun scanCFamily() {
        val kotlin = language == CodeSyntaxLanguage.KOTLIN
        val keywords = if (kotlin) KOTLIN_KEYWORDS else JAVA_KEYWORDS
        val types = if (kotlin) KOTLIN_TYPES else JAVA_TYPES
        while (pos < limit) {
            val c = at(pos)
            when {
                c == '/' && at(pos + 1) == '/' -> scanLineComment()
                c == '/' && at(pos + 1) == '*' -> scanBlockComment(nested = kotlin)
                c == '"' && startsWith("\"\"\"") ->
                    scanQuoted('"', escapes = true, triple = true, multiline = true)
                c == '"' -> scanQuoted('"', escapes = true, triple = false, multiline = false)
                c == '\'' -> scanQuoted('\'', escapes = true, triple = false, multiline = false)
                c == '`' && kotlin -> {
                    val start = pos
                    pos++
                    while (pos < limit && at(pos) != '`' && at(pos) != '\n') pos++
                    if (at(pos) == '`') pos++
                    emit(CodeTokenKind.PROPERTY, start, pos)
                }
                c == '@' && isIdentStart(at(pos + 1)) -> {
                    val start = pos
                    pos++
                    scanIdent()
                    emit(CodeTokenKind.ATTRIBUTE, start, pos)
                }
                isDigit(c) || (c == '.' && isDigit(at(pos + 1))) -> scanNumber()
                isIdentStart(c) -> classifyIdent(keywords, types)
                else -> pos++
            }
        }
    }

    // ── JavaScript / TypeScript ──────────────────────────────────────────

    private fun scanScript() {
        val typescript = language == CodeSyntaxLanguage.TYPESCRIPT
        val keywords = if (typescript) TS_KEYWORDS else JS_KEYWORDS
        val types = SCRIPT_TYPES
        while (pos < limit) {
            val c = at(pos)
            when {
                c == '/' && at(pos + 1) == '/' -> scanLineComment()
                c == '/' && at(pos + 1) == '*' -> scanBlockComment(nested = false)
                c == '"' -> scanQuoted('"', escapes = true, triple = false, multiline = false)
                c == '\'' -> scanQuoted('\'', escapes = true, triple = false, multiline = false)
                c == '`' -> scanQuoted('`', escapes = true, triple = false, multiline = true)
                c == '@' && isIdentStart(at(pos + 1)) -> {
                    val start = pos
                    pos++
                    scanIdent()
                    emit(CodeTokenKind.ATTRIBUTE, start, pos)
                }
                isDigit(c) || (c == '.' && isDigit(at(pos + 1))) -> scanNumber()
                isIdentStart(c) -> classifyIdent(keywords, types)
                else -> pos++
            }
        }
    }

    // ── Python ───────────────────────────────────────────────────────────

    private fun scanPython() {
        while (pos < limit) {
            val c = at(pos)
            when {
                c == '#' -> scanLineComment()
                isPythonStringStart() -> {
                    val start = pos
                    var raw = false
                    while (pos < limit && at(pos) in "rRbBuUfF") {
                        if (at(pos) == 'r' || at(pos) == 'R') raw = true
                        pos++
                    }
                    val quote = at(pos)
                    val triple = at(pos + 1) == quote && at(pos + 2) == quote
                    scanQuoted(quote, escapes = !raw, triple = triple, multiline = triple, start = start)
                }
                c == '"' || c == '\'' -> {
                    val triple = at(pos + 1) == c && at(pos + 2) == c
                    scanQuoted(c, escapes = true, triple = triple, multiline = triple)
                }
                c == '@' && isIdentStart(at(pos + 1)) -> {
                    val start = pos
                    pos++
                    scanIdent()
                    while (at(pos) == '.' && isIdentStart(at(pos + 1))) {
                        pos++
                        scanIdent()
                    }
                    emit(CodeTokenKind.ATTRIBUTE, start, pos)
                }
                isDigit(c) || (c == '.' && isDigit(at(pos + 1))) -> scanNumber()
                isIdentStart(c) -> classifyIdent(PYTHON_KEYWORDS, PYTHON_TYPES)
                else -> pos++
            }
        }
    }

    private fun isPythonStringStart(): Boolean {
        val c = at(pos)
        if (c !in "rRbBuUfF") return false
        if (pos > 0 && isIdentCont(at(pos - 1))) return false
        var cursor = pos
        while (cursor < limit && at(cursor) in "rRbBuUfF") cursor++
        return at(cursor) == '"' || at(cursor) == '\''
    }

    // ── JSON ─────────────────────────────────────────────────────────────

    private fun scanJson() {
        while (pos < limit) {
            val c = at(pos)
            when {
                c == '/' && at(pos + 1) == '/' -> scanLineComment()
                c == '/' && at(pos + 1) == '*' -> scanBlockComment(nested = false)
                c == '"' -> {
                    val start = pos
                    scanQuoted('"', escapes = true, triple = false, multiline = false)
                    val end = pos
                    var cursor = end
                    while (isSpace(at(cursor)) || at(cursor) == '\n' || at(cursor) == '\r') cursor++
                    if (at(cursor) == ':') {
                        // Reclassify the string token we just emitted as a property key.
                        tokens.removeAt(tokens.size - 1)
                        emit(CodeTokenKind.PROPERTY, start, end)
                    }
                }
                c == '-' || isDigit(c) -> {
                    val start = pos
                    if (c == '-') pos++
                    if (isDigit(at(pos))) scanNumber() else pos = start + 1
                }
                isIdentStart(c) -> classifyIdent(JSON_KEYWORDS, emptySet())
                else -> pos++
            }
        }
    }

    // ── XML / HTML ───────────────────────────────────────────────────────

    private fun scanMarkup() {
        while (pos < limit) {
            val c = at(pos)
            if (c != '<') {
                pos++
                continue
            }
            when {
                startsWith("<!--") -> {
                    val start = pos
                    val close = source.indexOf("-->", pos + 4)
                    pos = if (close < 0 || close + 3 > limit) limit else close + 3
                    emit(CodeTokenKind.COMMENT, start, pos)
                }
                startsWith("<![CDATA[") -> {
                    val start = pos
                    val close = source.indexOf("]]>", pos + 9)
                    pos = if (close < 0 || close + 3 > limit) limit else close + 3
                    emit(CodeTokenKind.STRING, start, pos)
                }
                startsWith("<!") || startsWith("<?") -> {
                    val start = pos
                    while (pos < limit && at(pos) != '>') pos++
                    if (at(pos) == '>') pos++
                    emit(CodeTokenKind.KEYWORD, start, pos)
                }
                else -> {
                    pos++
                    if (at(pos) == '/') pos++
                    if (isTagNameChar(at(pos))) {
                        val nameStart = pos
                        while (isTagNameChar(at(pos))) pos++
                        emit(CodeTokenKind.TAG, nameStart, pos)
                    }
                    while (pos < limit && at(pos) != '>') {
                        val ch = at(pos)
                        when {
                            ch == '"' || ch == '\'' ->
                                scanQuoted(ch, escapes = false, triple = false, multiline = true)
                            isIdentChar(ch) -> {
                                val attrStart = pos
                                while (isIdentChar(at(pos))) pos++
                                emit(CodeTokenKind.ATTRIBUTE, attrStart, pos)
                            }
                            else -> pos++
                        }
                    }
                    if (at(pos) == '>') pos++
                }
            }
        }
    }

    private fun isTagNameChar(c: Char): Boolean =
        isIdentCont(c) || c == ':' || c == '-' || c == '.'

    private fun isIdentChar(c: Char): Boolean =
        isIdentCont(c) || c == '-' || c == ':' || c == '.'

    // ── CSS ──────────────────────────────────────────────────────────────

    private fun scanCss() {
        var depth = 0
        var expectingProperty = false
        while (pos < limit) {
            val c = at(pos)
            when {
                c == '/' && at(pos + 1) == '*' -> scanBlockComment(nested = false)
                c == '/' && at(pos + 1) == '/' -> scanLineComment()
                c == '"' || c == '\'' -> {
                    val quote = c
                    scanQuoted(quote, escapes = true, triple = false, multiline = false)
                }
                c == '@' && isIdentStart(at(pos + 1)) -> {
                    val start = pos
                    pos++
                    scanCssIdent()
                    emit(CodeTokenKind.KEYWORD, start, pos)
                }
                c == '#' -> {
                    val hexLength = cssHexRun(pos + 1)
                    if (depth > 0 && !expectingProperty && hexLength in setOf(3, 4, 6, 8)) {
                        val start = pos
                        pos += 1 + hexLength
                        emit(CodeTokenKind.NUMBER, start, pos)
                    } else {
                        val start = pos
                        pos++
                        scanCssIdent()
                        emit(CodeTokenKind.TAG, start, pos)
                    }
                }
                c == '{' -> {
                    depth++
                    expectingProperty = true
                    pos++
                }
                c == '}' -> {
                    depth = (depth - 1).coerceAtLeast(0)
                    expectingProperty = false
                    pos++
                }
                c == ';' -> {
                    expectingProperty = depth > 0
                    pos++
                }
                c == ':' && depth > 0 && expectingProperty -> {
                    expectingProperty = false
                    pos++
                }
                isDigit(c) || (c == '.' && isDigit(at(pos + 1))) ||
                    (c == '-' && isDigit(at(pos + 1))) -> scanNumber(allowCssUnit = true)
                isIdentStart(c) || c == '.' || c == '*' -> {
                    val start = pos
                    if (c == '.' || c == '*') pos++
                    scanCssIdent()
                    val word = source.substring(start, pos)
                    when {
                        colonIntroducesValue() -> emit(CodeTokenKind.PROPERTY, start, pos)
                        depth == 0 || expectingProperty -> emit(CodeTokenKind.TAG, start, pos)
                        word.lowercase() in CSS_VALUE_WORDS -> emit(CodeTokenKind.KEYWORD, start, pos)
                    }
                }
                else -> pos++
            }
        }
    }

    private fun scanCssIdent() {
        while (pos < limit) {
            val c = at(pos)
            if (isIdentCont(c) || c == '-') pos++ else break
        }
    }

    private fun cssHexRun(from: Int): Int {
        var cursor = from
        while (isHex(at(cursor))) cursor++
        if (cursor == from) return -1
        val next = at(cursor)
        if (isIdentCont(next) || next == '-') return -1
        return cursor - from
    }

    private fun colonIntroducesValue(): Boolean {
        var cursor = pos
        var seenColon = false
        var looked = 0
        while (cursor < limit && looked < 160) {
            looked++
            val c = at(cursor)
            if (isSpace(c) || c == '\n' || c == '\r') {
                cursor++
                continue
            }
            if (!seenColon) {
                if (c != ':') return false
                seenColon = true
                cursor++
                continue
            }
            if (c == '{') return false
            if (c == ';' || c == '}' || c == ')') return true
            cursor++
        }
        return seenColon
    }

    // ── Shell ────────────────────────────────────────────────────────────

    private fun scanShell() {
        while (pos < limit) {
            val c = at(pos)
            when {
                c == '#' -> scanLineComment()
                c == '\'' -> scanQuoted('\'', escapes = false, triple = false, multiline = true)
                c == '"' -> scanQuoted('"', escapes = true, triple = false, multiline = true)
                c == '`' -> scanQuoted('`', escapes = true, triple = false, multiline = true)
                c == '$' -> scanDollar()
                isDigit(c) -> scanNumber()
                isIdentStart(c) -> classifyIdent(SHELL_KEYWORDS, emptySet())
                else -> pos++
            }
        }
    }

    private fun scanDollar() {
        val start = pos
        pos++
        when {
            at(pos) == '{' -> {
                pos++
                while (pos < limit && at(pos) != '}' && at(pos) != '\n') pos++
                if (at(pos) == '}') pos++
                emit(CodeTokenKind.PROPERTY, start, pos)
            }
            at(pos) == '(' -> {
                var depth = 1
                pos++
                while (pos < limit && depth > 0 && at(pos) != '\n') {
                    if (at(pos) == '(') depth++ else if (at(pos) == ')') depth--
                    pos++
                }
                emit(CodeTokenKind.PROPERTY, start, pos)
            }
            isIdentStart(at(pos)) -> {
                scanIdent()
                emit(CodeTokenKind.PROPERTY, start, pos)
            }
            at(pos) in "#@?$!*-" || isDigit(at(pos)) -> {
                pos++
                emit(CodeTokenKind.PROPERTY, start, pos)
            }
            else -> Unit
        }
    }

    // ── Markdown ─────────────────────────────────────────────────────────

    private fun scanMarkdown() {
        var lineStart = 0
        var inFence = false
        while (lineStart < limit) {
            var lineEnd = lineStart
            while (lineEnd < limit && source[lineEnd] != '\n' && source[lineEnd] != '\r') lineEnd++
            var indent = lineStart
            while (indent < lineEnd && isSpace(source[indent])) indent++
            val line = source.substring(indent, lineEnd)
            when {
                line.startsWith("```") || line.startsWith("~~~") -> {
                    emit(CodeTokenKind.ATTRIBUTE, indent, lineEnd)
                    inFence = !inFence
                }
                inFence -> Unit
                line.startsWith("#") -> emit(CodeTokenKind.HEADING, indent, lineEnd)
                else -> scanMarkdownInline(indent, lineEnd)
            }
            lineStart = lineEnd
            while (lineStart < limit && (source[lineStart] == '\n' || source[lineStart] == '\r')) lineStart++
        }
    }

    private fun scanMarkdownInline(start: Int, end: Int) {
        var i = start
        while (i < end) {
            val c = source[i]
            when {
                c == '`' -> {
                    var j = i + 1
                    while (j < end && source[j] != '`') j++
                    val close = if (j < end) j + 1 else end
                    emit(CodeTokenKind.STRING, i, close)
                    i = close
                }
                c == '<' && i + 3 < end && source.startsWith("<!--", i) -> {
                    val close = source.indexOf("-->", i + 4)
                    val tokenEnd = if (close < 0 || close + 3 > end) end else close + 3
                    emit(CodeTokenKind.COMMENT, i, tokenEnd)
                    i = tokenEnd
                }
                c == '[' -> {
                    var j = i + 1
                    while (j < end && source[j] != ']') j++
                    if (j + 1 < end && source[j] == ']' && source[j + 1] == '(') {
                        var k = j + 2
                        while (k < end && source[k] != ')') k++
                        emit(CodeTokenKind.PROPERTY, j + 2, k)
                        i = if (k < end) k + 1 else end
                    } else {
                        i++
                    }
                }
                else -> i++
            }
        }
    }

    // ── YAML ─────────────────────────────────────────────────────────────

    private fun scanYaml() {
        var lineStart = 0
        while (lineStart < limit) {
            var lineEnd = lineStart
            while (lineEnd < limit && source[lineEnd] != '\n' && source[lineEnd] != '\r') lineEnd++
            scanYamlLine(lineStart, lineEnd)
            lineStart = lineEnd
            while (lineStart < limit && (source[lineStart] == '\n' || source[lineStart] == '\r')) lineStart++
        }
    }

    private fun scanYamlLine(start: Int, end: Int) {
        var i = start
        while (i < end && isSpace(source[i])) i++
        if (i >= end) return
        if (source[i] == '#') {
            emit(CodeTokenKind.COMMENT, i, end)
            return
        }
        if (source.startsWith("---", i) || source.startsWith("...", i)) {
            emit(CodeTokenKind.ATTRIBUTE, i, end)
            return
        }
        if (source[i] == '-' && (i + 1 >= end || isSpace(source[i + 1]))) {
            i++
            while (i < end && isSpace(source[i])) i++
        }
        var colon = -1
        var cursor = i
        var quote: Char? = null
        while (cursor < end) {
            val c = source[cursor]
            if (quote != null) {
                if (c == quote) quote = null
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == ':' && (cursor + 1 >= end || isSpace(source[cursor + 1]))) {
                colon = cursor
                break
            } else if (c == '#') {
                break
            }
            cursor++
        }
        if (colon > i) {
            var keyEnd = colon
            while (keyEnd > i && isSpace(source[keyEnd - 1])) keyEnd--
            emit(CodeTokenKind.PROPERTY, i, keyEnd)
            scanYamlInline(colon + 1, end)
        } else {
            scanYamlInline(i, end)
        }
    }

    private fun scanYamlInline(start: Int, end: Int) {
        var i = start
        while (i < end) {
            val c = source[i]
            when {
                c == '#' -> {
                    emit(CodeTokenKind.COMMENT, i, end)
                    return
                }
                c == '"' || c == '\'' -> {
                    val quote = c
                    val tokenStart = i
                    i++
                    while (i < end) {
                        if (quote == '"' && source[i] == '\\') {
                            i = minOf(i + 2, end)
                            continue
                        }
                        if (source[i] == quote) {
                            i++
                            break
                        }
                        i++
                    }
                    emit(CodeTokenKind.STRING, tokenStart, i)
                }
                isDigit(c) || (c == '-' && i + 1 < end && isDigit(source[i + 1])) -> {
                    val tokenStart = i
                    if (c == '-') i++
                    while (i < end && (isDigit(source[i]) || source[i] == '.' || source[i] == '_')) i++
                    emit(CodeTokenKind.NUMBER, tokenStart, i)
                }
                c == '&' || c == '*' -> {
                    val tokenStart = i
                    i++
                    while (i < end && isIdentCont(source[i])) i++
                    emit(CodeTokenKind.ATTRIBUTE, tokenStart, i)
                }
                isIdentStart(c) -> {
                    val tokenStart = i
                    while (i < end && isIdentCont(source[i])) i++
                    val word = source.substring(tokenStart, i)
                    if (word.lowercase() in YAML_KEYWORDS) emit(CodeTokenKind.KEYWORD, tokenStart, i)
                }
                else -> i++
            }
        }
    }

    private companion object {
        fun words(source: String): Set<String> =
            source.split(' ', '\n', '\t').filter { it.isNotEmpty() }.toSet()

        val KOTLIN_KEYWORDS = words(
            """
            as break class continue do else false for fun if in interface is null object package return
            super this throw true try typealias typeof val var when while by catch constructor delegate
            dynamic field file finally get import init param property receiver set setparam where actual
            abstract annotation companion const crossinline data enum expect external final infix inline
            inner internal lateinit noinline open operator out override private protected public reified
            sealed suspend tailrec value vararg
            """,
        )
        val KOTLIN_TYPES = words(
            "Int Long Short Byte Float Double Boolean Char String Unit Any Nothing List Map Set",
        )
        val JAVA_KEYWORDS = words(
            """
            abstract assert boolean break byte case catch char class const continue default do double
            else enum extends final finally float for goto if implements import instanceof int interface
            long native new package private protected public return short static strictfp super switch
            synchronized this throw throws transient try void volatile while true false null var yield
            record sealed permits
            """,
        )
        val JAVA_TYPES = words(
            "String Integer Boolean Object List Map Set Optional Exception Override Long Double Float Short Byte Character Void",
        )
        val JS_KEYWORDS = words(
            """
            break case catch class const continue debugger default delete do else export extends false
            finally for function if import in instanceof new null return super switch this throw true
            try typeof var void while with yield async await of from let static enum implements
            package private protected public undefined
            """,
        )
        val TS_KEYWORDS = words(
            """
            break case catch class const continue debugger default delete do else export extends false
            finally for function if import in instanceof new null return super switch this throw true
            try typeof var void while with yield async await of from as let static enum implements
            interface package private protected public type namespace declare abstract readonly override
            satisfies infer keyof is never unknown any undefined
            """,
        )
        val SCRIPT_TYPES = words(
            """
            string number boolean object symbol bigint undefined void never unknown any Date Array Promise
            Map Set Record Partial Required Pick Omit Error Int Float Double Boolean Object String
            """,
        )
        val PYTHON_KEYWORDS = words(
            """
            False None True and as assert async await break class continue def del elif else except
            finally for from global if import in is lambda nonlocal not or pass raise return try
            while with yield match case
            """,
        )
        val PYTHON_TYPES = words(
            """
            int float str bool bytes list dict set tuple object type Any Optional Union List Dict Set Tuple
            """,
        )
        val JSON_KEYWORDS = words("true false null")
        val SHELL_KEYWORDS = words(
            """
            if then fi elif else for in do done case esac function export local set unset return exit
            while until select time coproc declare typeset readonly shift source alias unalias trap
            eval exec
            """,
        )
        val YAML_KEYWORDS = words("true false yes no on off null ~")
        val CSS_VALUE_WORDS = words(
            """
            auto none inherit initial unset revert solid dashed dotted double transparent currentcolor
            important block inline flex grid absolute relative fixed sticky hidden visible bold normal
            center left right justify
            """,
        )
    }
}
