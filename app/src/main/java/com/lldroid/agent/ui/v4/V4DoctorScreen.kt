package com.lldroid.agent.ui.v4

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.lldroid.agent.AppText
import com.lldroid.agent.DoctorAndroid
import com.lldroid.agent.DoctorFixes
import com.lldroid.agent.DoctorLang
import com.lldroid.agent.DoctorRoute
import com.lldroid.agent.LldroidAccessibilityService
import com.lldroid.agent.SettingsManager
import com.lldroid.agent.ShizukuBridge

@Composable
fun V4DoctorScreen(
    onBack: () -> Unit,
    onOpen: (V4Screen) -> Unit,
) {
    val ctx = LocalContext.current
    val engine = remember { DoctorAndroid.engine(ctx) }
    val lang = if (AppText.isRu) DoctorLang.RU else DoctorLang.EN
    DoctorRoute(
        engine = engine,
        lang = lang,
        onBack = onBack,
        onFix = { fixId ->
            when (fixId) {
                DoctorFixes.OPEN_ACCESSIBILITY_SETTINGS -> runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                DoctorFixes.OPEN_IME_SETTINGS -> runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
                DoctorFixes.TOGGLE_OVERLAY -> {
                    SettingsManager.bubbleEnabled = true
                    LldroidAccessibilityService.instance?.refreshBubbleVisibility()
                    Toast.makeText(ctx, AppText.t("Значок включён"), Toast.LENGTH_SHORT).show()
                }
                DoctorFixes.REQUEST_SHIZUKU -> ShizukuBridge.request()
                DoctorFixes.OPEN_API_SETTINGS -> onOpen(V4Screen.API)
                DoctorFixes.OPEN_MEMORY -> onOpen(V4Screen.MEMORY)
                DoctorFixes.OPEN_CONNECTOR_SETTINGS -> onOpen(V4Screen.CONNECTOR)
                DoctorFixes.OPEN_DEBIAN_SETTINGS,
                DoctorFixes.OPEN_PRIVILEGED_SETTINGS,
                DoctorFixes.OPEN_ROOT_SETTINGS,
                DoctorFixes.OPEN_SHIZUKU_SETTINGS,
                -> onOpen(V4Screen.SHELL)
                DoctorFixes.OPEN_OVERLAY_SETTINGS -> {
                    SettingsManager.bubbleEnabled = true
                    LldroidAccessibilityService.instance?.refreshBubbleVisibility()
                }
                DoctorFixes.RETRY_OCR,
                DoctorFixes.OPEN_SETTINGS,
                DoctorFixes.REQUEST_ROOT,
                -> onBack()
                else -> Unit
            }
        },
    )
}
