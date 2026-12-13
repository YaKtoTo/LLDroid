package com.lldroid.agent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/** Зрение по файлам, а не только по свежему скриншоту. */
object VisionTools {
    suspend fun describeFile(path: String, question: String): Pair<Boolean, String> {
        val file = FileTools.fileFor(path)
            ?: return false to "ERROR: path is not allowed: $path"
        if (!file.exists() || !file.isFile) {
            return false to "ERROR: file does not exist: $path"
        }
        val bitmap = try {
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            null
        } ?: return false to "ERROR: not an image or cannot decode: $path"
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
        val maxDim = 900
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
        val png = try {
            val out = ByteArrayOutputStream()
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                return false to "ERROR: cannot encode image"
            }
            out.toByteArray()
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
        return try {
            val answer = LlmApi.describeImage(
                provider,
                apiKey,
                model,
                question.ifBlank {
                    "Describe this image: visible text, objects, layout and important details."
                },
                png,
                2048,
            )
            true to answer
        } catch (e: Exception) {
            false to "ERROR: vision failed: ${e.message}"
        }
    }
}
