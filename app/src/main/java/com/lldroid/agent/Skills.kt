package com.lldroid.agent

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Локальные скиллы агента: Markdown-инструкции + JSON-манифест.
 *
 * Ядро чистое (без android.*), поэтому покрывается обычными JVM-тестами.
 * Пакет скилла в хранилище:
 *   <root>/<name>/skill.json   — манифест (name, description, version, triggers, when_to_use, files)
 *   <root>/<name>/SKILL.md     — тело инструкции в Markdown
 *   <root>/<name>/files/<rel>  — ресурсы (скрипты, примеры, шаблоны)
 *
 * Импорт принимает:
 *   - zip-архив с SKILL.md (JSON front matter) или skill.json + SKILL.md (+ ресурсы);
 *   - одиночный Markdown с JSON front matter между строками `---`;
 *   - одиночный JSON-манифест с полем instructions/body.
 *
 * Безопасность: имя скилла — строгий slug, все относительные пути
 * нормализуются и проверяются (zip-slip, абсолютные пути, `..`, скрытые
 * сегменты), размеры ограничены на каждом уровне.
 */
object SkillLimits {
    const val MAX_NAME = 64
    const val MAX_DESCRIPTION = 300
    const val MAX_VERSION = 32
    const val MAX_TRIGGERS = 32
    const val MAX_TRIGGER_LEN = 64
    const val MAX_WHEN_TO_USE = 1000
    const val MAX_BODY_CHARS = 64_000
    const val MAX_BODY_BYTES = 128 * 1024
    const val MAX_MANIFEST_BYTES = 16 * 1024
    const val MAX_RESOURCES = 64
    const val MAX_RESOURCE_BYTES = 256 * 1024
    const val MAX_PACKAGE_BYTES = 1024 * 1024
    const val MAX_PACKAGE_ENTRIES = 128
    const val MAX_SKILLS = 200
    const val MAX_PROMPT_CHARS = 4000
    const val MAX_TOOL_CHARS = 20_000
    const val MAX_INDEX_DESCRIPTION = 120
    const val MAX_INDEX_LINE = 320
    const val MAX_URL_LENGTH = 2048
}

/** Структурированная ошибка скиллов; code стабилен и читается моделью. */
data class SkillError(
    val code: String,
    val reason: String,
    val hint: String = "",
    val retryable: Boolean = false,
) {
    fun toJson(): String = buildString {
        append("{\"code\":").append(SkillJson.quote(code))
        append(",\"reason\":").append(SkillJson.quote(reason))
        append(",\"hint\":").append(SkillJson.quote(hint))
        append(",\"retryable\":").append(retryable)
        append("}")
    }
}

data class Skill(
    val name: String,
    val description: String,
    val version: String = "1.0.0",
    val triggers: List<String> = emptyList(),
    val whenToUse: String = "",
    val instructions: String,
    val resources: List<String> = emptyList(),
)

data class SkillParseResult(
    val skill: Skill? = null,
    val error: SkillError? = null,
) {
    val ok: Boolean get() = error == null
}

data class SkillImportResult(
    val skill: Skill? = null,
    val error: SkillError? = null,
) {
    val ok: Boolean get() = error == null
}

data class SkillScanIssue(
    val name: String,
    val error: SkillError,
)

data class SkillScanResult(
    val skills: List<Skill>,
    val errors: List<SkillScanIssue>,
)

data class SkillToolResult(
    val ok: Boolean,
    val json: String,
)

class SkillLimitException(message: String) : Exception(message)

fun interface SkillDownloader {
    /**
     * Скачивает тело по URL не более maxBytes байт.
     * При превышении обязан бросить [SkillLimitException].
     */
    fun download(url: String, maxBytes: Int): ByteArray
}

object SkillPaths {
    private val WINDOWS = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).contains("win")

    /**
     * Проверяет и нормализует относительный путь пакета.
     * Возвращает путь с `/`-разделителями или null, если путь небезопасен.
     */
    fun sanitizeRelative(path: String): String? {
        val raw = path.trim()
        if (raw.isEmpty() || raw.length > 256) return null
        if (raw.startsWith("/") || raw.startsWith("\\") || raw.startsWith("~")) return null
        if (raw.contains('\u0000') || raw.contains(':')) return null
        val parts = raw.replace('\\', '/').split('/')
        val out = ArrayList<String>(parts.size)
        for (part in parts) {
            if (part.isEmpty() || part == "." || part == "..") return null
            if (part.startsWith(".")) return null
            if (part.length > 120) return null
            if (part.any { it < ' ' || it in "*?\"<>|" }) return null
            out.add(part)
        }
        if (out.isEmpty()) return null
        return out.joinToString("/")
    }

    /** Безопасно резолвит относительный путь внутри root (защита от zip-slip). */
    fun resolveSafe(root: File, relative: String): File? {
        val clean = sanitizeRelative(relative) ?: return null
        return try {
            val rootCanonical = root.canonicalFile
            val target = File(rootCanonical, clean).canonicalFile
            val prefix = rootCanonical.path + File.separator
            val inside = if (WINDOWS) {
                target.path.startsWith(prefix, ignoreCase = true)
            } else {
                target.path.startsWith(prefix)
            }
            if (inside) target else null
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}

/** Мини-парсер/сериализатор JSON без зависимости от android/org.json. */
internal object SkillJson {
    class ParseException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val parser = Parser(text)
        parser.skipWs()
        if (parser.eof()) throw ParseException("empty JSON")
        val value = parser.value(0)
        parser.skipWs()
        if (!parser.eof()) throw ParseException("trailing data at ${parser.pos}")
        return value
    }

    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') {
                    sb.append("\\u")
                    sb.append(c.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun stringArray(values: List<String>): String =
        values.joinToString(prefix = "[", postfix = "]", separator = ",") { quote(it) }

    private class Parser(private val s: String) {
        var pos = 0

        fun eof(): Boolean = pos >= s.length

        fun skipWs() {
            while (pos < s.length && s[pos] in " \t\r\n") pos++
        }

        fun value(depth: Int): Any? {
            if (depth > 32) throw ParseException("JSON is nested too deeply")
            skipWs()
            if (eof()) throw ParseException("unexpected end of JSON")
            val c = s[pos]
            return when {
                c == '{' -> obj(depth)
                c == '[' -> arr(depth)
                c == '"' -> str()
                c == 't' -> literal("true", true)
                c == 'f' -> literal("false", false)
                c == 'n' -> literal("null", null)
                c == '-' || c.isDigit() -> num()
                else -> throw ParseException("unexpected '$c' at $pos")
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            if (!s.startsWith(word, pos)) throw ParseException("invalid literal at $pos")
            pos += word.length
            return result
        }

        private fun obj(depth: Int): Map<String, Any?> {
            pos++
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (!eof() && s[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (eof() || s[pos] != '"') throw ParseException("expected string key at $pos")
                val key = str()
                skipWs()
                if (eof() || s[pos] != ':') throw ParseException("expected ':' at $pos")
                pos++
                val v = value(depth + 1)
                if (map.containsKey(key)) throw ParseException("duplicate key '$key'")
                map[key] = v
                skipWs()
                if (eof()) throw ParseException("unterminated object")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw ParseException("expected ',' or '}' at $pos")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            pos++
            val list = ArrayList<Any?>()
            skipWs()
            if (!eof() && s[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(value(depth + 1))
                skipWs()
                if (eof()) throw ParseException("unterminated array")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw ParseException("expected ',' or ']' at $pos")
                }
            }
        }

        private fun str(): String {
            pos++
            val sb = StringBuilder()
            while (true) {
                if (eof()) throw ParseException("unterminated string")
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (eof()) throw ParseException("unterminated escape")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw ParseException("short unicode escape")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw ParseException("invalid unicode escape")
                                pos += 4
                                sb.append(code.toChar())
                            }
                            else -> throw ParseException("invalid escape '\\$e'")
                        }
                    }
                    c < ' ' -> throw ParseException("control character in string")
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Any {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos].isDigit()) pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true
                pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos].isDigit()) pos++
            }
            val raw = s.substring(start, pos)
            if (raw == "-" || raw == "") throw ParseException("invalid number at $start")
            return if (isFloat) {
                raw.toDoubleOrNull() ?: throw ParseException("invalid number '$raw'")
            } else {
                raw.toLongOrNull() ?: throw ParseException("invalid number '$raw'")
            }
        }
    }
}

