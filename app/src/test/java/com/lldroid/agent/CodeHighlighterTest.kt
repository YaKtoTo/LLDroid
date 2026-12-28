package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class CodeHighlighterTest {
    @Test
    fun kotlinTokens() {
        val code = """val x = "hi" // note"""
        val spans = CodeHighlighter.spans(code, "kotlin")
        assertEquals(listOf("val"), tokens(code, spans, CodeTokenKind.KEYWORD))
        assertEquals(listOf("\"hi\""), tokens(code, spans, CodeTokenKind.STRING))
        assertEquals(listOf("// note"), tokens(code, spans, CodeTokenKind.COMMENT))
    }

    @Test
    fun kotlinBlockCommentAndNumber() {
        val code = "/* a\nb */ val n = 42"
        val spans = CodeHighlighter.spans(code, "kt")
        assertEquals(listOf("/* a\nb */"), tokens(code, spans, CodeTokenKind.COMMENT))
        assertEquals(listOf("42"), tokens(code, spans, CodeTokenKind.NUMBER))
        assertEquals(listOf("val"), tokens(code, spans, CodeTokenKind.KEYWORD))
    }

    @Test
    fun pythonTripleQuoteAndComment() {
        val code = "def f():\n    \"\"\"doc\"\"\"\n    # note\n    return 1"
        val spans = CodeHighlighter.spans(code, "python")
        assertEquals(listOf("def", "return"), tokens(code, spans, CodeTokenKind.KEYWORD))
        assertEquals(listOf("\"\"\"doc\"\"\""), tokens(code, spans, CodeTokenKind.STRING))
        assertEquals(listOf("# note"), tokens(code, spans, CodeTokenKind.COMMENT))
    }

    @Test
    fun jsonPropertyAndValues() {
        val code = """{"key": 1, "flag": true}"""
        val spans = CodeHighlighter.spans(code, "json")
        assertEquals(listOf("\"key\"", "\"flag\""), tokens(code, spans, CodeTokenKind.PROPERTY))
        assertEquals(listOf("1"), tokens(code, spans, CodeTokenKind.NUMBER))
        assertEquals(listOf("true"), tokens(code, spans, CodeTokenKind.KEYWORD))
    }

    @Test
    fun shellVariableAndComment() {
        val code = "echo \$HOME # home dir"
        val spans = CodeHighlighter.spans(code, "bash")
        assertEquals(listOf("\$HOME"), tokens(code, spans, CodeTokenKind.VARIABLE))
        assertEquals(listOf("# home dir"), tokens(code, spans, CodeTokenKind.COMMENT))
    }

    @Test
    fun sqlKeywordsCaseInsensitive() {
        val code = "select * from users"
        val spans = CodeHighlighter.spans(code, "sql")
        assertEquals(listOf("select", "from"), tokens(code, spans, CodeTokenKind.KEYWORD))
    }

    @Test
    fun yamlKeys() {
        val code = "name: lldroid\nenabled: true"
        val spans = CodeHighlighter.spans(code, "yaml")
        assertEquals(listOf("name", "enabled"), tokens(code, spans, CodeTokenKind.PROPERTY))
        assertEquals(listOf("true"), tokens(code, spans, CodeTokenKind.KEYWORD))
    }

    @Test
    fun unknownLanguageIsPlain() {
        assertTrue(CodeHighlighter.spans("anything", "brainfuck").isEmpty())
    }

    @Test
    fun highlightingWorksInTurkishLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val code = "IF (X) println()"
            val spans = CodeHighlighter.spans(code, "KOTLIN")
            assertEquals(listOf("IF"), tokens(code, spans, CodeTokenKind.KEYWORD))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun spansAreOrderedAndInsideCode() {
        val code = """@Composable fun Box() { val s = "x" }"""
        val spans = CodeHighlighter.spans(code, "kotlin")
        var previousEnd = 0
        for (span in spans) {
            assertTrue(span.start >= previousEnd)
            assertTrue(span.end > span.start)
            assertTrue(span.end <= code.length)
            previousEnd = span.end
        }
        assertEquals(listOf("@Composable"), tokens(code, spans, CodeTokenKind.ANNOTATION))
    }

    private fun tokens(
        code: String,
        spans: List<CodeSpan>,
        kind: CodeTokenKind,
    ): List<String> = spans.filter { it.kind == kind }
        .map { code.substring(it.start, it.end) }
}
