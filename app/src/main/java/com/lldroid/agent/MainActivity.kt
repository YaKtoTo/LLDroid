package com.lldroid.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import com.lldroid.agent.debian.DebianManager
import com.lldroid.agent.ui.v4.V4App
import com.lldroid.agent.ui.v4.V4Appearance
import com.lldroid.agent.ui.v4.V4Theme

class MainActivity : ComponentActivity() {
    private val notifPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsManager.init(applicationContext)
        V4Appearance.init(applicationContext)
        MemoryStore.init(applicationContext)
        AgentSession.init(applicationContext)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        // UI v4 всегда тёмный: системные бары с светлыми иконками и прозрачным фоном.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            V4Theme {
                V4App(
                    onEnableAccessibility = {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
            }
        }
        handleDebugIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        // Индикатор не должен висеть поверх собственного чата.
        LldroidAccessibilityService.instance?.onHostForegroundChanged()
    }

    /** Debug-only hook for on-device Debian smoke tests via `am start --es debian_cmd ...`. */
    private fun handleDebugIntent(intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.getBooleanExtra("debian_install", false)) {
            DebianManager.install()
            Thread {
                var last = ""
                repeat(180) {
                    val state = DebianManager.state.value.toString()
                    if (state != last) {
                        last = state
                        android.util.Log.d("LLDroid", "DEBIAN_STATE $state")
                    }
                    if (DebianManager.isReady()) {
                        android.util.Log.d("LLDroid", "DEBIAN_READY")
                        return@Thread
                    }
                    Thread.sleep(2_000)
                }
            }.start()
        }
        if (intent.getBooleanExtra("debian_diag", false)) {
            Thread {
                val report = kotlinx.coroutines.runBlocking { DebianManager.diagnostics() }
                android.util.Log.d("LLDroid", "DEBIAN_DIAG\n$report")
            }.start()
        }
        val cmd = intent.getStringExtra("debian_cmd")?.trim().orEmpty()
        if (cmd.isEmpty()) return
        Thread {
            val result = ActionExecutor.shell(
                command = cmd,
                timeoutMs = 600_000L,
                maxChars = 64_000,
                requestedBackend = "debian",
                show = true,
            )
            android.util.Log.d(
                "LLDroid",
                "DEBIAN_CMD exit=${result.exitCode} backend=${result.backend} " +
                    "terminal=${result.terminalId}\nSTDOUT:\n${result.stdout}\nSTDERR:\n${result.stderr}",
            )
        }.start()
    }

    override fun onStop() {
        AgentSession.flush()
        super.onStop()
    }
}

fun hasAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

fun openAllFilesSettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${ctx.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Exception) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
        }
    }
}