object SkillParser {
    const val MANIFEST_FILE = "skill.json"
    const val INSTRUCTIONS_FILE = "SKILL.md"
    const val FILES_DIR = "files"

    private val NAME_RE = Regex("^[a-z0-9][a-z0-9_-]*$")
    private val VERSION_RE = Regex("^[0-9A-Za-z][0-9A-Za-z._+-]*$")
    private val WHITESPACE = Regex("\\s+")

    fun isValidName(name: String): Boolean =
        name.length in 1..SkillLimits.MAX_NAME && NAME_RE.matches(name)

    /** Делит Markdown на JSON front matter (`--- ... ---`) и тело. */
    fun splitFrontMatter(markdown: String): Pair<String, String>? {
        val text = markdown.removePrefix("\uFEFF")
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')
        if (lines.isEmpty() || lines[0].trim() != "---") return null
        var end = -1
        for (i in 1 until lines.size) {
            val t = lines[i].trim()
            if (t == "---" || t == "...") {
                end = i
                break
            }
        }
        if (end < 0) return null
        val manifest = lines.subList(1, end).joinToString("\n")
        val body = lines.subList(end + 1, lines.size).joinToString("\n").trim()
        return manifest to body
    }

    /** Разбирает одиночный SKILL.md с JSON front matter. Ресурсов в нём нет. */
    fun parseMarkdown(markdown: String): SkillParseResult {
        val split = splitFrontMatter(markdown)
            ?: return fail(
                "INVALID_MANIFEST",
                "SKILL.md has no JSON front matter (expected --- ... ---)",
                "Start SKILL.md with ---, a JSON manifest object, and a closing --- line.",
            )
        return parseManifest(split.first, split.second, emptySet())
    }

    /**
     * Разбирает JSON-манифест и тело инструкции.
     * availableFiles — файлы, реально присутствующие в пакете.
     */
    fun parseManifest(
        manifestJson: String,
        body: String? = null,
        availableFiles: Set<String>? = null,
    ): SkillParseResult {
        val cleanManifest = manifestJson.removePrefix("\uFEFF")
        val manifestBytes = cleanManifest.toByteArray(Charsets.UTF_8).size
        if (manifestBytes > SkillLimits.MAX_MANIFEST_BYTES) {
            return fail(
                "LIMIT_EXCEEDED",
                "manifest is larger than ${SkillLimits.MAX_MANIFEST_BYTES} bytes",
                "Keep skill.json small; put long text into SKILL.md.",
            )
        }
        val parsed = try {
            SkillJson.parse(cleanManifest)
        } catch (e: SkillJson.ParseException) {
            return fail("INVALID_MANIFEST", "invalid manifest JSON: ${e.message}")
        }
        val obj = parsed as? Map<*, *>
            ?: return fail("INVALID_MANIFEST", "manifest must be a JSON object")
        return parseManifestObject(obj, body, availableFiles)
    }

    fun parseManifestObject(
        obj: Map<*, *>,
        body: String? = null,
        availableFiles: Set<String>? = null,
    ): SkillParseResult {
        val nameRaw = obj["name"] as? String
            ?: return fail("INVALID_MANIFEST", "manifest: missing string field 'name'")
        val name = nameRaw.trim().lowercase(Locale.ROOT)
        if (!isValidName(name)) {
            return fail(
                "INVALID_MANIFEST",
                "manifest: invalid name '$nameRaw'",
                "Use 1-${SkillLimits.MAX_NAME} lowercase letters, digits, '-' or '_'; " +
                    "first character must be a letter or digit.",
            )
        }

        val descRaw = obj["description"] as? String
            ?: return fail("INVALID_MANIFEST", "manifest: missing string field 'description'")
        val description = descRaw.trim().replace(WHITESPACE, " ")
        if (description.isEmpty()) {
            return fail("INVALID_MANIFEST", "manifest: description is empty")
        }
        if (description.length > SkillLimits.MAX_DESCRIPTION) {
            return fail(
                "LIMIT_EXCEEDED",
                "description is longer than ${SkillLimits.MAX_DESCRIPTION} chars",
            )
        }

        val versionRaw = obj["version"]
        val version = when (versionRaw) {
            null -> "1.0.0"
            is String -> versionRaw.trim()
            else -> return fail("INVALID_MANIFEST", "manifest: 'version' must be a string")
        }
        if (version.isEmpty() || version.length > SkillLimits.MAX_VERSION ||
            !VERSION_RE.matches(version)
        ) {
            return fail("INVALID_MANIFEST", "manifest: invalid version '$versionRaw'")
        }

        val triggers = ArrayList<String>()
        when (val rawTriggers = obj["triggers"]) {
            null -> Unit
            is List<*> -> {
                for (item in rawTriggers) {
                    val t = item as? String
                        ?: return fail("INVALID_MANIFEST", "manifest: triggers must be strings")
                    val clean = t.trim().replace(WHITESPACE, " ")
                    if (clean.isEmpty()) continue
                    if (clean.length > SkillLimits.MAX_TRIGGER_LEN) {
                        return fail(
                            "LIMIT_EXCEEDED",
                            "trigger is longer than ${SkillLimits.MAX_TRIGGER_LEN} chars",
                        )
                    }
                    triggers.add(clean)
                }
            }
            else -> return fail("INVALID_MANIFEST", "manifest: 'triggers' must be an array")
        }
        val uniqueTriggers = triggers.distinctBy { it.lowercase(Locale.ROOT) }
        if (uniqueTriggers.size > SkillLimits.MAX_TRIGGERS) {
            return fail("LIMIT_EXCEEDED", "too many triggers (max ${SkillLimits.MAX_TRIGGERS})")
        }

        val whenRaw = obj["when_to_use"] ?: obj["whenToUse"]
        val whenToUse = when (whenRaw) {
            null -> ""
            is String -> whenRaw.trim()
            else -> return fail("INVALID_MANIFEST", "manifest: 'when_to_use' must be a string")
        }
        if (whenToUse.length > SkillLimits.MAX_WHEN_TO_USE) {
            return fail(
                "LIMIT_EXCEEDED",
                "when_to_use is longer than ${SkillLimits.MAX_WHEN_TO_USE} chars",
            )
        }

        val bodyText = when {
            body != null -> body
            else -> {
                val raw = obj["instructions"] ?: obj["body"]
                when (raw) {
                    null -> ""
                    is String -> raw
                    else -> return fail(
                        "INVALID_MANIFEST",
                        "manifest: 'instructions' must be a string",
                    )
                }
            }
        }.trim()
        if (bodyText.isEmpty()) {
            return fail(
                "INVALID_MANIFEST",
                "instructions are empty",
                "Put the skill instructions into SKILL.md (or manifest field 'instructions').",
            )
        }
        if (bodyText.length > SkillLimits.MAX_BODY_CHARS ||
            bodyText.toByteArray(Charsets.UTF_8).size > SkillLimits.MAX_BODY_BYTES
        ) {
            return fail(
                "LIMIT_EXCEEDED",
                "instructions exceed the limit (${SkillLimits.MAX_BODY_CHARS} chars / " +
                    "${SkillLimits.MAX_BODY_BYTES} bytes)",
            )
        }

        val available = availableFiles?.mapNotNull { SkillPaths.sanitizeRelative(it) }?.toSet()
        val declaredRaw = obj["files"] ?: obj["resources"]
        val resources: List<String>
        if (declaredRaw == null) {
            resources = available?.sorted() ?: emptyList()
        } else {
            val list = declaredRaw as? List<*>
                ?: return fail("INVALID_MANIFEST", "manifest: 'files' must be an array")
            val declared = ArrayList<String>()
            for (item in list) {
                val raw = item as? String
                    ?: return fail("INVALID_MANIFEST", "manifest: files must be strings")
                val safe = SkillPaths.sanitizeRelative(raw)
                    ?: return fail("UNSAFE_PATH", "unsafe resource path in manifest: ${raw.take(120)}")
                if (available != null && safe !in available) {
                    return fail(
                        "INVALID_MANIFEST",
                        "declared file is missing from package: $safe",
                    )
                }
                declared.add(safe)
            }
            resources = declared.distinct().sorted()
        }
        if (resources.size > SkillLimits.MAX_RESOURCES) {
            return fail("LIMIT_EXCEEDED", "too many resource files (max ${SkillLimits.MAX_RESOURCES})")
        }

        return SkillParseResult(
            skill = Skill(
                name = name,
                description = description,
                version = version,
                triggers = uniqueTriggers,
                whenToUse = whenToUse,
                instructions = bodyText,
                resources = resources,
            ),
        )
    }

