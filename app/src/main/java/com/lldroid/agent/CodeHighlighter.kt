package com.lldroid.agent

import java.util.Locale

/**
 * Lightweight syntax highlighter for fenced code blocks. Produces token ranges
 * only, so the UI can map them to the current Material color scheme. Unknown
 * languages are rendered as plain text.
 */
internal enum class CodeTokenKind {
    KEYWORD,
    STRING,
    COMMENT,
    NUMBER,
    ANNOTATION,
    PROPERTY,
    VARIABLE,
}

internal data class CodeSpan(
    val start: Int,
    val end: Int,
    val kind: CodeTokenKind,
)

internal object CodeHighlighter {
    private data class Spec(
        val keywords: Set<String> = emptySet(),
        val lineComment: String? = null,
        val blockComment: Pair<String, String>? = null,
        val quotes: Set<Char> = setOf('"', '\''),
        val tripleQuotes: Boolean = false,
        val annotations: Boolean = false,
        val variables: Boolean = false,
        val propertyKeys: Boolean = false,
        val hashNeedsSpace: Boolean = false,
    )

    private val kotlinKeywords = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var",
        "if", "else", "when", "for", "while", "do", "return", "break", "continue",
        "try", "catch", "finally", "throw", "is", "as", "in", "out", "by",
        "constructor", "init", "this", "super", "null", "true", "false", "override",
        "private", "public", "protected", "internal", "open", "data", "sealed",
        "abstract", "companion", "suspend", "inline", "typealias", "enum",
        "lateinit", "const", "vararg", "reified", "crossinline", "noinline",
        "get", "set", "where", "actual", "expect", "operator", "infix", "tailrec",
        "external", "annotation",
    )

    private val javaKeywords = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char",
        "class", "const", "continue", "default", "do", "double", "else", "enum",
        "extends", "final", "finally", "float", "for", "goto", "if", "implements",
        "import", "instanceof", "int", "interface", "long", "native", "new",
        "package", "private", "protected", "public", "return", "short", "static",
        "strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
        "transient", "try", "void", "volatile", "while", "true", "false", "null",
        "record", "sealed", "permits", "var",
    )

    private val pythonKeywords = setOf(
        "def", "class", "if", "elif", "else", "for", "while", "try", "except",
        "finally", "with", "as", "import", "from", "return", "yield", "lambda",
        "pass", "break", "continue", "raise", "global", "nonlocal", "assert",
        "del", "in", "is", "not", "and", "or", "none", "true", "false", "async",
        "await", "match", "case",
    )

    private val jsKeywords = setOf(
        "const", "let", "var", "function", "return", "if", "else", "for", "while",
        "do", "switch", "case", "break", "continue", "new", "class", "extends",
        "super", "this", "typeof", "instanceof", "in", "of", "import", "export",
        "from", "default", "async", "await", "try", "catch", "finally", "throw",
        "null", "undefined", "true", "false", "interface", "type", "enum",
        "implements", "public", "private", "protected", "readonly", "static",
        "get", "set", "yield", "delete", "void",
    )

    private val shellKeywords = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done",
        "case", "esac", "function", "select", "time", "coproc", "in",
    )

    private val sqlKeywords = setOf(
        "select", "from", "where", "join", "inner", "left", "right", "full",
        "outer", "on", "group", "by", "order", "having", "limit", "offset",
        "insert", "into", "values", "update", "set", "delete", "create", "table",
        "alter", "drop", "index", "view", "as", "and", "or", "not", "null",
        "is", "like", "between", "exists", "case", "when", "then", "else", "end",
        "union", "all", "distinct", "primary", "key", "foreign", "references",
        "default", "unique", "constraint", "check", "begin", "commit", "rollback",
        "with", "recursive", "over", "partition", "window",
    )

    private val yamlKeywords = setOf("true", "false", "null", "yes", "no", "on", "off")

    private val cKeywords = setOf(
        "auto", "break", "case", "char", "const", "continue", "default", "do",
        "double", "else", "enum", "extern", "float", "for", "goto", "if", "inline",
        "int", "long", "register", "restrict", "return", "short", "signed",
        "sizeof", "static", "struct", "switch", "typedef", "union", "unsigned",
        "void", "volatile", "while", "class", "namespace", "template", "typename",
        "public", "private", "protected", "virtual", "override", "new", "delete",
        "true", "false", "nullptr", "constexpr", "using",
    )

    private val goKeywords = setOf(
        "break", "case", "chan", "const", "continue", "default", "defer", "else",
        "fallthrough", "for", "func", "go", "goto", "if", "import", "interface",
        "map", "package", "range", "return", "select", "struct", "switch", "type",
        "var", "nil", "true", "false",
    )

    private val rustKeywords = setOf(
        "as", "async", "await", "break", "const", "continue", "crate", "dyn",
        "else", "enum", "extern", "false", "fn", "for", "if", "impl", "in",
        "let", "loop", "match", "mod", "move", "mut", "pub", "ref", "return",
        "static", "struct", "super", "trait", "true", "type", "unsafe", "use",
        "where", "while",
    )

    private val specs: Map<String, Spec> = run {
        val jvm = Spec(
            keywords = kotlinKeywords + javaKeywords,
            lineComment = "//",
            blockComment = "/*" to "*/",
            tripleQuotes = true,
            annotations = true,
        )
        val python = Spec(
            keywords = pythonKeywords,
            lineComment = "#",
            tripleQuotes = true,
        )
        val js = Spec(
            keywords = jsKeywords,
            lineComment = "//",
            blockComment = "/*" to "*/",
        )
        val json = Spec(
            keywords = setOf("true", "false", "null"),
            quotes = setOf('"'),
            propertyKeys = true,
        )
        val shell = Spec(
            keywords = shellKeywords,
            lineComment = "#",
            variables = true,
            hashNeedsSpace = true,
        )
        val sql = Spec(
            keywords = sqlKeywords,
            lineComment = "--",
            blockComment = "/*" to "*/",
            quotes = setOf('\'', '"'),
        )
        val yaml = Spec(
            keywords = yamlKeywords,
            lineComment = "#",
            propertyKeys = true,
            hashNeedsSpace = true,
        )
        val c = Spec(
            keywords = cKeywords,
            lineComment = "//",
            blockComment = "/*" to "*/",
            annotations = true,
        )
        val csharp = Spec(
            keywords = cKeywords + setOf("string", "bool", "decimal", "object", "var"),
            lineComment = "//",
            blockComment = "/*" to "*/",
        )
        val go = Spec(
            keywords = goKeywords,
            lineComment = "//",
            blockComment = "/*" to "*/",
        )
        val rust = Spec(
            keywords = rustKeywords,
            lineComment = "//",
            blockComment = "/*" to "*/",
            annotations = true,
        )
        val swift = Spec(
            keywords = kotlinKeywords + setOf("func", "let", "var", "guard", "defer"),
            lineComment = "//",
            blockComment = "/*" to "*/",
            tripleQuotes = true,
            annotations = true,
        )
        val php = Spec(
            keywords = jsKeywords + setOf("echo", "elseif", "endif", "foreach", "endforeach"),
            lineComment = "//",
            blockComment = "/*" to "*/",
            variables = true,
        )
        val ruby = Spec(
            keywords = pythonKeywords + setOf("def", "end", "unless", "elsif", "require"),
            lineComment = "#",
        )
        buildMap {
            listOf("kotlin", "kt", "kts", "java").forEach { put(it, jvm) }
            put("python", python)
            put("py", python)
            listOf("javascript", "js", "jsx", "typescript", "ts", "tsx")
                .forEach { put(it, js) }
            put("json", json)
            listOf("shell", "sh", "bash", "zsh").forEach { put(it, shell) }
            put("sql", sql)
            put("yaml", yaml)
            put("yml", yaml)
            listOf("c", "cpp", "c++", "h", "hpp", "cc", "cxx").forEach { put(it, c) }
            put("csharp", csharp)
            put("cs", csharp)
            put("go", go)
            put("golang", go)
            put("rust", rust)
            put("rs", rust)
            put("swift", swift)
            put("php", php)
            put("ruby", ruby)
            put("rb", ruby)
        }
    }

    fun spans(code: String, language: String): List<CodeSpan> {
        val key = language.trim().lowercase(Locale.ROOT).substringBefore(' ')
        val spec = specs[key] ?: return emptyList()
        if (code.isEmpty()) return emptyList()
        val out = ArrayList<CodeSpan>()
        var i = 0
        while (i < code.length) {
            val c = code[i]

            val block = spec.blockComment
            if (block != null && code.startsWith(block.first, i)) {
                val close = code.indexOf(block.second, i + block.first.length)
                val end = if (close < 0) code.length else close + block.second.length
                out += CodeSpan(i, end, CodeTokenKind.COMMENT)
                i = end
                continue
            }

            val line = spec.lineComment
            if (line != null && code.startsWith(line, i)) {
                val precededOk = !spec.hashNeedsSpace ||
                    line != "#" ||
                    i == 0 ||
                    code[i - 1].isWhitespace()
                if (precededOk) {
                    val eol = code.indexOf('\n', i)
                    val end = if (eol < 0) code.length else eol
                    out += CodeSpan(i, end, CodeTokenKind.COMMENT)
                    i = end
                    continue
                }
            }

            if (spec.tripleQuotes) {
                val triple = when {
                    code.startsWith("\"\"\"", i) -> "\"\"\""
                    code.startsWith("'''", i) -> "'''"
                    else -> null
                }
                if (triple != null) {
                    val close = code.indexOf(triple, i + 3)
                    val end = if (close < 0) code.length else close + 3
                    out += CodeSpan(i, end, CodeTokenKind.STRING)
                    i = end
                    continue
                }
            }

            if (c in spec.quotes) {
                val end = scanString(code, i, c)
                val kind = if (spec.propertyKeys && nextNonSpace(code, end) == ':') {
                    CodeTokenKind.PROPERTY
                } else {
                    CodeTokenKind.STRING
                }
                out += CodeSpan(i, end, kind)
                i = end
                continue
            }

            if (c == '@' && spec.annotations) {
                var j = i + 1
                while (j < code.length &&
                    (code[j].isLetterOrDigit() || code[j] == '_' || code[j] == ':')
                ) {
                    j++
                }
                if (j > i + 1) {
                    out += CodeSpan(i, j, CodeTokenKind.ANNOTATION)
                    i = j
                    continue
                }
            }

            if (c == '$' && spec.variables) {
                val end = scanVariable(code, i)
                if (end > i + 1) {
                    out += CodeSpan(i, end, CodeTokenKind.VARIABLE)
                    i = end
                    continue
                }
            }

            if (c.isDigit()) {
                var j = i + 1
                while (j < code.length) {
                    val n = code[j]
                    if (n.isLetterOrDigit() || n == '_' || n == '.' ||
                        (n == '+' || n == '-') &&
                        (code[j - 1] == 'e' || code[j - 1] == 'E')
                    ) {
                        j++
                    } else {
                        break
                    }
                }
                out += CodeSpan(i, j, CodeTokenKind.NUMBER)
                i = j
                continue
            }

            if (c.isLetter() || c == '_') {
                var j = i + 1
                while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                val lower = code.substring(i, j).lowercase(Locale.ROOT)
                val kind = when {
                    lower in spec.keywords -> CodeTokenKind.KEYWORD
                    spec.propertyKeys && nextNonSpace(code, j) == ':' -> CodeTokenKind.PROPERTY
                    else -> null
                }
                if (kind != null) out += CodeSpan(i, j, kind)
                i = j
                continue
            }

            i++
        }
        return out
    }

    private fun scanString(code: String, start: Int, quote: Char): Int {
        var i = start + 1
        while (i < code.length) {
            val c = code[i]
            if (c == '\\' && i + 1 < code.length) {
                i += 2
                continue
            }
            if (c == quote) {
                if (quote == '\'' && i + 1 < code.length && code[i + 1] == '\'') {
                    i += 2
                    continue
                }
                return i + 1
            }
            i++
        }
        return code.length
    }

    private fun scanVariable(code: String, start: Int): Int {
        var i = start + 1
        if (i >= code.length) return start + 1
        if (code[i] == '{') {
            val close = code.indexOf('}', i + 1)
            return if (close < 0) code.length else close + 1
        }
        if (code[i].isLetter() || code[i] == '_') {
            i++
            while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '_')) i++
            return i
        }
        return i + 1
    }

    private fun nextNonSpace(code: String, from: Int): Char? {
        var i = from
        while (i < code.length && code[i].isWhitespace()) i++
        return code.getOrNull(i)
    }
}
