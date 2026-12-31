package me.shirazu.dshmizar.ui.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSyntaxHighlighterTest {

    private fun spans(source: String, language: CodeSyntaxLanguage): List<CodeTokenSpan> {
        val tokens = SourceSyntaxHighlighter.tokenize(source, language)
        assertValid(source, tokens)
        return tokens
    }

    private fun assertValid(source: String, tokens: List<CodeTokenSpan>) {
        var previousEnd = 0
        for (token in tokens) {
            assertTrue("span start before previous end: $token", token.start >= previousEnd)
            assertTrue("empty span: $token", token.end > token.start)
            assertTrue("span outside source: $token", token.start >= 0 && token.end <= source.length)
            previousEnd = token.end
        }
    }

    private fun pairs(source: String, language: CodeSyntaxLanguage): List<Pair<CodeTokenKind, String>> =
        spans(source, language).map { it.kind to source.substring(it.start, it.end) }

    private fun assertHas(
        source: String,
        language: CodeSyntaxLanguage,
        kind: CodeTokenKind,
        text: String,
    ) {
        val found = pairs(source, language)
        assertTrue(
            "expected $kind '$text' in $found",
            found.any { it.first == kind && it.second == text },
        )
    }

    @Test
    fun kotlinHighlightsKeywordsStringsCommentsNumbersAndTypes() {
        val source = """
            fun greet(name: String): Int {
                // say hello
                val count = 42
                val label = "hi\n"
                return name.length + count // done
            }
        """.trimIndent()
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.KEYWORD, "fun")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.FUNCTION, "greet")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.TYPE, "String")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.TYPE, "Int")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.COMMENT, "// say hello")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.KEYWORD, "val")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.NUMBER, "42")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.STRING, "\"hi\\n\"")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.KEYWORD, "return")
        assertHas(source, CodeSyntaxLanguage.KOTLIN, CodeTokenKind.COMMENT, "// done")
        assertValid(source, spans(source, CodeSyntaxLanguage.KOTLIN))
    }

    @Test
    fun javaHighlightsModifiersTypesStringsAndBlockComments() {
        val source = """
            public class Main {
                /* block */
                static String greet() { return "hi"; }
            }
        """.trimIndent()
        assertHas(source, CodeSyntaxLanguage.JAVA, CodeTokenKind.KEYWORD, "public")
        assertHas(source, CodeSyntaxLanguage.JAVA, CodeTokenKind.KEYWORD, "class")
        assertHas(source, CodeSyntaxLanguage.JAVA, CodeTokenKind.COMMENT, "/* block */")
        assertHas(source, CodeSyntaxLanguage.JAVA, CodeTokenKind.TYPE, "String")
        assertHas(source, CodeSyntaxLanguage.JAVA, CodeTokenKind.FUNCTION, "greet")
        assertHas(source, CodeSyntaxLanguage.JAVA, CodeTokenKind.STRING, "\"hi\"")
    }

    @Test
    fun javascriptAndTypescriptHighlightTheirOwnKeywordsAndStrings() {
        val js = "const n = 1; // note\nlet s = 'a';\nfunction f(x) { return `t\${x}`; }"
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.KEYWORD, "const")
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.NUMBER, "1")
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.COMMENT, "// note")
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.KEYWORD, "let")
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.STRING, "'a'")
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.FUNCTION, "f")
        assertHas(js, CodeSyntaxLanguage.JAVASCRIPT, CodeTokenKind.STRING, "`t\${x}`")

        val ts = "interface User { name: string; age: number }\nexport const u: User = null;"
        assertHas(ts, CodeSyntaxLanguage.TYPESCRIPT, CodeTokenKind.KEYWORD, "interface")
        assertHas(ts, CodeSyntaxLanguage.TYPESCRIPT, CodeTokenKind.TYPE, "User")
        assertHas(ts, CodeSyntaxLanguage.TYPESCRIPT, CodeTokenKind.TYPE, "string")
        assertHas(ts, CodeSyntaxLanguage.TYPESCRIPT, CodeTokenKind.KEYWORD, "export")
        assertHas(ts, CodeSyntaxLanguage.TYPESCRIPT, CodeTokenKind.KEYWORD, "const")
        assertHas(ts, CodeSyntaxLanguage.TYPESCRIPT, CodeTokenKind.KEYWORD, "null")
    }

    @Test
    fun pythonHandlesTripleStringsPrefixedStringsAndDecorators() {
        val source = "# comment\ndef greet(name: str) -> str:\n    msg = \"\"\"multi\nline\"\"\"\n    x = 3.14\n    return f\"{msg} {x}\"\n@decorator"
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.COMMENT, "# comment")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.KEYWORD, "def")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.FUNCTION, "greet")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.TYPE, "str")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.STRING, "\"\"\"multi\nline\"\"\"")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.NUMBER, "3.14")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.KEYWORD, "return")
        // The shared core lexer treats the prefix as an identifier and colours the
        // quoted body; Android follows its token boundaries instead of splitting them.
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.STRING, "\"{msg} {x}\"")
        assertHas(source, CodeSyntaxLanguage.PYTHON, CodeTokenKind.ATTRIBUTE, "@decorator")
    }

    @Test
    fun jsonMarksKeysAsPropertiesAndLiteralsAsKeywords() {
        val source = """{"name": "value", "count": 12, "ok": true, "none": null}"""
        assertHas(source, CodeSyntaxLanguage.JSON, CodeTokenKind.PROPERTY, "\"name\"")
        assertHas(source, CodeSyntaxLanguage.JSON, CodeTokenKind.STRING, "\"value\"")
        assertHas(source, CodeSyntaxLanguage.JSON, CodeTokenKind.PROPERTY, "\"count\"")
        assertHas(source, CodeSyntaxLanguage.JSON, CodeTokenKind.NUMBER, "12")
        assertHas(source, CodeSyntaxLanguage.JSON, CodeTokenKind.KEYWORD, "true")
        assertHas(source, CodeSyntaxLanguage.JSON, CodeTokenKind.KEYWORD, "null")
    }

    @Test
    fun xmlAndHtmlHighlightCommentsTagsAttributesAndStrings() {
        val xml = "<!-- note -->\n<item id=\"a\">42</item>"
        assertHas(xml, CodeSyntaxLanguage.XML, CodeTokenKind.COMMENT, "<!-- note -->")
        assertHas(xml, CodeSyntaxLanguage.XML, CodeTokenKind.TAG, "item")
        // The shared core calls markup attribute names properties; keep its kind.
        assertHas(xml, CodeSyntaxLanguage.XML, CodeTokenKind.PROPERTY, "id")
        assertHas(xml, CodeSyntaxLanguage.XML, CodeTokenKind.STRING, "\"a\"")

        val html = "<!DOCTYPE html>\n<div class='x'>hi</div>"
        assertHas(html, CodeSyntaxLanguage.HTML, CodeTokenKind.KEYWORD, "<!DOCTYPE html>")
        assertHas(html, CodeSyntaxLanguage.HTML, CodeTokenKind.TAG, "div")
        assertHas(html, CodeSyntaxLanguage.HTML, CodeTokenKind.PROPERTY, "class")
        assertHas(html, CodeSyntaxLanguage.HTML, CodeTokenKind.STRING, "'x'")
    }

    @Test
    fun cssHighlightsCommentsSelectorsPropertiesColorsAndNumbers() {
        val source = "/* theme */\n.card:hover { color: #fff; display: flex; margin: 12px; }"
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.COMMENT, "/* theme */")
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.TAG, ".card")
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.PROPERTY, "color")
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.NUMBER, "#fff")
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.PROPERTY, "display")
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.KEYWORD, "flex")
        assertHas(source, CodeSyntaxLanguage.CSS, CodeTokenKind.NUMBER, "12px")
    }

    @Test
    fun shellHighlightsCommentsStringsKeywordsVariablesAndNumbers() {
        val source = "#!/bin/sh\n# note\nname=\"world\"\nif [ -n \"\$name\" ]; then\n  echo hello \$name 12\nfi"
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.COMMENT, "#!/bin/sh")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.COMMENT, "# note")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.STRING, "\"world\"")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.KEYWORD, "if")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.STRING, "\"\$name\"")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.KEYWORD, "then")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.PROPERTY, "\$name")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.NUMBER, "12")
        assertHas(source, CodeSyntaxLanguage.SHELL, CodeTokenKind.KEYWORD, "fi")
    }

    @Test
    fun markdownHighlightsHeadingsInlineCodeLinksAndFences() {
        val source = "# Title\nSome `code` and [link](https://x.y)\n```kotlin\nval x = 1\n```"
        // The shared core marks the heading marker as a keyword, not the whole line.
        assertHas(source, CodeSyntaxLanguage.MARKDOWN, CodeTokenKind.KEYWORD, "#")
        assertHas(source, CodeSyntaxLanguage.MARKDOWN, CodeTokenKind.STRING, "`code`")
        assertHas(source, CodeSyntaxLanguage.MARKDOWN, CodeTokenKind.PROPERTY, "https://x.y")
        assertHas(source, CodeSyntaxLanguage.MARKDOWN, CodeTokenKind.ATTRIBUTE, "```kotlin")
        assertHas(source, CodeSyntaxLanguage.MARKDOWN, CodeTokenKind.ATTRIBUTE, "```")
    }

    @Test
    fun yamlHighlightsKeysBooleansCommentsStringsAndNumbers() {
        val source = "name: \"demo\"\nenabled: true # note\ncount: 3"
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.PROPERTY, "name")
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.STRING, "\"demo\"")
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.PROPERTY, "enabled")
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.KEYWORD, "true")
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.COMMENT, "# note")
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.PROPERTY, "count")
        assertHas(source, CodeSyntaxLanguage.YAML, CodeTokenKind.NUMBER, "3")
    }

    @Test
    fun languageDetectionCoversFileNameAndFenceHints() {
        assertEquals(CodeSyntaxLanguage.KOTLIN, CodeSyntaxLanguage.fromFileName("src/Main.kt"))
        assertEquals(CodeSyntaxLanguage.JAVA, CodeSyntaxLanguage.fromFileName("App.java"))
        assertEquals(CodeSyntaxLanguage.JAVASCRIPT, CodeSyntaxLanguage.fromFileName("index.js"))
        assertEquals(CodeSyntaxLanguage.TYPESCRIPT, CodeSyntaxLanguage.fromFileName("index.tsx"))
        assertEquals(CodeSyntaxLanguage.PYTHON, CodeSyntaxLanguage.fromFileName("script.py"))
        assertEquals(CodeSyntaxLanguage.JSON, CodeSyntaxLanguage.fromFileName("data.json"))
        assertEquals(CodeSyntaxLanguage.XML, CodeSyntaxLanguage.fromFileName("layout.xml"))
        assertEquals(CodeSyntaxLanguage.HTML, CodeSyntaxLanguage.fromFileName("index.html"))
        assertEquals(CodeSyntaxLanguage.CSS, CodeSyntaxLanguage.fromFileName("site.css"))
        assertEquals(CodeSyntaxLanguage.SHELL, CodeSyntaxLanguage.fromFileName("run.sh"))
        assertEquals(CodeSyntaxLanguage.MARKDOWN, CodeSyntaxLanguage.fromFileName("README.md"))
        assertEquals(CodeSyntaxLanguage.YAML, CodeSyntaxLanguage.fromFileName("config.yml"))
        assertEquals(CodeSyntaxLanguage.PLAIN, CodeSyntaxLanguage.fromFileName("archive.zip"))
        assertEquals(CodeSyntaxLanguage.KOTLIN, CodeSyntaxLanguage.fromHint("kotlin"))
        assertEquals(CodeSyntaxLanguage.TYPESCRIPT, CodeSyntaxLanguage.fromHint(" ts{1,3} "))
        assertEquals(CodeSyntaxLanguage.PYTHON, CodeSyntaxLanguage.fromHint("python"))
        assertEquals(CodeSyntaxLanguage.PLAIN, CodeSyntaxLanguage.fromHint(null))
        assertEquals(CodeSyntaxLanguage.PLAIN, CodeSyntaxLanguage.fromHint("unknown"))
    }

    @Test
    fun linesNumberEachLineAndKeepSpansLocalToTheLine() {
        val source = "val a = 1\n// two\nval b = \"three\"\n"
        val lines = SourceSyntaxHighlighter.lines(source, CodeSyntaxLanguage.KOTLIN)
        assertEquals(3, lines.size)
        assertEquals(listOf(1, 2, 3), lines.map { it.number })
        assertEquals(listOf("val a = 1", "// two", "val b = \"three\""), lines.map { it.text })

        lines.forEach { line ->
            for (token in line.tokens) {
                assertTrue(token.start >= 0)
                assertTrue(token.end <= line.text.length)
                assertTrue(token.end > token.start)
            }
            assertValid(line.text, line.tokens)
        }
        assertTrue(lines[0].tokens.any { it.kind == CodeTokenKind.KEYWORD && lines[0].text.substring(it.start, it.end) == "val" })
        assertTrue(lines[0].tokens.any { it.kind == CodeTokenKind.NUMBER && lines[0].text.substring(it.start, it.end) == "1" })
        assertEquals(1, lines[1].tokens.size)
        assertEquals(CodeTokenKind.COMMENT, lines[1].tokens.single().kind)
        assertTrue(lines[2].tokens.any { it.kind == CodeTokenKind.STRING && lines[2].text.substring(it.start, it.end) == "\"three\"" })
    }

    @Test
    fun multiLineCommentsSplitAcrossLinesWithoutBleedingIntoTheNextLine() {
        val source = "val a = 1\n/* start\nmiddle\nend */\nval b = 2"
        val lines = SourceSyntaxHighlighter.lines(source, CodeSyntaxLanguage.KOTLIN)
        assertEquals(5, lines.size)
        assertEquals(listOf(1, 2, 3, 4, 5), lines.map { it.number })
        assertEquals("/* start", lines[1].tokens.single().let { lines[1].text.substring(it.start, it.end) })
        assertEquals(CodeTokenKind.COMMENT, lines[1].tokens.single().kind)
        assertEquals(CodeTokenKind.COMMENT, lines[2].tokens.single().kind)
        assertEquals("middle", lines[2].text.substring(lines[2].tokens.single().start, lines[2].tokens.single().end))
        assertEquals(CodeTokenKind.COMMENT, lines[3].tokens.single().kind)
        assertTrue(lines[3].text.substring(lines[3].tokens.single().start, lines[3].tokens.single().end) == "end */")
        assertTrue(lines[4].tokens.none { it.kind == CodeTokenKind.COMMENT })
        assertTrue(lines[4].tokens.any { it.kind == CodeTokenKind.NUMBER && lines[4].text.substring(it.start, it.end) == "2" })
        for (line in lines) assertValid(line.text, line.tokens)
    }

    @Test
    fun emptyTextAndPlainTextProduceNoTokensAndNoLines() {
        assertTrue(SourceSyntaxHighlighter.tokenize("", CodeSyntaxLanguage.KOTLIN).isEmpty())
        assertTrue(SourceSyntaxHighlighter.lines("", CodeSyntaxLanguage.KOTLIN).isEmpty())
        assertTrue(SourceSyntaxHighlighter.tokenize("val x = 1", CodeSyntaxLanguage.PLAIN).isEmpty())
        assertTrue(SourceSyntaxHighlighter.lines("val x = 1", CodeSyntaxLanguage.PLAIN).single().tokens.isEmpty())
        val blank = SourceSyntaxHighlighter.lines(" ", CodeSyntaxLanguage.KOTLIN)
        assertEquals(1, blank.size)
        assertEquals(1, blank.single().number)
        assertEquals(" ", blank.single().text)
        assertEquals(1, SourceSyntaxHighlighter.lines("\n", CodeSyntaxLanguage.KOTLIN).size)
        assertEquals(1, SourceSyntaxHighlighter.lines("a\n", CodeSyntaxLanguage.KOTLIN).size)
    }

    @Test
    fun unicodeCommentsAndStringsDoNotShiftOffsets() {
        val source = "val s = \"你好🙂\" // 注释\nval n = 7"
        val tokens = spans(source, CodeSyntaxLanguage.KOTLIN)
        assertTrue(tokens.any { it.kind == CodeTokenKind.STRING && source.substring(it.start, it.end) == "\"你好🙂\"" })
        assertTrue(tokens.any { it.kind == CodeTokenKind.COMMENT && source.substring(it.start, it.end) == "// 注释" })
        assertTrue(tokens.any { it.kind == CodeTokenKind.NUMBER && source.substring(it.start, it.end) == "7" })
        val lines = SourceSyntaxHighlighter.lines(source, CodeSyntaxLanguage.KOTLIN)
        assertEquals(2, lines.size)
        assertValid(lines[0].text, lines[0].tokens)
        assertValid(lines[1].text, lines[1].tokens)
    }

    @Test
    fun byteBudgetStopsColoringPastThePrefix() {
        val source = "val a = 1\nval b = 2\nval c = 3\n"
        val tokens = SourceSyntaxHighlighter.tokenize(source, CodeSyntaxLanguage.KOTLIN, byteLimit = 10)
        assertTrue(tokens.isNotEmpty())
        assertTrue(tokens.all { it.end <= 10 })
        assertTrue(tokens.none { source.substring(it.start, it.end) == "b" })
        assertTrue(SourceSyntaxHighlighter.tokenize(source, CodeSyntaxLanguage.KOTLIN, byteLimit = 0).isEmpty())
        // Unicode bytes count more than one each; the budget stops on a boundary.
        val unicode = "val s = \"你好你好你好\"\nval n = 1"
        val limited = SourceSyntaxHighlighter.tokenize(unicode, CodeSyntaxLanguage.KOTLIN, byteLimit = 12)
        assertValid(unicode, limited)
        assertTrue(limited.all { it.end <= 12 })
    }

    @Test
    fun fileExtensionTokenizeMatchesLanguageDetect() {
        val source = "val x = 42"
        val tokens = SourceSyntaxHighlighter.tokenize(source, "Main.kt")
        assertFalse(tokens.isEmpty())
        assertTrue(tokens.any { it.kind == CodeTokenKind.KEYWORD && source.substring(it.start, it.end) == "val" })
        assertTrue(tokens.any { it.kind == CodeTokenKind.NUMBER && source.substring(it.start, it.end) == "42" })
    }
}
