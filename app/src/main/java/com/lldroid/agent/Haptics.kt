package com.lldroid.agent

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * Crisp mechanical tick for sliders and switches.
 *
 * The system haptic channel is preferred: CLOCK_TICK is a short tick on
 * LRA/linear motors, unlike a long vibration waveform. Some MIUI builds disable
 * the TOUCH/IME channels globally while still accepting performHapticFeedback
 * (it returns true but produces no physical effect), so when the global
 * HAPTIC_FEEDBACK_ENABLED setting is off we use a predefined EFFECT_TICK on the
 * HARDWARE_FEEDBACK usage. That usage has its own intensity and is not tied to
 * the disabled TOUCH channel.
 *
 * The last resort remains a very short one-shot, never a long vibration.
 */
object Haptics {
    fun tick(view: View) {
        val context = view.context
        if (!systemHapticsEnabled(context)) {
            if (BuildConfig.DEBUG) Log.d("LLDroid", "haptic: system touch feedback off, forced tick")
            forcedTick(context)
            return
        }
        val success = try {
            view.performHapticFeedback(
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING or
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING,
            )
        } catch (_: Throwable) {
            false
        }
        if (BuildConfig.DEBUG) Log.d("LLDroid", "haptic tick ok=$success")
        if (!success) forcedTick(context)
    }

    private fun systemHapticsEnabled(context: Context): Boolean = try {
        Settings.System.getInt(
            context.contentResolver,
            Settings.System.HAPTIC_FEEDBACK_ENABLED,
            1,
        ) != 0
    } catch (_: Throwable) {
        true
    }

    private fun forcedTick(context: Context) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            if (vibrator == null || !vibrator.hasVibrator()) return
            val effect = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            if (Build.VERSION.SDK_INT >= 33) {
                val attributes = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_HARDWARE_FEEDBACK)
                    .build()
                vibrator.vibrate(effect, attributes)
            } else {
                vibrator.vibrate(effect)
            }
        } catch (e: Throwable) {
            if (BuildConfig.DEBUG) Log.d("LLDroid", "haptic forced tick failed: ${e.message}")
            shortVibrate(context)
        }
    }

    private fun shortVibrate(context: Context) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            if (vibrator == null || !vibrator.hasVibrator()) return
            vibrator.vibrate(
                VibrationEffect.createOneShot(
                    10,
                    VibrationEffect.DEFAULT_AMPLITUDE,
                ),
            )
        } catch (_: Throwable) {
        }
    }
}
