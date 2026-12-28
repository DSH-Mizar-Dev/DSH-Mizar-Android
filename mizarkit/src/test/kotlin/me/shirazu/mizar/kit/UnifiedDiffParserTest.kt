package me.shirazu.mizar.kit

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure unified-diff parsing, ported from iOS `WorkspaceGitDetailTests` / `UnifiedDiffParser`. */
class UnifiedDiffParserTest {

    private val multiHunkPatch = """
        diff --git a/src/main.rs b/src/main.rs
        index 1234567..89abcde 100644
        --- a/src/main.rs
        +++ b/src/main.rs
        @@ -1,3 +1,4 @@ fn main() {
         fn main() {
        -    old()
        +    new()
        +    added()
         }
        @@ -10 +11,2 @@
        -removed line
        +first added
        +second added
        \ No newline at end of file
    """.trimIndent()

    @Test
    fun `parser tracks old and new line numbers across hunks`() {
        val lines = UnifiedDiffParser.parse(multiHunkPatch)

        assertTrue(lines.none { it.text.contains("diff --git") })
        assertTrue(lines.none { it.text.startsWith("index ") })
        assertTrue(lines.none { it.text.startsWith("--- ") })
        assertTrue(lines.none { it.text.startsWith("+++ ") })

        val hunkHeaders = lines.filter { it.kind == UnifiedDiffParser.LineKind.HUNK_HEADER }
        assertEquals(2, hunkHeaders.size)
        assertTrue(hunkHeaders[0].text.contains("@@ -1,3 +1,4 @@"))
        assertTrue(hunkHeaders[0].text.contains("fn main()"))
        assertEquals("@@ -10 +11,2 @@", hunkHeaders[1].text)

        val context = lines.filter { it.kind == UnifiedDiffParser.LineKind.CONTEXT }
        assertEquals(listOf("fn main() {", "}"), context.map { it.text })
        assertEquals(1, context[0].oldLine)
        assertEquals(1, context[0].newLine)
        assertEquals(3, context[1].oldLine)
        assertEquals(4, context[1].newLine)

        val deletions = lines.filter { it.kind == UnifiedDiffParser.LineKind.DELETION }
        assertEquals(listOf("    old()", "removed line"), deletions.map { it.text })
        assertEquals(2, deletions[0].oldLine)
        assertNull(deletions[0].newLine)
        assertEquals(10, deletions[1].oldLine)
        assertNull(deletions[1].newLine)

        val additions = lines.filter { it.kind == UnifiedDiffParser.LineKind.ADDITION }
        assertEquals(
            listOf("    new()", "    added()", "first added", "second added"),
            additions.map { it.text },
        )
        assertEquals(listOf(2, 3, 11, 12), additions.map { it.newLine })
        assertTrue(additions.all { it.oldLine == null })

        val meta = lines.filter { it.kind == UnifiedDiffParser.LineKind.META }
        assertEquals(1, meta.size)
        assertEquals("\\ No newline at end of file", meta[0].text)
        assertNull(meta[0].oldLine)
        assertNull(meta[0].newLine)

        val identifiers = lines.map { it.id }
        assertEquals(identifiers.size, identifiers.toSet().size)
    }

    @Test
    fun `parser handles single-line hunks without comma`() {
        val patch = """
            @@ -1 +1,2 @@
            -old
            +new
            +more
        """.trimIndent()
        val lines = UnifiedDiffParser.parse(patch)
        assertEquals(UnifiedDiffParser.LineKind.HUNK_HEADER, lines.first().kind)
        assertEquals(1, lines.first { it.kind == UnifiedDiffParser.LineKind.ADDITION }.newLine)
        assertEquals(1, lines.first { it.kind == UnifiedDiffParser.LineKind.DELETION }.oldLine)
        assertEquals(2, lines.last { it.kind == UnifiedDiffParser.LineKind.ADDITION }.newLine)
    }

    @Test
    fun `parser handles CRLF patches and preserves long lines for wrapping`() {
        val longLine = "x".repeat(500)
        val patch = "@@ -1,1 +1,1 @@\r\n-old${longLine}\r\n+new${longLine}\r\n"
        val lines = UnifiedDiffParser.parse(patch)
        assertEquals(3, lines.size)
        assertEquals(UnifiedDiffParser.LineKind.HUNK_HEADER, lines[0].kind)
        assertEquals("old$longLine", lines[1].text)
        assertEquals(1, lines[1].oldLine)
        assertEquals("new$longLine", lines[2].text)
        assertEquals(1, lines[2].newLine)
        assertTrue(lines.none { it.text.endsWith("\r") })
    }

    @Test
    fun `parser emits binary and only-in placeholders as file headers`() {
        val lines = UnifiedDiffParser.parse(
            "diff --git a/logo.png b/logo.png\n" +
                "Binary files a/logo.png and b/logo.png differ\n" +
                "Only in src: temp.o\n",
        )
        val headers = lines.filter { it.kind == UnifiedDiffParser.LineKind.FILE_HEADER }
        assertEquals(
            listOf("Binary files a/logo.png and b/logo.png differ", "Only in src: temp.o"),
            headers.map { it.text },
        )
        assertTrue(headers.all { it.oldLine == null && it.newLine == null })
    }

    @Test
    fun `parser keeps malformed hunk body as meta and ignores lines outside hunks`() {
        val patch = """
            --- a/file.txt
            +++ b/file.txt
            @@ -2,2 +2,2 @@
             keep
            ? unexpected
            +added
        """.trimIndent()
        val lines = UnifiedDiffParser.parse(patch)
        assertEquals(1, lines.count { it.kind == UnifiedDiffParser.LineKind.HUNK_HEADER })
        val meta = lines.first { it.kind == UnifiedDiffParser.LineKind.META }
        assertEquals("? unexpected", meta.text)
        assertNull(meta.oldLine)
        assertNull(meta.newLine)
        val context = lines.first { it.kind == UnifiedDiffParser.LineKind.CONTEXT }
        assertEquals(2, context.oldLine)
        assertEquals(2, context.newLine)
        val addition = lines.first { it.kind == UnifiedDiffParser.LineKind.ADDITION }
        assertEquals(3, addition.newLine)
    }

    @Test
    fun `splitPath separates file name and directory`() {
        val nested = UnifiedDiffParser.splitPath("a/b/Foo.swift")
        assertEquals("Foo.swift", nested.fileName)
        assertEquals("a/b", nested.directory)

        val root = UnifiedDiffParser.splitPath("README.md")
        assertEquals("README.md", root.fileName)
        assertNull(root.directory)

        val deep = UnifiedDiffParser.splitPath("Sources/App/Views/Card.swift")
        assertEquals("Card.swift", deep.fileName)
        assertEquals("Sources/App/Views", deep.directory)

        val padded = UnifiedDiffParser.splitPath("  dir/file.txt  ")
        assertEquals("file.txt", padded.fileName)
        assertEquals("dir", padded.directory)
    }
}
