package com.lldroid.agent

import android.graphics.BitmapFactory
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object MLKitVisionProvider {
    private var recognizer: TextRecognizer? = null
    var isReady: Boolean = false
        private set

    fun init() {
        if (recognizer != null) return
        try {
            recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            isReady = true
            Log.d("LLDroid", "MLKit: recognizer initialized")
        } catch (e: Exception) {
            Log.e("LLDroid", "MLKit: init failed — ${e.message}")
        }
    }

    fun getUiSummary(screenshotDir: File): String {
        init()
        val rec = recognizer ?: return "(ML Kit not available)"

        val ssFile = File(screenshotDir, "lldroid_ss.png")
        screenshotDir.mkdirs()
        try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("screencap", "-p", ssFile.absolutePath)
            )
            proc.waitFor()
            val exitCode = proc.exitValue()
            if (exitCode != 0) return "(screencap failed: exit=$exitCode)"
        } catch (e: Exception) {
            Log.e("LLDroid", "MLKit: screencap error ${e.message}")
            return "(screencap error: ${e.message})"
        }

        if (!ssFile.exists() || ssFile.length() == 0L) {
            Log.e("LLDroid", "MLKit: screenshot file missing or empty: ${ssFile.absolutePath}")
            return "(screenshot file empty)"
        }

        val bitmap = BitmapFactory.decodeFile(ssFile.absolutePath)
        if (bitmap == null) {
            Log.e("LLDroid", "MLKit: BitmapFactory.decodeFile failed, size=${ssFile.length()} path=${ssFile.absolutePath}")
            return "(failed to decode screenshot)"
        }

        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val text = recognize(rec, image)
            val sb = StringBuilder()
            sb.appendLine("App: (OCR mode)")

            val lines = mutableListOf<Pair<String, Pair<Int, Int>>>()

            for (block in text.textBlocks) {
                for (line in block.lines) {
                    val txt = line.text.trim()
                    if (txt.isEmpty()) continue
                    val box = line.boundingBox ?: continue
                    val cx = box.centerX()
                    val cy = box.centerY()
                    lines.add(txt to (cx to cy))
                }
            }

            lines.take(35).forEachIndexed { i, (txt, coords) ->
                val label = if (txt.length > 50) txt.take(47) + "..." else txt
                sb.appendLine("[$i] TXT \"$label\" @ (${coords.first},${coords.second})")
            }

            if (lines.isEmpty()) sb.appendLine("(no text found by OCR)")
            Log.d("LLDroid", "MLKit: OCR mode — ${lines.size} text elements found")
            return sb.toString()
        } catch (e: Exception) {
            Log.e("LLDroid", "MLKit: OCR error ${e.message}")
            return "(OCR error: ${e.message})"
        } finally {
            bitmap.recycle()
        }
    }

    private fun recognize(recognizer: TextRecognizer, image: InputImage): Text {
        val latch = CountDownLatch(1)
        var result: Text? = null
        var error: Exception? = null
        recognizer.process(image)
            .addOnSuccessListener { result = it; latch.countDown() }
            .addOnFailureListener { error = it; latch.countDown() }
        latch.await(30, TimeUnit.SECONDS)
        error?.let { throw it }
        return result ?: throw Exception("ML Kit timed out")
    }
}