    /** Валидирует и нормализует Skill, полученный из кода. */
    fun validateSkill(raw: Skill): SkillParseResult {
        val name = raw.name.trim().lowercase(Locale.ROOT)
        if (!isValidName(name)) {
            return fail("INVALID_MANIFEST", "invalid skill name '${raw.name.take(80)}'")
        }
        val description = raw.description.trim().replace(WHITESPACE, " ")
        if (description.isEmpty()) return fail("INVALID_MANIFEST", "description is empty")
        if (description.length > SkillLimits.MAX_DESCRIPTION) {
            return fail("LIMIT_EXCEEDED", "description is longer than ${SkillLimits.MAX_DESCRIPTION} chars")
        }
        val version = raw.version.trim().ifEmpty { "1.0.0" }
        if (version.length > SkillLimits.MAX_VERSION || !VERSION_RE.matches(version)) {
            return fail("INVALID_MANIFEST", "invalid version '${raw.version.take(80)}'")
        }
        val triggers = ArrayList<String>()
        for (t in raw.triggers) {
            val clean = t.trim().replace(WHITESPACE, " ")
            if (clean.isEmpty()) continue
            if (clean.length > SkillLimits.MAX_TRIGGER_LEN) {
                return fail("LIMIT_EXCEEDED", "trigger is longer than ${SkillLimits.MAX_TRIGGER_LEN} chars")
            }
            triggers.add(clean)
        }
        val uniqueTriggers = triggers.distinctBy { it.lowercase(Locale.ROOT) }
        if (uniqueTriggers.size > SkillLimits.MAX_TRIGGERS) {
            return fail("LIMIT_EXCEEDED", "too many triggers (max ${SkillLimits.MAX_TRIGGERS})")
        }
        val whenToUse = raw.whenToUse.trim()
        if (whenToUse.length > SkillLimits.MAX_WHEN_TO_USE) {
            return fail("LIMIT_EXCEEDED", "when_to_use is longer than ${SkillLimits.MAX_WHEN_TO_USE} chars")
        }
        val body = raw.instructions.trim()
        if (body.isEmpty()) return fail("INVALID_MANIFEST", "instructions are empty")
        if (body.length > SkillLimits.MAX_BODY_CHARS ||
            body.toByteArray(Charsets.UTF_8).size > SkillLimits.MAX_BODY_BYTES
        ) {
            return fail(
                "LIMIT_EXCEEDED",
                "instructions exceed the limit (${SkillLimits.MAX_BODY_CHARS} chars / " +
                    "${SkillLimits.MAX_BODY_BYTES} bytes)",
            )
        }
        val resources = ArrayList<String>()
        for (r in raw.resources) {
            val safe = SkillPaths.sanitizeRelative(r)
                ?: return fail("UNSAFE_PATH", "unsafe resource path: ${r.take(120)}")
            resources.add(safe)
        }
        val uniqueResources = resources.distinct().sorted()
        if (uniqueResources.size > SkillLimits.MAX_RESOURCES) {
            return fail("LIMIT_EXCEEDED", "too many resource files (max ${SkillLimits.MAX_RESOURCES})")
        }
        return SkillParseResult(
            skill = Skill(
                name = name,
                description = description,
                version = version,
                triggers = uniqueTriggers,
                whenToUse = whenToUse,
                instructions = body,
                resources = uniqueResources,
            ),
        )
    }

    fun manifestJson(skill: Skill): String = buildString {
        append("{\"name\":").append(SkillJson.quote(skill.name))
        append(",\"description\":").append(SkillJson.quote(skill.description))
        append(",\"version\":").append(SkillJson.quote(skill.version))
        append(",\"triggers\":").append(SkillJson.stringArray(skill.triggers))
        append(",\"when_to_use\":").append(SkillJson.quote(skill.whenToUse))
        append(",\"files\":").append(SkillJson.stringArray(skill.resources))
        append("}")
    }

    private fun fail(code: String, reason: String, hint: String = ""): SkillParseResult =
        SkillParseResult(error = SkillError(code, reason, hint))
}

/** Абстракция хранилища пакетов скиллов. */
interface SkillStorage {
    fun listNames(): List<String>
    fun exists(name: String): Boolean
    fun readManifest(name: String): String?
    fun readInstructions(name: String): String?
    fun listFiles(name: String): List<String>
    fun fileSize(name: String, relative: String): Long?
    fun readFile(name: String, relative: String): ByteArray?
    fun write(
        name: String,
        manifestJson: String,
        instructions: String,
        files: Map<String, ByteArray>,
    ): SkillError?
    fun delete(name: String): Boolean
}

/** Хранилище в filesDir приложения: <root>/<name>/{skill.json,SKILL.md,files/...}. */
class FileSkillStorage(private val root: File) : SkillStorage {
    override fun listNames(): List<String> {
        val dirs = root.listFiles() ?: return emptyList()
        return dirs.filter {
            it.isDirectory && SkillParser.isValidName(it.name) && !isSymlink(it)
        }
            .map { it.name }
            .sorted()
    }

    private fun isSymlink(file: File): Boolean =
        runCatching { java.nio.file.Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)

    override fun exists(name: String): Boolean {
        if (!SkillParser.isValidName(name)) return false
        val dir = SkillPaths.resolveSafe(root, name) ?: return false
        return dir.isDirectory
    }

    override fun readManifest(name: String): String? {
        val dir = skillDir(name) ?: return null
        val file = SkillPaths.resolveSafe(dir, SkillParser.MANIFEST_FILE) ?: return null
        if (!file.isFile || file.length() > SkillLimits.MAX_MANIFEST_BYTES.toLong()) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    override fun readInstructions(name: String): String? {
        val dir = skillDir(name) ?: return null
        val file = SkillPaths.resolveSafe(dir, SkillParser.INSTRUCTIONS_FILE) ?: return null
        if (!file.isFile || file.length() > SkillLimits.MAX_BODY_BYTES.toLong()) return null
        return runCatching { file.readText(Charsets.UTF_8).removePrefix("\uFEFF") }.getOrNull()
    }

    override fun listFiles(name: String): List<String> {
        val filesRoot = filesDir(name) ?: return emptyList()
        if (!filesRoot.isDirectory) return emptyList()
        val baseCanonical = runCatching { filesRoot.canonicalFile }.getOrNull() ?: return emptyList()
        val prefix = baseCanonical.path + File.separator
        val out = ArrayList<String>()
        val limit = SkillLimits.MAX_RESOURCES * 4
        val visited = HashSet<String>()
        visited.add(baseCanonical.path)
        fun walk(dir: File, relPrefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                if (out.size >= limit) return
                if (isSymlink(child)) continue
                val canonical = runCatching { child.canonicalFile }.getOrNull() ?: continue
                val inside = if (System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
                        .contains("win")
                ) {
                    canonical.path.startsWith(prefix, ignoreCase = true)
                } else {
                    canonical.path.startsWith(prefix)
                }
                if (!inside) continue
                val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                if (child.isDirectory) {
                    if (!visited.add(canonical.path)) continue
                    walk(canonical, rel)
                } else if (child.isFile) {
                    val safe = SkillPaths.sanitizeRelative(rel) ?: continue
                    out.add(safe)
                }
            }
        }
        walk(baseCanonical, "")
        return out.sorted()
    }

    override fun fileSize(name: String, relative: String): Long? {
        val filesRoot = filesDir(name) ?: return null
        val target = SkillPaths.resolveSafe(filesRoot, relative) ?: return null
        return if (target.isFile) target.length() else null
    }

