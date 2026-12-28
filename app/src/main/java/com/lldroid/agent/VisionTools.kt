package com.lldroid.agent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Зрение по файлам, а не только по свежему скриншоту. */
object VisionTools {
    /** Может ли активная модель получить картинку прямо в контексте запроса. */
    fun nativeImageSupported(): Boolean {
        val provider = SettingsManager.activeProvider()
        val model = SettingsManager.model(provider)
        if (model.isBlank()) return false
        if (!ModelSupport.supportsVision(provider, model)) return false
        return provider.kind == ProviderKind.OPENAI ||
            provider.kind == ProviderKind.DEEPSEEK ||
            provider.kind == ProviderKind.NVIDIA ||
            provider.kind == ProviderKind.CUSTOM_OPENAI
    }

    /** Уменьшает картинку до maxDim по длинной стороне и кодирует в PNG. */
    fun encodeBitmap(bitmap: Bitmap, maxDim: Int = 900): ByteArray? {
        val scale = minOf(
            1f,
            maxDim.toFloat() / maxOf(bitmap.width, bitmap.height).toFloat(),
        )
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        return try {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) null else out.toByteArray()
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    suspend fun describeFile(path: String, question: String): Pair<Boolean, String> {
        val file = FileTools.fileFor(path)
            ?: return false to "ERROR: path is not allowed: $path"
        if (!file.exists() || !file.isFile) {
            return false to "ERROR: file does not exist: $path"
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeFile(file.absolutePath, bounds)
        } catch (_: Throwable) {
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return false to "ERROR: not an image or cannot decode: $path"
        }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600 && sample < 64) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = try {
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (_: Throwable) {
            null
        } ?: return false to "ERROR: cannot decode image (too large or unsupported): $path"
        return try {
            describeBitmap(bitmap, question)
        } finally {
            bitmap.recycle()
        }
    }

    suspend fun describeBitmap(bitmap: Bitmap, question: String): Pair<Boolean, String> {
        val provider = SettingsManager.activeProvider()
        val apiKey = SettingsManager.apiKey(provider)
        if (apiKey.isBlank() && provider.builtIn) {
            return false to "ERROR: API key is not set"
        }
        val model = SettingsManager.model(provider)
        if (model.isBlank()) return false to "ERROR: model is not selected"
        if (!ModelSupport.supportsVision(provider, model)) {
            return false to "ERROR: ${provider.label}/$model does not support images"
        }
        val png = encodeBitmap(bitmap, 900)
            ?: return false to "ERROR: cannot encode image"
        return try {
            val answer = LlmApi.describeImage(
                provider,
                apiKey,
                model,
                question.ifBlank {
                    "Describe this image: visible text, objects, layout and important details."
                },
                png,
                4096,
            )
            true to answer
        } catch (e: Exception) {
            false to "ERROR: vision failed: ${e.message}"
        }
    }
}
