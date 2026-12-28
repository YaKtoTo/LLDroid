package com.lldroid.agent

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OCR через Tesseract (rus+eng — кириллицу берёт, в отличие от ML Kit latin).
 * Языковые данные докачиваются один раз в filesDir/tessdata.
 */
object TesseractVisionProvider {
    private const val LANG = "rus+eng"
    private const val MAX_WORDS = 40
    private const val CACHE_TTL_MS = 1500L
    private const val DEBUG_SHOT = false
    private const val MIN_TRAINEDDATA_BYTES = 1_000_000L

    private val DATA_URLS = mapOf(
        "rus" to "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/rus.traineddata",
        "eng" to "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/eng.traineddata",
    )

    sealed interface Status {
        data object Idle : Status
        data object Downloading : Status
        data object Ready : Status
        data class Failed(val msg: String) : Status
    }

    val statusState: MutableState<Status> = mutableStateOf(Status.Idle)
    val isReady: Boolean get() = statusState.value == Status.Ready

    fun statusText(): String = when (val s = statusState.value) {
        Status.Idle -> AppText.t("не инициализирован")
        Status.Downloading -> AppText.t("скачивание языковых данных…")
        Status.Ready -> AppText.t("готов")
        is Status.Failed -> AppText.f("ошибка: {0}", s.msg)
    }

    private var api: TessBaseAPI? = null
    private var initJob: Job? = null
    private var initGeneration: Long = 0L
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var cacheText: String? = null
    private var cacheAt = 0L

    @Synchronized
    fun init(context: Context) {
        if (api != null) return
        if (initJob?.isActive == true) return
        val appContext = context.applicationContext
        val generation = ++initGeneration
        statusState.value = Status.Downloading
        initJob = scope.launch {
            try {
                val dir = File(appContext.filesDir, "tessdata")
                dir.mkdirs()
                for ((lang, url) in DATA_URLS) {
                    if (generation != initGeneration) return@launch
                    val f = File(dir, "$lang.traineddata")
                    if (f.exists() && f.length() >= MIN_TRAINEDDATA_BYTES) continue
                    if (f.exists()) f.delete()
                    if (!copyFromAssets(appContext, lang, f)) {
                        download(url, f)
                    }
                }
                if (generation != initGeneration) return@launch
                val tess = TessBaseAPI()
                if (!tess.init(appContext.filesDir.absolutePath, LANG)) {
                    runCatching { tess.recycle() }
                    throw IOException("TessBaseAPI.init failed")
                }
                tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
                @Suppress("SENSELESS_COMPARISON")
                val published = synchronized(this@TesseractVisionProvider) {
                    if (generation != initGeneration) {
                        runCatching { tess.recycle() }
                        false
                    } else {
                        api = tess
                        statusState.value = Status.Ready
                        true
                    }
                }
                if (published) Log.d("LLDroid", "Tesseract: ready (rus+eng)")
            } catch (e: Exception) {
                if (generation != initGeneration) return@launch
                Log.e("LLDroid", "Tesseract init failed: ${e.message}")
                statusState.value = Status.Failed(e.message ?: "init error")
            }
        }
    }

