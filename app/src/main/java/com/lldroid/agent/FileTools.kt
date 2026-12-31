package com.lldroid.agent

import android.os.Environment
import com.lldroid.agent.debian.DebianPaths
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Файловые инструменты агента. Работают только внутри приватного каталога
 * приложения и общего хранилища (/sdcard, /storage/emulated/0).
 */
object FileTools {
    private const val MAX_WRITE_CHARS = 1_000_000
    private const val MAX_READ_BYTES = 4_000_000L

    fun list(
        path: String,
        recursive: Boolean = false,
        maxEntries: Int = 500,
        glob: String? = null,
    ): String {
        val dir = resolve(path)
        if (dir == null) return "ERROR: Path is not allowed: $path"
        if (!dir.exists()) return "ERROR: Path does not exist: $path"
        if (!dir.isDirectory) return "ERROR: Not a directory: $path"
        val limit = maxEntries.coerceIn(1, 2000)
        val matcher = glob?.takeIf { it.isNotBlank() }?.let { compileGlob(it) }
        val lines = mutableListOf<String>()
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        fun matches(child: File): Boolean {
            val m = matcher ?: return true
            val relative = child.relativeTo(dir).path.replace('\\', '/')
            return m.matches(child.name) || m.matches(relative)
        }
        if (recursive) {
            val rootCanon = dir.canonicalFile
            val visited = HashSet<String>()
            visited.add(rootCanon.path)
            val queue = ArrayDeque<File>()
            queue.add(dir)
            while (queue.isNotEmpty() && lines.size < limit) {
                val current = queue.removeFirst()
                val children = current.listFiles()?.sortedWith(
                    compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() },
                ) ?: continue
                for (child in children) {
                    if (lines.size >= limit) break
                    val childCanon = runCatching { child.canonicalFile }.getOrNull() ?: continue
                    val insideRoot = childCanon == rootCanon ||
                        childCanon.path.startsWith(rootCanon.path + File.separator)
                    if (child.isDirectory) {
                        if (!insideRoot) continue
                        if (!visited.add(childCanon.path)) continue
                        queue.add(child)
                    }
                    if (!matches(child)) continue
                    val rel = child.relativeTo(dir).path.replace('\\', '/')
                    val suffix = if (child.isDirectory) {
                        "/"
                    } else {
                        " (${child.length()} bytes, ${formatter.format(Date(child.lastModified()))})"
                    }
                    lines += "${if (child.isDirectory) "D" else "F"} $rel$suffix"
                }
            }
        } else {
            val children = dir.listFiles()?.sortedWith(
                compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() },
            ) ?: emptyList()
            for (child in children.filter { matches(it) }.take(limit)) {
                val suffix = if (child.isDirectory) {
                    "/"
                } else {
                    " (${child.length()} bytes, ${formatter.format(Date(child.lastModified()))})"
                }
                lines += "${if (child.isDirectory) "D" else "F"} ${child.name}$suffix"
            }
        }
        val truncated = if (lines.size >= limit) "\n...[truncated at $limit entries]" else ""
        val filterNote = if (matcher != null) " filter=$glob" else ""
        return "Directory: ${dir.absolutePath}$filterNote\n" +
            if (lines.isEmpty()) "(empty)" else lines.joinToString("\n") + truncated
    }

    private fun compileGlob(glob: String): Regex {
        val pattern = buildString {
            append('^')
            for (c in glob) {
                when (c) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    '.', '(', ')', '[', ']', '{', '}', '+', '^', '$', '|', '\\' ->
                        append('\\').append(c)
                    else -> append(c)
                }
            }
            append('$')
        }
        return Regex(pattern)
    }

    fun read(
        path: String,
        maxChars: Int = 8000,
        offsetChars: Int = 0,
        startLine: Int? = null,
        maxLines: Int? = null,
    ): String {
        val file = resolve(path) ?: return "ERROR: Path is not allowed: $path"
        if (!file.exists()) return "ERROR: File does not exist: $path"
        if (!file.isFile) return "ERROR: Not a file: $path"
        if (file.length() > MAX_READ_BYTES) {
            return "ERROR: File is too large (${file.length()} bytes; limit $MAX_READ_BYTES). " +
                "Use file_grep or file_tail."
        }
        return try {
            if (startLine != null || maxLines != null) {
                return readLines(file, startLine ?: 1, maxLines ?: 200)
            }
            val bytes = file.readBytes()
            if (bytes.any { it == 0.toByte() }) {
                return "ERROR: Binary file, not shown: $path (${bytes.size} bytes)"
            }
            val text = bytes.toString(Charsets.UTF_8)
            val start = offsetChars.coerceIn(0, text.length)
            val limit = maxChars.coerceIn(100, 50_000)
            val slice = text.substring(start, minOf(text.length, start + limit))
            val header = if (start > 0) "[offset $start of ${text.length} chars]\n" else ""
            val tail = if (start + limit < text.length) {
                "\n...[truncated at $limit chars; next offset=${start + limit}]"
            } else {
                ""
            }
            header + slice + tail
        } catch (e: Exception) {
            "ERROR: Read failed: ${e.message}"
        }
    }

    /** Построчное чтение: не рвёт UTF-8 и не режет строки пополам. */
    private fun readLines(file: File, startLine: Int, maxLines: Int): String {
        val all = file.readLines()
        val from = (startLine - 1).coerceIn(0, all.size)
        val count = maxLines.coerceIn(1, 2000)
        val to = minOf(all.size, from + count)
        val slice = all.subList(from, to)
        val header = "[lines ${from + 1}..$to of ${all.size}]"
        val tail = if (to < all.size) "\n...[next start_line=${to + 1}]" else ""
        return "$header\n${slice.joinToString("\n")}$tail"
    }

    fun grep(
        path: String,
        pattern: String,
        ignoreCase: Boolean = true,
        maxMatches: Int = 200,
    ): String {
        val file = resolve(path) ?: return "ERROR: Path is not allowed: $path"
        if (!file.exists() || !file.isFile) return "ERROR: Not a file: $path"
        if (pattern.isBlank()) return "ERROR: pattern is empty"
        return try {
            val regex = Regex(
                pattern,
                if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet(),
            )
            val limit = maxMatches.coerceIn(1, 1000)
            val out = StringBuilder()
            var matches = 0
            file.useLines { lines ->
                lines.forEachIndexed { index, line ->
                    if (matches >= limit) return@forEachIndexed
                    if (regex.containsMatchIn(line)) {
                        matches++
                        out.append(index + 1).append(": ").append(line.take(500)).append('\n')
                    }
                }
            }
            if (matches == 0) {
                "No matches for \"$pattern\" in ${file.absolutePath}"
            } else {
                "Matches: $matches${if (matches >= limit) " (truncated)" else ""}\n$out"
            }
        } catch (e: Exception) {
            "ERROR: grep failed: ${e.message}"
        }
    }

    fun tail(path: String, lines: Int = 200): String {
        val file = resolve(path) ?: return "ERROR: Path is not allowed: $path"
        if (!file.exists() || !file.isFile) return "ERROR: Not a file: $path"
        val count = lines.coerceIn(1, 2000)
        return try {
            val tail = ArrayDeque<String>()
            var total = 0
            file.useLines { seq ->
                seq.forEach { line ->
                    total++
                    tail.addLast(line)
                    if (tail.size > count) tail.removeFirst()
                }
            }
            "Last ${tail.size} of $total lines (${file.absolutePath}):\n" +
                tail.joinToString("\n") { it.take(1000) }
        } catch (e: Exception) {
            "ERROR: tail failed: ${e.message}"
        }
    }

    fun write(path: String, content: String, append: Boolean = false): String {
        if (content.length > MAX_WRITE_CHARS) {
            return "ERROR: Content is too large (${content.length} chars; limit $MAX_WRITE_CHARS)"
        }
        val file = resolve(path) ?: return "ERROR: Path is not allowed: $path"
        return try {
            file.parentFile?.mkdirs()
            if (append) file.appendText(content) else file.writeText(content)
            "Wrote ${content.length} chars to ${file.absolutePath}"
        } catch (e: Exception) {
            "ERROR: Write failed: ${e.message}. For /sdcard grant All files access in LLDroid."
        }
    }

    fun move(from: String, to: String, overwrite: Boolean = false): String {
        val source = resolve(from) ?: return "ERROR: Source path is not allowed: $from"
        val target = resolve(to) ?: return "ERROR: Target path is not allowed: $to"
        if (!source.exists()) return "ERROR: Source does not exist: $from"
        if (target.exists() && !overwrite) return "ERROR: Target already exists: $to"
        return try {
            target.parentFile?.mkdirs()
            if (overwrite) {
                Files.move(
                    source.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } else {
                Files.move(source.toPath(), target.toPath())
            }
            "Moved ${source.absolutePath} -> ${target.absolutePath}"
        } catch (e: Exception) {
            "ERROR: Move failed: ${e.message}"
        }
    }

    fun copy(from: String, to: String, overwrite: Boolean = false): String {
        val source = resolve(from) ?: return "ERROR: Source path is not allowed: $from"
        val target = resolve(to) ?: return "ERROR: Target path is not allowed: $to"
        if (!source.exists()) return "ERROR: Source does not exist: $from"
        if (target.exists() && !overwrite) return "ERROR: Target already exists: $to"
        return try {
            target.parentFile?.mkdirs()
            if (source.isDirectory) {
                val sourceRoot = source.canonicalFile
                val targetRoot = target.canonicalFile
                if (targetRoot.path == sourceRoot.path ||
                    targetRoot.path.startsWith(sourceRoot.path + File.separator)
                ) {
                    return "ERROR: Cannot copy a directory into itself: $from -> $to"
                }
                val visited = HashSet<String>()
                var files = 0
                var skipped = 0
                fun copyDir(src: File, dst: File) {
                    val canon = runCatching { src.canonicalFile }.getOrNull()
                    if (canon == null) {
                        skipped++
                        return
                    }
                    if (canon != sourceRoot &&
                        !canon.path.startsWith(sourceRoot.path + File.separator)
                    ) {
                        skipped++
                        return
                    }
                    if (!visited.add(canon.path)) return
                    dst.mkdirs()
                    val children = src.listFiles() ?: return
                    for (child in children) {
                        val out = File(dst, child.name)
                        if (Files.isSymbolicLink(child.toPath())) {
                            skipped++
                            continue
                        }
                        when {
                            child.isDirectory -> copyDir(child, out)
                            child.isFile -> {
                                if (overwrite && out.exists()) out.delete()
                                if (overwrite) {
                                    Files.copy(child.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING)
                                } else {
                                    Files.copy(child.toPath(), out.toPath())
                                }
                                files++
                            }
                            else -> skipped++
                        }
                    }
                }
                copyDir(source, target)
                "Copied directory ${source.absolutePath} -> ${target.absolutePath} ($files files" +
                    (if (skipped > 0) ", $skipped skipped symlinks/special entries" else "") + ")"
            } else {
                if (overwrite) {
                    Files.copy(
                        source.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } else {
                    Files.copy(source.toPath(), target.toPath())
                }
                "Copied ${source.absolutePath} -> ${target.absolutePath}"
            }
        } catch (e: Exception) {
            "ERROR: Copy failed: ${e.message}"
        }
    }

    fun mkdir(path: String): String {
        val dir = resolve(path) ?: return "ERROR: Path is not allowed: $path"
        return try {
            if (dir.isDirectory) {
                "Directory already exists: ${dir.absolutePath}"
            } else if (dir.mkdirs()) {
                "Created directory: ${dir.absolutePath}"
            } else {
                "ERROR: Failed to create directory: ${dir.absolutePath}"
            }
        } catch (e: Exception) {
            "ERROR: mkdir failed: ${e.message}"
        }
    }

    /** Путь, разрешённый политикой file_* (для vision по файлу). */
    fun fileFor(path: String): File? = resolve(path)

    private fun resolve(path: String): File? {
        val srv = LldroidAccessibilityService.instance ?: return null
        if (path.isBlank()) return null
        val candidate = when {
            path == "/workspace" || path.startsWith("/workspace/") ->
                File(DebianPaths.workspace, path.removePrefix("/workspace").trimStart('/'))
            path.startsWith("/") -> File(path)
            else -> File(srv.filesDir, path)
        }
        val canonical = try {
            candidate.canonicalFile
        } catch (_: Exception) {
            return null
        }
        val roots = listOf(
            srv.filesDir.canonicalFile,
            Environment.getExternalStorageDirectory().canonicalFile,
            File("/storage/emulated/0").canonicalFile,
        )
        val allowed = roots.any { root ->
            canonical == root || canonical.path.startsWith(root.path + File.separator)
        }
        return if (allowed) canonical else null
    }
}
