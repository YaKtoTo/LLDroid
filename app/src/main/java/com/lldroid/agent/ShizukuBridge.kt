package com.lldroid.agent

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Мост к Shizuku: команды выполняются в UserService с UID shell (или root).
 * Требует установленного Shizuku и одного разрешения.
 */
object ShizukuBridge {
    private const val REQUEST_CODE = 1001

    data class ExecResult(val exitCode: Int, val out: String, val err: String)

    private var appCtx: Context? = null
    @Volatile private var service: IShellService? = null
    private var binding = false
    private var bindLatch = CountDownLatch(1)

    fun init(context: Context) {
        if (appCtx == null) appCtx = context.applicationContext
    }

    fun available(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun granted(): Boolean = try {
        available() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun request() {
        try {
            if (available()) Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Throwable) {
            Log.w("LLDroid", "shizuku request failed: ${e.message}")
        }
    }

    @Synchronized
    private fun ensureBound(): Boolean {
        if (service != null) return true
        if (!granted()) return false
        val ctx = appCtx ?: return false
        if (!binding) {
            binding = true
            bindLatch = CountDownLatch(1)
            val args = Shizuku.UserServiceArgs(ComponentName(ctx, ShellService::class.java))
                .version(2)
                .processNameSuffix("shell")
                .daemon(true)
            try {
                Shizuku.bindUserService(args, object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        try {
                            service = IShellService.Stub.asInterface(binder)
                            Log.d("LLDroid", "Shizuku shell service connected")
                        } catch (e: Throwable) {
                            Log.w("LLDroid", "shizuku service cast failed: ${e.message}")
                        }
                        bindLatch.countDown()
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        service = null
                        binding = false
                    }
                })
            } catch (e: Throwable) {
                Log.w("LLDroid", "shizuku bind failed: ${e.message}")
                binding = false
                return false
            }
        }
        val bound = bindLatch.await(6, TimeUnit.SECONDS) && service != null
        if (!bound) binding = false
        return bound
    }

    /** Синхронное выполнение через UserService. null при ошибке биндинга. */
    fun exec(command: String, workDir: String?, timeoutMs: Long = 15000L): ExecResult? {
        if (!ensureBound()) return null
        val svc = service ?: return null
        return try {
            val raw = svc.exec(command, workDir, timeoutMs.toInt())
            val nl = raw.indexOf('\n')
            if (nl <= 0) return ExecResult(1, "", "bad service response")
            val code = raw.substring(0, nl).trim().toIntOrNull() ?: 1
            val rest = raw.substring(nl + 1)
            val second = rest.indexOf('\n')
            val outLen = if (second >= 0) rest.substring(0, second).trim().toIntOrNull() else null
            if (outLen != null && outLen >= 0 && second + 1 + outLen <= rest.length) {
                val out = rest.substring(second + 1, second + 1 + outLen)
                val err = rest.substring(second + 1 + outLen)
                return ExecResult(code, out.trim(), err.trim())
            }
            // Backward-compatible fallback for the old marker protocol.
            val marker = "\n<<<ERR>>>\n"
            val idx = rest.indexOf(marker)
            if (idx >= 0) {
                ExecResult(code, rest.substring(0, idx).trim(), rest.substring(idx + marker.length).trim())
            } else {
                ExecResult(code, rest.trim(), "")
            }
        } catch (e: Throwable) {
            Log.w("LLDroid", "shizuku exec failed: ${e.message}")
            null
        }
    }

    /**
     * Streaming execution through the Shizuku UserService. The binder call
     * blocks until the command exits; call it from an IO thread.
     */
    fun execStream(
        command: String,
        workDir: String?,
        timeoutMs: Long,
        onOutput: (String, Boolean) -> Unit,
    ): Int? {
        if (!ensureBound()) return null
        val svc = service ?: return null
        val callback = object : IExecCallback.Stub() {
            override fun onOutput(chunk: String?, stderr: Boolean) {
                if (chunk != null) onOutput(chunk, stderr)
            }
        }
        return try {
            svc.execStream(command, workDir, timeoutMs.toInt(), callback)
        } catch (e: Throwable) {
            Log.w("LLDroid", "shizuku execStream failed: ${e.message}")
            null
        }
    }

    fun cancel() {
        try {
            service?.cancel()
        } catch (_: Throwable) {
        }
    }
}
