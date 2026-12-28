package com.lldroid.agent.debian

import android.system.Os
import android.util.Log
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Extracts the pinned Debian rootfs in-process.
 *
 * Android app processes cannot call fork() directly, and running tar under
 * PRoot is fragile. Commons Compress keeps everything in this process.
 *
 * Ownership is intentionally ignored: the app UID owns the extracted tree and
 * PRoot fakes root inside. Hard links are copied because link(2) is denied in
 * app data; PRoot's --link2symlink handles runtime hard links separately.
 */
object TarExtractor {
    private const val BUFFER = 64 * 1024

    private data class DeferredDir(val file: File, val mode: Int)
    private data class DeferredHardlink(val file: File, val source: File, val mode: Int)

    fun extract(
        archive: File,
        destination: File,
        onProgress: ((entries: Int, name: String) -> Unit)? = null,
    ) {
        destination.mkdirs()
        val destRoot = destination.canonicalFile
        val dirs = mutableListOf<DeferredDir>()
        val hardlinks = mutableListOf<DeferredHardlink>()
        var entries = 0

        GzipCompressorInputStream(FileInputStream(archive).buffered(BUFFER)).use { gzip ->
            TarArchiveInputStream(gzip).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val target = safeTarget(destRoot, entry.name) ?: continue
                    when {
                        entry.isDirectory -> {
                            target.mkdirs()
                            dirs += DeferredDir(target, entry.mode and 0x1FF)
                        }
                        entry.isSymbolicLink -> {
                            target.parentFile?.mkdirs()
                            try {
                                target.delete()
                                Os.symlink(entry.linkName, target.absolutePath)
                            } catch (e: Throwable) {
                                Log.w("LLDroid", "tar symlink ${entry.name}: ${e.message}")
                            }
                        }
                        entry.isLink -> {
                            val source = safeTarget(destRoot, entry.linkName)
                            if (source != null) {
                                hardlinks += DeferredHardlink(target, source, entry.mode and 0x1FF)
                            }
                        }
                        entry.isFile -> {
                            target.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(target), BUFFER).use { out ->
                                tar.copyTo(out, BUFFER)
                            }
                            chmod(target, entry.mode and 0x1FF)
                            if (entry.modTime != null) {
                                target.setLastModified(entry.modTime.time)
                            }
                        }
                        else -> {
                            // Device nodes, FIFOs and sockets are not valid in app data.
                        }
                    }
                    entries++
                    if (entries % 250 == 0) onProgress?.invoke(entries, entry.name)
                }
            }
        }

        // Hard links are rare in the Debian image (one for perl).
        for (link in hardlinks) {
            try {
                if (!link.source.isFile) {
                    Log.w("LLDroid", "tar hardlink source missing: ${link.source}")
                    continue
                }
                link.file.parentFile?.mkdirs()
                link.file.delete()
                link.source.copyTo(link.file, overwrite = true)
                chmod(link.file, link.mode)
                link.source.lastModified().takeIf { it > 0L }?.let { link.file.setLastModified(it) }
            } catch (e: IOException) {
                Log.w("LLDroid", "tar hardlink ${link.file.name}: ${e.message}")
            }
        }

        // Directory modes last: tar may create a directory before its children.
        for (dir in dirs) {
            chmod(dir.file, dir.mode)
        }
        onProgress?.invoke(entries, "")
    }

    private fun safeTarget(root: File, name: String): File? {
        val normalized = name.removePrefix("./").trimStart('/')
        if (normalized.isBlank() || normalized == ".") return null
        val target = File(root, normalized).canonicalFile
        return if (target == root || target.path.startsWith(root.path + File.separator)) {
            target
        } else {
            Log.w("LLDroid", "tar path traversal skipped: $name")
            null
        }
    }

    private fun chmod(file: File, mode: Int) {
        try {
            Os.chmod(file.absolutePath, mode)
        } catch (e: Throwable) {
            // Best effort; execution still works for the app UID owner.
            if (mode and 0b001_001_001 != 0) {
                file.setExecutable(true, false)
            }
        }
    }
}
