package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Кольцевой буфер последних кадров (сетка яркости [FrameSample]) и их метаданных
 * для сравнения N/N-1. Сравнение использует общий [ScreenDiffFrameDiffer] поверх
 * [ScreenDiffCore] из ScreenDiff.kt.
 *
 * Дубли (кадр без изменений относительно предыдущего принятого) не попадают в
 * кольцо и учитываются в [skippedDuplicates], но для них тоже возвращаются
 * метаданные (`duplicate=true`, `index` равен индексу кадра-дубликата).
 */

data class FrameMetadata(
    val index: Int,
    val timestampMs: Long,
    val changedPercent: Int,
    val changedCells: Int,
    val totalCells: Int,
    val regions: List<ScreenRegion>,
    val duplicate: Boolean,
    val baseline: Boolean,
    val gridWidth: Int,
    val gridHeight: Int,
    val screenWidth: Int,
    val screenHeight: Int,
) {
    fun toJson(): JSONObject {
        val regionsJson = JSONArray()
        for (region in regions) {
            regionsJson.put(
                JSONObject()
                    .put("left", region.left)
                    .put("top", region.top)
                    .put("right", region.right)
                    .put("bottom", region.bottom)
                    .put("width", region.width)
                    .put("height", region.height),
            )
        }
        return JSONObject()
            .put("index", index)
            .put("timestamp_ms", timestampMs)
            .put("changed_percent", changedPercent)
            .put("changed_cells", changedCells)
            .put("total_cells", totalCells)
            .put("duplicate", duplicate)
            .put("baseline", baseline)
            .put("grid", JSONObject().put("width", gridWidth).put("height", gridHeight))
            .put("screen", JSONObject().put("width", screenWidth).put("height", screenHeight))
            .put("regions", regionsJson)
    }

    companion object {
        fun fromJson(json: JSONObject): FrameMetadata {
            val regions = ArrayList<ScreenRegion>()
            val regionsJson = json.optJSONArray("regions")
            if (regionsJson != null) {
                for (i in 0 until regionsJson.length()) {
                    val r = regionsJson.optJSONObject(i) ?: continue
                    regions += ScreenRegion(
                        left = r.optInt("left", 0),
                        top = r.optInt("top", 0),
                        right = r.optInt("right", 0),
                        bottom = r.optInt("bottom", 0),
                    )
                }
            }
            val grid = json.optJSONObject("grid")
            val screen = json.optJSONObject("screen")
            val gridWidth = grid?.optInt("width", 0) ?: 0
            val gridHeight = grid?.optInt("height", 0) ?: 0
            return FrameMetadata(
                index = json.optInt("index", -1),
                timestampMs = json.optLong("timestamp_ms", 0L),
                changedPercent = json.optInt("changed_percent", 0),
                changedCells = json.optInt("changed_cells", 0),
                totalCells = json.optInt("total_cells", 0),
                regions = regions,
                duplicate = json.optBoolean("duplicate", false),
                baseline = json.optBoolean("baseline", false),
                gridWidth = gridWidth,
                gridHeight = gridHeight,
                screenWidth = screen?.optInt("width", gridWidth) ?: gridWidth,
                screenHeight = screen?.optInt("height", gridHeight) ?: gridHeight,
            )
        }
    }
}

data class FrameRecord(
    val frame: FrameSample,
    val metadata: FrameMetadata,
)

data class FrameRingPushResult(
    val accepted: Boolean,
    val duplicate: Boolean,
    val metadata: FrameMetadata,
    val diff: FrameDiff?,
    val ringSize: Int,
    val record: FrameRecord? = null,
)