    override fun readFile(name: String, relative: String): ByteArray? {
        val filesRoot = filesDir(name) ?: return null
        val target = SkillPaths.resolveSafe(filesRoot, relative) ?: return null
        if (!target.isFile) return null
        if (target.length() > SkillLimits.MAX_RESOURCE_BYTES.toLong()) return null
        return runCatching { target.readBytes() }.getOrNull()
    }

    override fun write(
        name: String,
        manifestJson: String,
        instructions: String,
        files: Map<String, ByteArray>,
    ): SkillError? {
        if (!SkillParser.isValidName(name)) {
            return SkillError("INVALID_MANIFEST", "invalid skill name '$name'")
        }
        try {
            if (!root.exists() && !root.mkdirs()) {
                return SkillError("IO_ERROR", "cannot create skills directory")
            }
            val rootCanonical = root.canonicalFile
            val target = File(rootCanonical, name)
            if (isSymlink(target)) {
                return SkillError("UNSAFE_PATH", "skill directory is a symlink")
            }
            if (target.parentFile?.canonicalFile != rootCanonical) {
                return SkillError("UNSAFE_PATH", "skill directory escapes storage root")
            }
            val targetCanonical = runCatching { target.canonicalFile }.getOrNull()
                ?: return SkillError("UNSAFE_PATH", "cannot resolve skill directory")
            if (targetCanonical.parentFile?.canonicalFile != rootCanonical) {
                return SkillError("UNSAFE_PATH", "skill directory is a symlink outside storage root")
            }
            val stamp = System.nanoTime()
            val tmp = File(rootCanonical, ".tmp-$name-$stamp")
            val backup = File(rootCanonical, ".bak-$name-$stamp")
            try {
                if (!tmp.mkdirs()) return SkillError("IO_ERROR", "cannot create temp skill directory")
                File(tmp, SkillParser.MANIFEST_FILE).writeText(manifestJson, Charsets.UTF_8)
                File(tmp, SkillParser.INSTRUCTIONS_FILE).writeText(instructions, Charsets.UTF_8)
                if (files.isNotEmpty()) {
                    val filesRoot = File(tmp, SkillParser.FILES_DIR)
                    if (!filesRoot.mkdirs()) {
                        return SkillError("IO_ERROR", "cannot create skill files directory")
                    }
                    for ((rel, data) in files) {
                        val dest = SkillPaths.resolveSafe(filesRoot, rel)
                            ?: return SkillError("UNSAFE_PATH", "unsafe resource path: ${rel.take(120)}")
                        dest.parentFile?.mkdirs()
                        dest.writeBytes(data)
                    }
                }
                if (target.exists()) {
                    if (!target.renameTo(backup)) {
                        return SkillError("IO_ERROR", "cannot replace existing skill")
                    }
                    if (!tmp.renameTo(target)) {
                        backup.renameTo(target)
                        return SkillError("IO_ERROR", "cannot install skill")
                    }
                    backup.deleteRecursively()
                } else if (!tmp.renameTo(target)) {
                    return SkillError("IO_ERROR", "cannot install skill")
                }
                return null
            } catch (e: IOException) {
                return SkillError("IO_ERROR", "failed to save skill: ${e.message}")
            } catch (e: SecurityException) {
                return SkillError("IO_ERROR", "failed to save skill: ${e.message}")
            } finally {
                if (tmp.exists()) tmp.deleteRecursively()
                if (backup.exists() && !target.exists()) backup.renameTo(target)
            }
        } catch (e: IOException) {
            return SkillError("IO_ERROR", "failed to save skill: ${e.message}")
        }
    }

    override fun delete(name: String): Boolean {
        val dir = skillDir(name) ?: return false
        if (!dir.exists()) return false
        return dir.deleteRecursively()
    }

    private fun skillDir(name: String): File? {
        if (!SkillParser.isValidName(name)) return null
        val lexical = File(root, name)
        if (isSymlink(lexical)) return null
        val resolved = SkillPaths.resolveSafe(root, name) ?: return null
        if (resolved.name != name) return null
        return resolved.takeIf { it.isDirectory }
    }

    private fun filesDir(name: String): File? {
        val dir = skillDir(name) ?: return null
        val files = File(dir, SkillParser.FILES_DIR)
        if (isSymlink(files)) return null
        return if (files.isDirectory) files else null
    }
}

/** Хранилище в памяти (тесты, предпросмотр). */
class MemorySkillStorage : SkillStorage {
    private data class Stored(
        val manifest: String,
        val instructions: String,
        val files: Map<String, ByteArray>,
    )

    private val items = LinkedHashMap<String, Stored>()

    override fun listNames(): List<String> = items.keys.sorted()

    override fun exists(name: String): Boolean = items.containsKey(name)

    override fun readManifest(name: String): String? = items[name]?.manifest

    override fun readInstructions(name: String): String? = items[name]?.instructions

    override fun listFiles(name: String): List<String> = items[name]?.files?.keys?.sorted() ?: emptyList()

    override fun fileSize(name: String, relative: String): Long? {
        val safe = SkillPaths.sanitizeRelative(relative) ?: return null
        return items[name]?.files?.get(safe)?.size?.toLong()
    }

    override fun readFile(name: String, relative: String): ByteArray? {
        val safe = SkillPaths.sanitizeRelative(relative) ?: return null
        return items[name]?.files?.get(safe)
    }

    override fun write(
        name: String,
        manifestJson: String,
        instructions: String,
        files: Map<String, ByteArray>,
    ): SkillError? {
        if (!SkillParser.isValidName(name)) {
            return SkillError("INVALID_MANIFEST", "invalid skill name '$name'")
        }
        val clean = LinkedHashMap<String, ByteArray>()
        for ((rel, data) in files) {
            val safe = SkillPaths.sanitizeRelative(rel)
                ?: return SkillError("UNSAFE_PATH", "unsafe resource path: ${rel.take(120)}")
            if (data.size > SkillLimits.MAX_RESOURCE_BYTES) {
                return SkillError("LIMIT_EXCEEDED", "resource is too large: $safe")
            }
            clean[safe] = data
        }
        items[name] = Stored(manifestJson, instructions, clean)
        return null
    }

    override fun delete(name: String): Boolean = items.remove(name) != null
}

