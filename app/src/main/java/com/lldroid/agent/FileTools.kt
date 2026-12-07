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
    private const val MAX_WRITE_CHARS = 200_000
    private const val MAX_READ_BYTES = 1_000_000L

    fun list(path: String, recursive: Boolean = false, maxEntries: Int = 500): String {
        val dir = resolve(path)
        if (dir == null) return "ERROR: Path is not allowed: $path"
        if (!dir.exists()) return "ERROR: Path does not exist: $path"
        if (!dir.isDirectory) return "ERROR: Not a directory: $path"
        val limit = maxEntries.coerceIn(1, 2000)
        val lines = mutableListOf<String>()
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        if (recursive) {
            val queue = ArrayDeque<File>()
            queue.add(dir)
            while (queue.isNotEmpty() && lines.size < limit) {
                val current = queue.removeFirst()
                val children = current.listFiles()?.sortedWith(
                    compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() },
                ) ?: continue
                for (child in children) {
                    if (lines.size >= limit) break
                    val rel = child.relativeTo(dir).path
                    val suffix = if (child.isDirectory) "/" else " (${child.length()} bytes)"
                    lines += "${if (child.isDirectory) "D" else "F"} $rel$suffix"
                    if (child.isDirectory) queue.add(child)
                }
            }
        } else {
            val children = dir.listFiles()?.sortedWith(
                compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() },
            ) ?: emptyList()
            for (child in children.take(limit)) {
                val suffix = if (child.isDirectory) {
                    "/"
                } else {
                    " (${child.length()} bytes, ${formatter.format(Date(child.lastModified()))})"
                }
                lines += "${if (child.isDirectory) "D" else "F"} ${child.name}$suffix"
            }
        }
        val truncated = if (lines.size >= limit) "\n...[truncated at $limit entries]" else ""
        return "Directory: ${dir.absolutePath}\n" +
            if (lines.isEmpty()) "(empty)" else lines.joinToString("\n") + truncated
    }

    fun read(path: String, maxChars: Int = 8000): String {
        val file = resolve(path) ?: return "ERROR: Path is not allowed: $path"
        if (!file.exists()) return "ERROR: File does not exist: $path"
        if (!file.isFile) return "ERROR: Not a file: $path"
        if (file.length() > MAX_READ_BYTES) {
            return "ERROR: File is too large (${file.length()} bytes; limit $MAX_READ_BYTES)"
        }
        return try {
            val bytes = file.readBytes()
            if (bytes.any { it == 0.toByte() }) {
                return "ERROR: Binary file, not shown: $path (${bytes.size} bytes)"
            }
            val text = bytes.toString(Charsets.UTF_8)
            val limit = maxChars.coerceIn(100, 20000)
            if (text.length > limit) {
                text.take(limit) + "\n...[truncated at $limit chars]"
            } else {
                text
            }
        } catch (e: Exception) {
            "ERROR: Read failed: ${e.message}"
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