    suspend fun awaitReady(context: Context, timeoutMs: Long = 15000L): Boolean {
        init(context)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            when (statusState.value) {
                Status.Ready -> return true
                is Status.Failed -> return false
                else -> delay(200)
            }
        }
        return statusState.value == Status.Ready
    }

    private fun copyFromAssets(context: Context, lang: String, dest: File): Boolean {        val tmp = File(dest.parent, dest.name + ".tmp")
        try {
            context.assets.open("tessdata/$lang.traineddata").use { inp ->
                tmp.outputStream().use { out -> inp.copyTo(out) }
            }
            if (tmp.length() < MIN_TRAINEDDATA_BYTES) {
                throw IOException("bundled $lang.traineddata too small (${tmp.length()} bytes)")
            }
            if (!tmp.renameTo(dest)) throw IOException("rename failed: ${dest.name}")
            Log.d("LLDroid", "Tesseract: copied $lang.traineddata from assets (${dest.length()} bytes)")
            return true
        } catch (e: Exception) {
            Log.w("LLDroid", "Tesseract: no bundled $lang.traineddata (${e.message}), downloading")
            return false
        } finally {
            tmp.delete()
        }
    }

    private fun download(url: String, dest: File) {
        val tmp = File(dest.parent, dest.name + ".tmp")
        try {
            val req = Request.Builder().url(url).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for $url")
                val body = resp.body ?: throw IOException("empty body: $url")
                tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
            }
            if (tmp.length() < MIN_TRAINEDDATA_BYTES) {
                throw IOException("downloaded ${dest.name} is too small (${tmp.length()} bytes)")
            }
            if (!tmp.renameTo(dest)) throw IOException("rename failed: ${dest.name}")
        } finally {
            tmp.delete()
        }
        Log.d("LLDroid", "Tesseract: downloaded ${dest.name} (${dest.length()} bytes)")
    }

    @Synchronized
    fun invalidateCache() {
        cacheText = null
        cacheAt = 0L
    }

    @Synchronized
    fun getUiSummary(bitmap: Bitmap, debugDir: File? = null): String {
        val now = System.currentTimeMillis()
        cacheText?.let { if (now - cacheAt < CACHE_TTL_MS) return it }
        val tess = api ?: return AppText.f("(OCR не готов: {0})", statusText())
        if (DEBUG_SHOT) debugDir?.let { saveDebugShot(bitmap, it) }
        return try {
            tess.setImage(bitmap)
            val wholeText = tess.getUTF8Text().orEmpty()
            val it = tess.resultIterator
            if (it == null) {
                Log.e("LLDroid", "Tesseract: resultIterator is null")
                return if (wholeText.isBlank()) {
                    AppText.t("(OCR ошибка: нет результата)")
                } else {
                    wholeText
                }
            }
            val sb = StringBuilder()
            var idx = 0
            try {
                it.begin()
                do {
                    if (idx >= MAX_WORDS) break
                    val txt = it.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)?.trim().orEmpty()
                    if (txt.isEmpty()) continue
                    val box = it.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD) ?: continue
                    val cx = box.centerX()
                    val cy = box.centerY()
                    val w = box.width()
                    val h = box.height()
                    val label = if (txt.length > 50) txt.take(47) + "..." else txt
                    sb.appendLine("[$idx] TXT \"$label\" @ ($cx,$cy) ${w}x$h")
                    idx++
                } while (it.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
            } finally {
                it.delete()
            }
            if (idx == 0) sb.appendLine(AppText.t("(OCR не нашёл текст)"))
            val conf = try { tess.meanConfidence() } catch (_: Exception) { -1 }
            Log.d("LLDroid", "Tesseract: $idx слов, confidence=$conf")
            sb.toString().also { cacheText = it; cacheAt = now }
        } catch (e: Exception) {
            Log.e("LLDroid", "Tesseract OCR error: ${e.message}")
            AppText.f("(OCR ошибка: {0})", e.message ?: "")
        }
    }

    private fun saveDebugShot(bitmap: Bitmap, dir: File) {
        try {
            dir.mkdirs()
            File(dir, "ocr_debug.png").outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            var dark = 0
            val total = 200
            for (i in 0 until total) {
                val x = (i * bitmap.width / total) % bitmap.width
                val y = (i * 7919 % bitmap.height + bitmap.height) % bitmap.height
                val p = bitmap.getPixel(x, y)
                val lum = (0.299 * ((p shr 16) and 0xFF) +
                        0.587 * ((p shr 8) and 0xFF) +
                        0.114 * (p and 0xFF)) / 255.0
                if (lum < 0.05) dark++
            }
            Log.d("LLDroid", "Tesseract: кадр ${bitmap.width}x${bitmap.height}, тёмных проб=$dark/$total")
        } catch (e: Exception) {
            Log.w("LLDroid", "Tesseract: debug shot failed: ${e.message}")
        }
    }

    @Synchronized
    fun close() {
        // Invalidate any in-flight init coroutine; it checks the generation
        // before publishing api/Ready and recycles its TessBaseAPI if stale.
        initGeneration++
        try { initJob?.cancel() } catch (_: Exception) {}
        try { api?.recycle() } catch (_: Exception) {}
        api = null
        initJob = null
        cacheText = null
        statusState.value = Status.Idle
    }
}