class ScreenFrameRing(
    val capacity: Int = 8,
    val threshold: Int = 28,
    val duplicatePercent: Int = 0,
    private val differ: FrameDiffer = ScreenDiffFrameDiffer,
) {
    init {
        require(capacity >= 1) { "capacity must be >= 1" }
        require(threshold in 0..255) { "threshold must be in 0..255" }
        require(duplicatePercent in 0..100) { "duplicatePercent must be in 0..100" }
    }

    private val ring = ArrayDeque<FrameRecord>()
    private var lastAcceptedFrame: FrameSample? = null
    private var lastAcceptedMetadata: FrameMetadata? = null
    private var lastResult: FrameRingPushResult? = null
    private var nextIndex: Int = 0

    var totalPushed: Int = 0
        private set

    var skippedDuplicates: Int = 0
        private set

    val size: Int get() = ring.size

    val isEmpty: Boolean get() = ring.isEmpty()

    /** Последние кадры от старейшего к новейшему. */
    fun snapshot(): List<FrameRecord> = ring.toList()

    fun latest(): FrameRecord? = ring.lastOrNull()

    /** Предыдущий сохранённый кадр (N-1 относительно [latest]). */
    fun previous(): FrameRecord? = if (ring.size >= 2) ring[ring.size - 2] else null

    fun latestMetadata(): FrameMetadata? = ring.lastOrNull()?.metadata

    fun previousMetadata(): FrameMetadata? = previous()?.metadata

    /** Результат последнего [push], включая пропущенный дубль. */
    fun lastComparison(): FrameRingPushResult? = lastResult

    fun lastDiff(): FrameDiff? = lastResult?.diff

    /**
     * Добавляет кадр в буфер. Сравнивает его с предыдущим принятым кадром;
     * при отсутствии изменений (или изменениях не выше [duplicatePercent]) кадр
     * считается дубликатом и не сохраняется в кольце.
     */
    fun push(frame: FrameSample, timestampMs: Long): FrameRingPushResult {
        totalPushed++
        val previousFrame = lastAcceptedFrame
        if (previousFrame == null) {
            val metadata = FrameMetadata(
                index = nextIndex,
                timestampMs = timestampMs,
                changedPercent = 0,
                changedCells = 0,
                totalCells = frame.cells.size,
                regions = emptyList(),
                duplicate = false,
                baseline = true,
                gridWidth = frame.gridWidth,
                gridHeight = frame.gridHeight,
                screenWidth = frame.screenWidth,
                screenHeight = frame.screenHeight,
            )
            val record = FrameRecord(frame, metadata)
            accept(record)
            val result = FrameRingPushResult(
                accepted = true,
                duplicate = false,
                metadata = metadata,
                diff = null,
                ringSize = ring.size,
                record = record,
            )
            lastResult = result
            return result
        }

        val diff = differ.diff(previousFrame, frame, threshold)
        val duplicate = !diff.gridSizeChanged && (
            diff.changedCells == 0 ||
                (duplicatePercent > 0 && diff.percent <= duplicatePercent)
            )
        if (duplicate) {
            skippedDuplicates++
            val metadata = FrameMetadata(
                index = lastAcceptedMetadata?.index ?: 0,
                timestampMs = timestampMs,
                changedPercent = diff.percent,
                changedCells = diff.changedCells,
                totalCells = diff.totalCells,
                regions = diff.regions,
                duplicate = true,
                baseline = false,
                gridWidth = frame.gridWidth,
                gridHeight = frame.gridHeight,
                screenWidth = frame.screenWidth,
                screenHeight = frame.screenHeight,
            )
            val result = FrameRingPushResult(
                accepted = false,
                duplicate = true,
                metadata = metadata,
                diff = diff,
                ringSize = ring.size,
                record = null,
            )
            lastResult = result
            return result
        }

        val metadata = FrameMetadata(
            index = nextIndex,
            timestampMs = timestampMs,
            changedPercent = diff.percent,
            changedCells = diff.changedCells,
            totalCells = diff.totalCells,
            regions = diff.regions,
            duplicate = false,
            baseline = false,
            gridWidth = frame.gridWidth,
            gridHeight = frame.gridHeight,
            screenWidth = frame.screenWidth,
            screenHeight = frame.screenHeight,
        )
        val record = FrameRecord(frame, metadata)
        accept(record)
        val result = FrameRingPushResult(
            accepted = true,
            duplicate = false,
            metadata = metadata,
            diff = diff,
            ringSize = ring.size,
            record = record,
        )
        lastResult = result
        return result
    }

    /** Удобный вызов [push] по сырой сетке яркости. */
    fun pushGrid(
        cells: IntArray,
        gridWidth: Int,
        gridHeight: Int,
        timestampMs: Long,
        screenWidth: Int = gridWidth,
        screenHeight: Int = gridHeight,
    ): FrameRingPushResult {
        return push(
            FrameSample(
                cells = cells,
                gridWidth = gridWidth,
                gridHeight = gridHeight,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
            ),
            timestampMs,
        )
    }

    /** Пересчитывает diff между последними двумя сохранёнными кадрами (N/N-1). */
    fun compareLatest(threshold: Int = this.threshold): FrameDiff? {
        val prev = previous() ?: return null
        val last = latest() ?: return null
        return differ.diff(prev.frame, last.frame, threshold.coerceIn(0, 255))
    }

    fun clear() {
        ring.clear()
        lastAcceptedFrame = null
        lastAcceptedMetadata = null
        lastResult = null
        nextIndex = 0
        totalPushed = 0
        skippedDuplicates = 0
    }

    /** Экспорт метаданных кольца и последнего сравнения. */
    fun exportMetadataJson(): JSONObject = exportJson(includePixels = false)

    /**
     * Экспорт состояния кольца в JSON. При `includePixels=true` каждый кадр
     * дополняется массивом яркостей `cells`.
     */
    fun exportJson(includePixels: Boolean = false): JSONObject {
        val framesJson = JSONArray()
        for (record in ring) {
            val frameJson = record.metadata.toJson()
            if (includePixels) {
                frameJson.put("cells", JSONArray().apply { record.frame.cells.forEach { put(it) } })
            }
            framesJson.put(frameJson)
        }
        val json = JSONObject()
            .put("capacity", capacity)
            .put("size", ring.size)
            .put("threshold", threshold)
            .put("duplicate_percent", duplicatePercent)
            .put("total_pushed", totalPushed)
            .put("skipped_duplicates", skippedDuplicates)
            .put("frames", framesJson)
        val last = lastResult
        if (last != null) {
            val lastJson = last.metadata.toJson()
                .put("accepted", last.accepted)
                .put("grid_size_changed", last.diff?.gridSizeChanged ?: false)
            json.put("last_comparison", lastJson)
        } else {
            json.put("last_comparison", JSONObject.NULL)
        }
        return json
    }

    fun exportJsonString(includePixels: Boolean = false): String =
        exportJson(includePixels).toString()

    private fun accept(record: FrameRecord) {
        if (ring.size >= capacity) ring.removeFirst()
        ring.addLast(record)
        lastAcceptedFrame = record.frame
        lastAcceptedMetadata = record.metadata
        nextIndex = record.metadata.index + 1
    }
}
