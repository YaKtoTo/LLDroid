package com.lldroid.agent.debian

import android.content.Context
import android.util.Log
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Executes commands inside a prepared Debian rootfs through PRoot. */
object DebianRuntime {
    private val running = ConcurrentHashMap<String, Process>()

    fun exec(
        context: Context,
        spec: ProotCommand.Spec,
        timeoutMs: Long = 120_000L,
        maxChars: Int = 200_000,
        sessionId: String? = null,
        onOutput: ((text: String, stderr: Boolean) -> Unit)? = null,
    ): DebianResult {
        if (spec.command.isBlank()) {
            return DebianResult(1, "", "empty command")
        }
        return try {
            val process = ProotCommand.processBuilder(context, spec).start()
            if (sessionId != null) running[sessionId] = process
            val stdout = StringBuilder()
            val stderr = StringBuilder()

            fun drain(
                input: InputStream,
                target: StringBuilder,
                isErr: Boolean,
            ): Thread = Thread {
                val filter = DebianOutputFilter()
                try {
                    InputStreamReader(input, Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(4096)
                        while (true) {
                            val read = reader.read(buffer)
                            if (read <= 0) break
                            val chunk = filter.accept(String(buffer, 0, read))
                            if (chunk.isEmpty()) continue
                            synchronized(target) {
                                if (target.length < maxChars) target.append(chunk)
                            }
                            onOutput?.invoke(chunk, isErr)
                        }
                        val tail = filter.flush()
                        if (tail.isNotEmpty()) {
                            synchronized(target) {
                                if (target.length < maxChars) target.append(tail)
                            }
                            onOutput?.invoke(tail, isErr)
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            val outThread = drain(process.inputStream, stdout, false)
            val errThread = drain(process.errorStream, stderr, true)
            outThread.start()
            errThread.start()

            val finished = process.waitFor(timeoutMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                outThread.join(2_000)
                errThread.join(2_000)
                if (sessionId != null) running.remove(sessionId)
                val note = "timed out after ${timeoutMs}ms"
                return DebianResult(
                    exitCode = 124,
                    stdout = stdout.toString().take(maxChars),
                    stderr = (stderr.toString().trim() + "\n" + note).trim(),
                    timedOut = true,
                )
            }
            outThread.join(2_000)
            errThread.join(2_000)
            if (sessionId != null) running.remove(sessionId)
            DebianResult(
                exitCode = process.exitValue(),
                stdout = stdout.toString().take(maxChars),
                stderr = stderr.toString().take(maxChars),
                timedOut = false,
            )
        } catch (e: Throwable) {
            if (sessionId != null) running.remove(sessionId)
            Log.w("LLDroid", "Debian exec failed: ${e.message}")
            DebianResult(1, "", e.message ?: e.javaClass.simpleName)
        }
    }

    fun cancel(sessionId: String) {
        running.remove(sessionId)?.destroyForcibly()
    }

    /** Runs the PRoot binary itself, without a rootfs. */
    fun prootVersion(context: Context): DebianResult {
        return try {
            ProotCommand.stageLibraries(context)
            val nativeDir = File(context.applicationInfo.nativeLibraryDir)
            val proot = File(nativeDir, "libproot.so")
            if (!proot.isFile) return DebianResult(1, "", "libproot.so is missing")
            val pb = ProcessBuilder(proot.absolutePath, "--version")
            pb.redirectErrorStream(true)
            val env = pb.environment()
            env["LD_LIBRARY_PATH"] = "${DebianPaths.libDir.absolutePath}:${nativeDir.absolutePath}"
            env["PROOT_TMP_DIR"] = DebianPaths.prootTmp.absolutePath
            val process = pb.start()
            val out = process.inputStream.bufferedReader().readText().take(16_000)
            val finished = process.waitFor(10, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            DebianResult(if (finished) process.exitValue() else 124, out, "")
        } catch (e: Throwable) {
            DebianResult(1, "", e.message ?: e.javaClass.simpleName)
        }
    }
}