object SkillUrlPolicy {
    fun validate(url: String, allowPrivateHosts: Boolean = false): SkillError? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return SkillError("INVALID_PARAMS", "missing URL", "Pass an http(s) URL of a skill archive.")
        }
        if (trimmed.length > SkillLimits.MAX_URL_LENGTH) {
            return SkillError("LIMIT_EXCEEDED", "URL is longer than ${SkillLimits.MAX_URL_LENGTH} chars")
        }
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return SkillError("INVALID_PARAMS", "malformed URL")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return SkillError(
                "INVALID_PARAMS",
                "unsupported URL scheme '${uri.scheme ?: ""}'",
                "Only http:// and https:// URLs are allowed.",
            )
        }
        if (uri.userInfo != null) {
            return SkillError("INVALID_PARAMS", "credentials in URL are not allowed")
        }
        val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty()) {
            return SkillError("INVALID_PARAMS", "URL has no host")
        }
        // Android network security config blocks cleartext for non-loopback hosts.
        if (scheme == "http" && !allowPrivateHosts) {
            return SkillError(
                "URL_BLOCKED",
                "cleartext http is not allowed for skill downloads",
                "Use an https:// URL for the skill package.",
            )
        }
        if (scheme == "http" && !isLoopbackHost(host)) {
            return SkillError(
                "URL_BLOCKED",
                "cleartext http is allowed only for loopback hosts",
                "Use an https:// URL or a localhost URL.",
            )
        }
        if (!allowPrivateHosts && isPrivateHost(host)) {
            return SkillError(
                "URL_BLOCKED",
                "private or loopback host is blocked: $host",
                "Host the skill package on a public http(s) URL.",
            )
        }
        return null
    }

    private fun isLoopbackHost(host: String): Boolean {
        val h = host.removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
        if (h == "localhost" || h.endsWith(".localhost")) return true
        return runCatching { java.net.InetAddress.getByName(h).isLoopbackAddress }.getOrDefault(false)
    }

    private fun isPrivateHost(host: String): Boolean {
        val h = host.removePrefix("[").removeSuffix("]")
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        // Резолвим все адреса (включая 2130706433, 0x7f000001, IPv4-mapped IPv6):
        // нечисловые/неканонические формы и DNS-ребиндинг не должны обходить запрет.
        val addresses = try {
            java.net.InetAddress.getAllByName(h)
        } catch (_: Exception) {
            return true
        }
        if (addresses.isEmpty()) return true
        return addresses.any { isPrivateAddress(it) }
    }

    internal fun isPrivateAddress(address: java.net.InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress ||
            address.isLinkLocalAddress || address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            if (a == 0 || a == 10 || a == 127) return true
            if (a == 169 && b == 254) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
            if (a == 100 && b in 64..127) return true
            if (a == 198 && (b == 18 || b == 19)) return true
            if (a >= 240) return true
            return false
        }
        if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xff
            // NAT64 64:ff9b::/96 и local-use 64:ff9b:1::/48; прочие раскладки — блокируем.
            if (b0 == 0x00 && (bytes[1].toInt() and 0xff) == 0x64 &&
                (bytes[2].toInt() and 0xff) == 0xff && (bytes[3].toInt() and 0xff) == 0x9b
            ) {
                val tailZero = (4 until 12).all { bytes[it].toInt() == 0 }
                if (tailZero) {
                    val v4 = java.net.InetAddress.getByAddress(bytes.copyOfRange(12, 16))
                    return isPrivateAddress(v4)
                }
                if (bytes[4].toInt() == 0 && (bytes[5].toInt() and 0xff) == 0x01) {
                    val v4 = java.net.InetAddress.getByAddress(
                        byteArrayOf(bytes[6], bytes[7], bytes[9], bytes[10]),
                    )
                    return isPrivateAddress(v4)
                }
                return true
            }
            // IPv4-translated ::ffff:0:a.b.c.d
            if ((0 until 8).all { bytes[it].toInt() == 0 } &&
                (bytes[8].toInt() and 0xff) == 0xff && (bytes[9].toInt() and 0xff) == 0xff &&
                bytes[10].toInt() == 0 && bytes[11].toInt() == 0
            ) {
                val v4 = java.net.InetAddress.getByAddress(bytes.copyOfRange(12, 16))
                return isPrivateAddress(v4)
            }
            if (b0 == 0x20 && (bytes[1].toInt() and 0xff) == 0x02) {
                val v4 = java.net.InetAddress.getByAddress(bytes.copyOfRange(2, 6))
                return isPrivateAddress(v4)
            }
            if (b0 == 0x20 && (bytes[1].toInt() and 0xff) == 0x01 &&
                bytes[2].toInt() == 0 && bytes[3].toInt() == 0
            ) return true
            if ((b0 and 0xfe) == 0xfc) return true
            if (b0 == 0xfe && (bytes[1].toInt() and 0xc0) == 0x80) return true
            // IPv4-mapped (::ffff:a.b.c.d)
            val prefixZero = bytes.copyOfRange(0, 10).all { it.toInt() == 0 }
            if (prefixZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0) return true
            val mapped = prefixZero &&
                (bytes[10].toInt() and 0xff) == 0xff &&
                (bytes[11].toInt() and 0xff) == 0xff
            if (mapped) {
                val a = bytes[12].toInt() and 0xff
                val b = bytes[13].toInt() and 0xff
                if (a == 0 || a == 10 || a == 127) return true
                if (a == 169 && b == 254) return true
                if (a == 172 && b in 16..31) return true
                if (a == 192 && b == 168) return true
                if (a == 100 && b in 64..127) return true
                if (a == 198 && (b == 18 || b == 19)) return true
                if (a >= 240) return true
            }
            return false
        }
        return true
    }
}

/** Простой HTTP-загрузчик для Android/JVM (без внешних зависимостей). */
object HttpSkillDownloader : SkillDownloader {
    override fun download(url: String, maxBytes: Int): ByteArray =
        downloadInternal(url, maxBytes, allowPrivateHosts = false)

    internal fun downloadInternal(
        url: String,
        maxBytes: Int,
        allowPrivateHosts: Boolean,
    ): ByteArray {
        val client = okhttp3.OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    val resolved = okhttp3.Dns.SYSTEM.lookup(hostname)
                    if (resolved.isEmpty() ||
                        (!allowPrivateHosts && resolved.any { SkillUrlPolicy.isPrivateAddress(it) })
                    ) {
                        throw java.net.UnknownHostException("blocked host: $hostname")
                    }
                    return resolved
                }
            })
            .build()
        var current = url
        repeat(4) {
            SkillUrlPolicy.validate(current, allowPrivateHosts)?.let { throw IOException(it.reason) }
            val request = okhttp3.Request.Builder()
                .url(current)
                .header("User-Agent", "LLDroid-Skills/1.0")
                .build()
            client.newCall(request).execute().use { response ->
                val code = response.code
                if (code in 300..399) {
                    val location = response.header("Location")
                        ?: throw IOException("redirect without Location header")
                    val next = response.request.url.resolve(location)?.toString()
                        ?: throw IOException("invalid redirect URL")
                    SkillUrlPolicy.validate(next, allowPrivateHosts)?.let {
                        throw IOException("redirect blocked: ${it.reason}")
                    }
                    current = next
                    return@repeat
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                val body = response.body ?: throw IOException("empty response")
                if (body.contentLength() > maxBytes) {
                    throw SkillLimitException("response is larger than $maxBytes bytes")
                }
                val out = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) {
                            throw SkillLimitException("response is larger than $maxBytes bytes")
                        }
                        out.write(buf, 0, n)
                    }
                }
                return out.toByteArray()
            }
        }
        throw IOException("too many redirects")
    }
}

