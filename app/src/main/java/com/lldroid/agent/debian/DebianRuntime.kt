package com.lldroid.agent.debian

import android.content.Context
import android.util.Log
import com.lldroid.agent.ProcessTree
import com.lldroid.agent.pid
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
            val pid = runCatching { process.pid().toInt() }.getOrDefault(-1)
            if (sessionId != null) running[sessionId] = process
            val active = AtomicBoolean(true)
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
                            if (!active.get()) break
                            val chunk = filter.accept(String(buffer, 0, read))
                            if (chunk.isEmpty()) continue
                            if (!active.get()) break
                            appendLimited(target, chunk, maxChars, active)
                            if (active.get()) onOutput?.invoke(chunk, isErr)
                        }
                        val tail = filter.flush()
                        if (tail.isNotEmpty() && active.get()) {
                            appendLimited(target, tail, maxChars, active)
                            if (active.get()) onOutput?.invoke(tail, isErr)
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true }

            val outThread = drain(process.inputStream, stdout, false)
            val errThread = drain(process.errorStream, stderr, true)
            outThread.start()
            errThread.start()

            val finished = process.waitFor(timeoutMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            val exit: Int
            val timedOut: Boolean
            if (!finished) {
                if (pid > 0) runCatching { ProcessTree.killTree(pid) }
                process.destroyForcibly()
                exit = 124
                timedOut = true
            } else {
                exit = process.exitValue()
                timedOut = false
            }
            outThread.join(2_000)
            errThread.join(2_000)
            active.set(false)
            if (sessionId != null) running.remove(sessionId, process)
            val outText = synchronized(stdout) { stdout.toString().take(maxChars) }
            var errText = synchronized(stderr) { stderr.toString().take(maxChars) }
            if (timedOut) {
                errText = (errText.trim() + "\ntimed out after ${timeoutMs}ms").trim()
            }
            DebianResult(
                exitCode = exit,
                stdout = outText,
                stderr = errText,
                timedOut = timedOut,
            )
        } catch (e: Throwable) {
            if (sessionId != null) running.remove(sessionId)
            Log.w("LLDroid", "Debian exec failed: ${e.message}")
            DebianResult(1, "", e.message ?: e.javaClass.simpleName)
        }
    }

    private fun appendLimited(
        target: StringBuilder,
        chunk: String,
        maxChars: Int,
        active: AtomicBoolean,
    ) {
        synchronized(target) {
            if (!active.get() || target.length >= maxChars) return
            val remaining = maxChars - target.length
            target.append(if (chunk.length <= remaining) chunk else chunk.substring(0, remaining))
        }
    }

    fun cancel(sessionId: String) {
        running.remove(sessionId)?.let { process ->
            runCatching { ProcessTree.killTree(process.pid().toInt()) }
            process.destroyForcibly()
        }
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
            val pid = runCatching { process.pid().toInt() }.getOrDefault(-1)
            val buffer = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().use { r ->
                        val chars = CharArray(2048)
                        while (buffer.length < 16_000) {
                            val n = r.read(chars)
                            if (n <= 0) break
                            synchronized(buffer) {
                                buffer.append(chars, 0, minOf(n, 16_000 - buffer.length))
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply { isDaemon = true }
            reader.start()
            val finished = process.waitFor(10, TimeUnit.SECONDS)
            if (!finished) {
                if (pid > 0) runCatching { ProcessTree.killTree(pid) }
                process.destroyForcibly()
            }
            reader.join(1_000)
            val out = synchronized(buffer) { buffer.toString() }
            DebianResult(if (finished) process.exitValue() else 124, out, "")
        } catch (e: Throwable) {
            DebianResult(1, "", e.message ?: e.javaClass.simpleName)
        }
    }
}