class SkillsRepository(
    private val storage: SkillStorage,
    private val maxSkills: Int = SkillLimits.MAX_SKILLS,
) {
    fun scan(): SkillScanResult {
        val skills = ArrayList<Skill>()
        val errors = ArrayList<SkillScanIssue>()
        for (name in storage.listNames()) {
            val manifest = storage.readManifest(name)
            if (manifest == null) {
                errors.add(
                    SkillScanIssue(
                        name,
                        SkillError("INVALID_MANIFEST", "skill.json is missing or unreadable"),
                    ),
                )
                continue
            }
            val body = storage.readInstructions(name)
            if (body == null) {
                errors.add(
                    SkillScanIssue(
                        name,
                        SkillError("INVALID_MANIFEST", "SKILL.md is missing or unreadable"),
                    ),
                )
                continue
            }
            val files = storage.listFiles(name).toSet()
            val parsed = SkillParser.parseManifest(manifest, body, files)
            val skill = parsed.skill
            if (skill == null || parsed.error != null) {
                errors.add(
                    SkillScanIssue(
                        name,
                        parsed.error ?: SkillError("INVALID_MANIFEST", "cannot parse skill"),
                    ),
                )
                continue
            }
            if (skill.name != name) {
                errors.add(
                    SkillScanIssue(
                        name,
                        SkillError(
                            "INVALID_MANIFEST",
                            "manifest name '${skill.name}' does not match folder '$name'",
                        ),
                    ),
                )
                continue
            }
            skills.add(skill)
        }
        return SkillScanResult(skills.sortedBy { it.name }, errors)
    }

    fun list(): List<Skill> = scan().skills

    fun get(name: String?): Skill? {
        val key = name?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (!SkillParser.isValidName(key)) return null
        return list().firstOrNull { it.name == key }
    }

    fun search(query: String, limit: Int = 5): List<Skill> {
        val skills = list()
        if (skills.isEmpty()) return emptyList()
        val tokens = tokenize(query)
        val max = limit.coerceIn(1, 50)
        if (tokens.isEmpty()) return skills.take(max)
        val scored = ArrayList<Pair<Skill, Int>>()
        for (skill in skills) {
            val name = skill.name.lowercase(Locale.ROOT)
            val desc = skill.description.lowercase(Locale.ROOT)
            val whenText = skill.whenToUse.lowercase(Locale.ROOT)
            val triggers = skill.triggers.map { it.lowercase(Locale.ROOT) }
            var score = 0
            for (token in tokens) {
                if (name == token) score += 100
                if (name.contains(token)) score += 30
                if (desc.contains(token)) score += 20
                if (triggers.any { it == token }) score += 25
                if (triggers.any { it.contains(token) }) score += 12
                if (whenText.contains(token)) score += 8
            }
            if (score > 0) scored.add(skill to score)
        }
        return scored
            .sortedWith(compareByDescending<Pair<Skill, Int>> { it.second }.thenBy { it.first.name })
            .take(max)
            .map { it.first }
    }

    /** Компактный индекс скиллов для system prompt. */
    fun index(maxChars: Int = SkillLimits.MAX_PROMPT_CHARS): String {
        // При ограниченном бюджете сначала показываем скиллы с триггерами/условием,
        // затем остальные по имени: так важные скиллы не вытесняются короткими.
        val ordered = list().sortedWith(
            compareByDescending<Skill> { it.triggers.isNotEmpty() || it.whenToUse.isNotBlank() }
                .thenBy { it.name },
        )
        return buildIndex(ordered, maxChars)
    }

    /** Индекс, где скиллы, подходящие к задаче, идут первыми. */
    fun indexForTask(task: String, maxChars: Int = SkillLimits.MAX_PROMPT_CHARS): String {
        val all = list()
        if (all.isEmpty()) return ""
        val matched = search(task, all.size).map { it.name }.toSet()
        val ordered = all.filter { it.name in matched } + all.filter { it.name !in matched }
        return buildIndex(ordered, maxChars)
    }

    private fun buildIndex(skills: List<Skill>, maxChars: Int): String {
        if (skills.isEmpty() || maxChars <= 0) return ""
        val header =
            "Skills (local packages; call skill {\"name\":...} to load full instructions):"
        if (header.length >= maxChars) return header.take(maxChars)
        val sb = StringBuilder(header)
        for (skill in skills) {
            val desc = skill.description.replace(Regex("\\s+"), " ").trim()
                .take(SkillLimits.MAX_INDEX_DESCRIPTION)
            val triggers = skill.triggers.take(6).joinToString(", ")
            val whenText = skill.whenToUse.replace(Regex("\\s+"), " ").trim().take(80)
            val extra = buildString {
                if (triggers.isNotEmpty()) append(" triggers: ").append(triggers)
                if (whenText.isNotEmpty()) append(" when: ").append(whenText)
            }
            val line = "\n- ${skill.name} v${skill.version}: $desc$extra"
                .take(SkillLimits.MAX_INDEX_LINE)
            if (sb.length + line.length > maxChars) break
            sb.append(line)
        }
        return sb.toString()
    }

    fun add(
        skill: Skill,
        files: Map<String, ByteArray> = emptyMap(),
        overwrite: Boolean = false,
    ): SkillImportResult {
        if (files.size > SkillLimits.MAX_RESOURCES) {
            return err("LIMIT_EXCEEDED", "too many resource files (max ${SkillLimits.MAX_RESOURCES})")
        }
        val normalizedFiles = LinkedHashMap<String, ByteArray>()
        var total = 0L
        for ((rawPath, data) in files) {
            val safe = SkillPaths.sanitizeRelative(rawPath)
                ?: return err("UNSAFE_PATH", "unsafe resource path: ${rawPath.take(120)}")
            if (normalizedFiles.containsKey(safe)) {
                return err("INVALID_MANIFEST", "duplicate resource path: $safe")
            }
            if (data.size > SkillLimits.MAX_RESOURCE_BYTES) {
                return err(
                    "LIMIT_EXCEEDED",
                    "resource '$safe' is larger than ${SkillLimits.MAX_RESOURCE_BYTES} bytes",
                )
            }
            total += data.size
            if (total > SkillLimits.MAX_PACKAGE_BYTES) {
                return err(
                    "LIMIT_EXCEEDED",
                    "total resources exceed ${SkillLimits.MAX_PACKAGE_BYTES} bytes",
                )
            }
            normalizedFiles[safe] = data
        }

        var candidate = skill
        if (skill.resources.isNotEmpty()) {
            val declared = ArrayList<String>()
            for (r in skill.resources) {
                val safe = SkillPaths.sanitizeRelative(r)
                    ?: return err("UNSAFE_PATH", "unsafe resource path: ${r.take(120)}")
                if (!normalizedFiles.containsKey(safe)) {
                    return err("INVALID_MANIFEST", "resource not found in package: $safe")
                }
                declared.add(safe)
            }
            candidate = skill.copy(resources = declared)
        } else if (normalizedFiles.isNotEmpty()) {
            candidate = skill.copy(resources = normalizedFiles.keys.toList())
        }

        val validated = SkillParser.validateSkill(candidate)
        val clean = validated.skill
        if (clean == null || validated.error != null) {
            return SkillImportResult(error = validated.error)
        }
        if (!overwrite && storage.exists(clean.name)) {
            return err(
                "ALREADY_EXISTS",
                "skill '${clean.name}' is already installed",
                "Pass overwrite=true or delete the existing skill first.",
            )
        }
        if (!storage.exists(clean.name) && storage.listNames().size >= maxSkills) {
            return err("LIMIT_EXCEEDED", "too many installed skills (max $maxSkills)")
        }
        val kept = LinkedHashMap<String, ByteArray>()
        for (r in clean.resources) {
            normalizedFiles[r]?.let { kept[r] = it }
        }
        val manifest = SkillParser.manifestJson(clean)
        val writeError = storage.write(clean.name, manifest, clean.instructions, kept)
        if (writeError != null) return SkillImportResult(error = writeError)
        return SkillImportResult(skill = clean)
    }

    fun importPackage(
        bytes: ByteArray,
        filename: String? = null,
        overwrite: Boolean = false,
    ): SkillImportResult {
        if (bytes.isEmpty()) return err("INVALID_MANIFEST", "package is empty")
        if (bytes.size > SkillLimits.MAX_PACKAGE_BYTES) {
            return err(
                "LIMIT_EXCEEDED",
                "package is larger than ${SkillLimits.MAX_PACKAGE_BYTES} bytes",
            )
        }
        val lowerName = filename?.lowercase(Locale.ROOT).orEmpty()
        val isZipMagic = bytes.size >= 4 && bytes[0] == 'P'.code.toByte() &&
            bytes[1] == 'K'.code.toByte() && (
            (bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) ||
                (bytes[2] == 5.toByte() && bytes[3] == 6.toByte())
            )
        return try {
            when {
                isZipMagic || lowerName.endsWith(".zip") -> {
                    if (!isZipMagic) {
                        return err("UNSUPPORTED_FORMAT", "file is not a valid zip archive")
                    }
                    importZip(bytes, overwrite)
                }
                lowerName.endsWith(".json") ->
                    importJsonManifest(bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF"), overwrite)
                else -> {
                    val text = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
                    if (text.startsWith("{") && !lowerName.endsWith(".md")) {
                        importJsonManifest(text, overwrite)
                    } else {
                        importMarkdown(bytes.toString(Charsets.UTF_8), overwrite)
                    }
                }
            }
        } catch (f: ImportFailure) {
            SkillImportResult(error = f.error)
        } catch (e: IOException) {
            SkillImportResult(error = SkillError("IO_ERROR", "failed to read package: ${e.message}"))
        } catch (e: SecurityException) {
            SkillImportResult(error = SkillError("IO_ERROR", "failed to read package: ${e.message}"))
        }
    }

    fun importFromFile(file: File, overwrite: Boolean = false): SkillImportResult {
        if (!file.isFile) {
            return err("NOT_FOUND", "file not found: ${file.name}")
        }
        if (file.length() > SkillLimits.MAX_PACKAGE_BYTES.toLong()) {
            return err(
                "LIMIT_EXCEEDED",
                "file is larger than ${SkillLimits.MAX_PACKAGE_BYTES} bytes",
            )
        }
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            return err("IO_ERROR", "cannot read file: ${e.message}")
        } catch (e: SecurityException) {
            return err("IO_ERROR", "cannot read file: ${e.message}")
        }
        if (bytes.size > SkillLimits.MAX_PACKAGE_BYTES) {
            return err(
                "LIMIT_EXCEEDED",
                "file is larger than ${SkillLimits.MAX_PACKAGE_BYTES} bytes",
            )
        }
        return importPackage(bytes, file.name, overwrite)
    }

    fun importFromUrl(
        url: String,
        downloader: SkillDownloader = HttpSkillDownloader,
        overwrite: Boolean = false,
        allowPrivateHosts: Boolean = false,
    ): SkillImportResult {
        val check = SkillUrlPolicy.validate(url, allowPrivateHosts)
        if (check != null) return SkillImportResult(error = check)
        val bytes = try {
            if (downloader === HttpSkillDownloader) {
                HttpSkillDownloader.downloadInternal(
                    url.trim(),
                    SkillLimits.MAX_PACKAGE_BYTES,
                    allowPrivateHosts,
                )
            } else {
                downloader.download(url.trim(), SkillLimits.MAX_PACKAGE_BYTES)
            }
        } catch (e: SkillLimitException) {
            return err(
                "LIMIT_EXCEEDED",
                e.message ?: "download is larger than ${SkillLimits.MAX_PACKAGE_BYTES} bytes",
            )
        } catch (e: IOException) {
            return err("IO_ERROR", "download failed: ${e.message}", retryable = true)
        } catch (e: Exception) {
            return err("IO_ERROR", "download failed: ${e.message}", retryable = true)
        }
        if (bytes.size > SkillLimits.MAX_PACKAGE_BYTES) {
            return err(
                "LIMIT_EXCEEDED",
                "downloaded package is larger than ${SkillLimits.MAX_PACKAGE_BYTES} bytes",
            )
        }
        val filename = runCatching { URI(url.trim()).path }
            .getOrNull()
            ?.trimEnd('/')
            ?.substringAfterLast('/')
            ?.take(120)
        return importPackage(bytes, filename, overwrite)
    }

    fun delete(name: String): Boolean {
        val key = name.trim().lowercase(Locale.ROOT)
        if (!SkillParser.isValidName(key)) return false
        return storage.delete(key)
    }

    /** Инструмент skill(name): загружает инструкции скилла с лимитом размера. */
    fun toolCall(name: String?, maxChars: Int = SkillLimits.MAX_TOOL_CHARS): SkillToolResult {
        val wanted = name?.trim().orEmpty()
        if (wanted.isEmpty()) {
            return SkillToolResult(
                false,
                toolError(
                    "INVALID_PARAMS",
                    "missing skill name",
                    "Pass {\"name\":\"<skill>\"}. Available skills: " + availableNamesHint(),
                ),
            )
        }
        val skill = get(wanted)
            ?: return SkillToolResult(
                false,
                toolError(
                    "SKILL_NOT_FOUND",
                    "Unknown skill '${wanted.take(80)}'.",
                    notFoundHint(),
                ),
            )
        val limit = maxChars.coerceIn(1, SkillLimits.MAX_TOOL_CHARS)
        val truncated = skill.instructions.length > limit
        val content = if (truncated) skill.instructions.take(limit) else skill.instructions
        val sb = StringBuilder()
        sb.append("{\"ok\":true,\"name\":").append(SkillJson.quote(skill.name))
        sb.append(",\"version\":").append(SkillJson.quote(skill.version))
        sb.append(",\"description\":").append(SkillJson.quote(skill.description))
        if (skill.whenToUse.isNotBlank()) {
            sb.append(",\"when_to_use\":").append(SkillJson.quote(skill.whenToUse))
        }
        if (skill.triggers.isNotEmpty()) {
            sb.append(",\"triggers\":").append(SkillJson.stringArray(skill.triggers))
        }
        sb.append(",\"content\":").append(SkillJson.quote(content))
        sb.append(",\"truncated\":").append(truncated)
        sb.append(",\"files\":").append(SkillJson.stringArray(skill.resources))
        sb.append("}")
        return SkillToolResult(true, sb.toString())
    }

    /** Инструмент skill_file(name, file): читает ресурс скилла с лимитом размера. */
    fun toolReadFile(
        name: String?,
        file: String?,
        maxChars: Int = SkillLimits.MAX_TOOL_CHARS,
    ): SkillToolResult {
        val wanted = name?.trim().orEmpty()
        val rawFile = file?.trim().orEmpty()
        if (wanted.isEmpty() || rawFile.isEmpty()) {
            return SkillToolResult(
                false,
                toolError(
                    "INVALID_PARAMS",
                    "missing skill name or file",
                    "Pass {\"name\":\"<skill>\",\"file\":\"<relative path>\"}.",
                ),
            )
        }
        val skill = get(wanted)
            ?: return SkillToolResult(
                false,
                toolError("SKILL_NOT_FOUND", "Unknown skill '${wanted.take(80)}'.", notFoundHint()),
            )
        val safe = SkillPaths.sanitizeRelative(rawFile)
            ?: return SkillToolResult(
                false,
                toolError(
                    "UNSAFE_PATH",
                    "unsafe file path '${rawFile.take(120)}'",
                    "Use a relative path listed in skill.files, e.g. scripts/setup.sh.",
                ),
            )
        if (safe !in skill.resources) {
            return SkillToolResult(
                false,
                toolError(
                    "FILE_NOT_FOUND",
                    "Skill '${skill.name}' has no resource '$safe'.",
                    if (skill.resources.isEmpty()) "This skill has no resource files."
                    else "Available files: " + skill.resources.take(20).joinToString(", "),
                ),
            )
        }
        val size = storage.fileSize(skill.name, safe)
        if (size == null) {
            return SkillToolResult(
                false,
                toolError("FILE_NOT_FOUND", "Resource '$safe' is missing on disk."),
            )
        }
        if (size > SkillLimits.MAX_RESOURCE_BYTES) {
            return SkillToolResult(
                false,
                toolError(
                    "LIMIT_EXCEEDED",
                    "file '$safe' is larger than ${SkillLimits.MAX_RESOURCE_BYTES} bytes",
                ),
            )
        }
        val data = storage.readFile(skill.name, safe)
            ?: return SkillToolResult(
                false,
                toolError("FILE_NOT_FOUND", "Resource '$safe' is unreadable."),
            )
        if (isBinary(data)) {
            return SkillToolResult(
                false,
                toolError(
                    "UNSUPPORTED_FORMAT",
                    "file '$safe' looks binary",
                    "Only text resources can be read with skill_file.",
                ),
            )
        }
        val full = data.toString(Charsets.UTF_8)
        val limit = maxChars.coerceIn(1, SkillLimits.MAX_TOOL_CHARS)
        val truncated = full.length > limit
        val content = if (truncated) full.take(limit) else full
        val sb = StringBuilder()
        sb.append("{\"ok\":true,\"name\":").append(SkillJson.quote(skill.name))
        sb.append(",\"file\":").append(SkillJson.quote(safe))
        sb.append(",\"bytes\":").append(data.size)
        sb.append(",\"content\":").append(SkillJson.quote(content))
        sb.append(",\"truncated\":").append(truncated)
        sb.append("}")
        return SkillToolResult(true, sb.toString())
    }

    private fun importZip(bytes: ByteArray, overwrite: Boolean): SkillImportResult {
        val entries = readZipEntries(bytes)
        val manifestPath = when {
            entries.containsKey(SkillParser.MANIFEST_FILE) -> SkillParser.MANIFEST_FILE
            else -> entries.keys.firstOrNull {
                it.endsWith("/${SkillParser.MANIFEST_FILE}") && it.count { c -> c == '/' } == 1
            }
        }
        val instructionsPath = when {
            entries.containsKey(SkillParser.INSTRUCTIONS_FILE) -> SkillParser.INSTRUCTIONS_FILE
            else -> entries.keys.firstOrNull {
                it.endsWith("/${SkillParser.INSTRUCTIONS_FILE}") && it.count { c -> c == '/' } == 1
            }
        }
        if (manifestPath == null && instructionsPath == null) {
            return err(
                "INVALID_MANIFEST",
                "archive has no SKILL.md or skill.json",
                "Zip SKILL.md (with JSON front matter) or skill.json + SKILL.md.",
            )
        }
        val source = manifestPath ?: instructionsPath!!
        val prefix = if (source.contains('/')) source.substringBefore('/') + "/" else ""
        val expectedParent = prefix.removeSuffix("/")
        if (manifestPath != null && manifestPath.substringBeforeLast('/', "") != expectedParent) {
            return err("INVALID_MANIFEST", "skill.json and SKILL.md must be in the same folder")
        }
        if (instructionsPath != null && instructionsPath.substringBeforeLast('/', "") !=
            expectedParent
        ) {
            return err("INVALID_MANIFEST", "skill.json and SKILL.md must be in the same folder")
        }

        val resources = LinkedHashMap<String, ByteArray>()
        for ((path, data) in entries) {
            if (path == manifestPath || path == instructionsPath) continue
            if (prefix.isNotEmpty() && !path.startsWith(prefix)) {
                return err(
                    "INVALID_MANIFEST",
                    "package contains files outside the skill folder: ${path.take(120)}",
                )
            }
            val rel = path.removePrefix(prefix)
            val safe = SkillPaths.sanitizeRelative(rel)
                ?: return err("UNSAFE_PATH", "unsafe path in archive: ${path.take(120)}")
            if (safe.startsWith("__MACOSX/")) continue
            if (resources.size >= SkillLimits.MAX_RESOURCES) {
                return err(
                    "LIMIT_EXCEEDED",
                    "too many resource files (max ${SkillLimits.MAX_RESOURCES})",
                )
            }
            if (data.size > SkillLimits.MAX_RESOURCE_BYTES) {
                return err(
                    "LIMIT_EXCEEDED",
                    "resource '$safe' is larger than ${SkillLimits.MAX_RESOURCE_BYTES} bytes",
                )
            }
            resources[safe] = data
        }

        val parsed: SkillParseResult
        if (manifestPath != null) {
            val manifestText = entries.getValue(manifestPath).toString(Charsets.UTF_8)
                .removePrefix("\uFEFF")
            var body: String? = null
            if (instructionsPath != null) {
                val md = entries.getValue(instructionsPath).toString(Charsets.UTF_8)
                val split = SkillParser.splitFrontMatter(md)
                body = (split?.second ?: md.trim()).removePrefix("\uFEFF")
            }
            parsed = SkillParser.parseManifest(manifestText, body, resources.keys.toSet())
        } else {
            val md = entries.getValue(instructionsPath!!).toString(Charsets.UTF_8)
                .removePrefix("\uFEFF")
            val split = SkillParser.splitFrontMatter(md)
                ?: return err(
                    "INVALID_MANIFEST",
                    "SKILL.md has no JSON front matter (expected --- ... ---)",
                    "Or add a separate skill.json manifest next to SKILL.md.",
                )
            parsed = SkillParser.parseManifest(split.first, split.second, resources.keys.toSet())
        }
        val skill = parsed.skill
        if (skill == null || parsed.error != null) return SkillImportResult(error = parsed.error)
        return add(skill, resources, overwrite)
    }

    private fun importMarkdown(text: String, overwrite: Boolean): SkillImportResult {
        val split = SkillParser.splitFrontMatter(text)
            ?: return err(
                "INVALID_MANIFEST",
                "SKILL.md has no JSON front matter (expected --- ... ---)",
                "Start the file with ---, a JSON manifest, and a closing --- line.",
            )
        val parsed = SkillParser.parseManifest(split.first, split.second, emptySet())
        val skill = parsed.skill
        if (skill == null || parsed.error != null) return SkillImportResult(error = parsed.error)
        return add(skill, emptyMap(), overwrite)
    }

    private fun importJsonManifest(text: String, overwrite: Boolean): SkillImportResult {
        val parsed = SkillParser.parseManifest(text, null, emptySet())
        val skill = parsed.skill
        if (skill == null || parsed.error != null) return SkillImportResult(error = parsed.error)
        return add(skill, emptyMap(), overwrite)
    }

    private fun readZipEntries(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        var count = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                count++
                if (count > SkillLimits.MAX_PACKAGE_ENTRIES) {
                    fail("LIMIT_EXCEEDED", "package has too many entries (max ${SkillLimits.MAX_PACKAGE_ENTRIES})")
                }
                var rawName = entry.name.replace('\\', '/')
                if (entry.isDirectory || rawName.endsWith("/")) continue
                while (rawName.startsWith("./")) rawName = rawName.substring(2)
                if (rawName.startsWith("__MACOSX/") || rawName == ".DS_Store" ||
                    rawName.endsWith("/.DS_Store")
                ) {
                    continue
                }
                val safe = SkillPaths.sanitizeRelative(rawName)
                    ?: fail("UNSAFE_PATH", "unsafe path in archive: ${entry.name.take(120)}")
                if (entries.containsKey(safe)) {
                    fail("INVALID_MANIFEST", "duplicate file in archive: $safe")
                }
                val remaining = SkillLimits.MAX_PACKAGE_BYTES - total
                if (remaining <= 0) {
                    fail("LIMIT_EXCEEDED", "package is larger than ${SkillLimits.MAX_PACKAGE_BYTES} bytes")
                }
                val cap = minOf(SkillLimits.MAX_RESOURCE_BYTES.toLong(), remaining).toInt()
                val data = readEntryLimited(zis, cap)
                    ?: fail(
                        "LIMIT_EXCEEDED",
                        "archive entry exceeds the size limit or package is too large",
                    )
                total += data.size
                entries[safe] = data
            }
        }
        if (entries.isEmpty()) fail("INVALID_MANIFEST", "archive is empty")
        return entries
    }

    private fun readEntryLimited(input: ZipInputStream, limit: Int): ByteArray? {
        if (limit < 0) return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun isBinary(data: ByteArray): Boolean {
        val limit = minOf(data.size, 1024)
        for (i in 0 until limit) {
            if (data[i] == 0.toByte()) return true
        }
        return false
    }

    private fun tokenize(query: String): List<String> =
        Regex("[\\p{L}\\p{N}]+")
            .findAll(query.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= 2 }
            .distinct()
            .take(12)
            .toList()

    private fun availableNamesHint(): String {
        val names = list().map { it.name }
        return if (names.isEmpty()) "(none installed)" else names.take(30).joinToString(", ")
    }

    private fun notFoundHint(): String {
        val names = list().map { it.name }
        return if (names.isEmpty()) "No skills are installed."
        else "Available skills: " + names.take(30).joinToString(", ")
    }

    private fun toolError(
        code: String,
        reason: String,
        hint: String = "",
        retryable: Boolean = false,
    ): String {
        val error = SkillError(code, reason, hint, retryable)
        return "{\"ok\":false,\"error\":${error.toJson()}}"
    }

    private fun err(
        code: String,
        reason: String,
        hint: String = "",
        retryable: Boolean = false,
    ): SkillImportResult = SkillImportResult(error = SkillError(code, reason, hint, retryable))

    private class ImportFailure(val error: SkillError) : Exception(error.reason)

    private fun fail(code: String, reason: String): Nothing =
        throw ImportFailure(SkillError(code, reason))
}

/** Экранные модели для будущего UI скиллов (без Compose-зависимостей). */
data class SkillRowUi(
    val name: String,
    val description: String,
    val version: String,
    val triggers: List<String>,
    val fileCount: Int,
    val bodyChars: Int,
)

data class SkillsUiState(
    val rows: List<SkillRowUi>,
    val errors: List<String>,
    val query: String = "",
    val index: String = "",
)

fun SkillsRepository.uiState(query: String = ""): SkillsUiState {
    val scan = scan()
    val selected = if (query.isBlank()) scan.skills else search(query, 50)
    return SkillsUiState(
        rows = selected.map {
            SkillRowUi(
                name = it.name,
                description = it.description,
                version = it.version,
                triggers = it.triggers,
                fileCount = it.resources.size,
                bodyChars = it.instructions.length,
            )
        },
        errors = scan.errors.map { "${it.name}: ${it.error.reason}" },
        query = query,
        index = index(),
    )
}
