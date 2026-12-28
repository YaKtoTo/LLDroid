package com.lldroid.agent

import android.graphics.Bitmap
import kotlin.math.abs

data class ScreenRegion(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Int get() = width * height
}

data class ScreenDiffResult(
    val baseline: Boolean,
    val percent: Int,
    val changedCells: Int,
    val totalCells: Int,
    val regions: List<ScreenRegion>,
)

/** Чистая логика попиксельного (по сетке) сравнения кадров — тестируется на JVM. */
object ScreenDiffCore {
    data class GridDiff(
        val changedCells: Int,
        val totalCells: Int,
        val regions: List<ScreenRegion>,
    )

    fun percent(changed: Int, total: Int): Int =
        if (total <= 0) 0 else (changed * 100L / total).toInt()

    /**
     * Сравнивает две сетки яркости w×h. Возвращает число изменённых ячеек и
     * связные области изменений (в координатах сетки), отсортированные по площади.
     */
    fun diff(
        previous: IntArray,
        current: IntArray,
        width: Int,
        height: Int,
        threshold: Int = 28,
    ): GridDiff {
        require(previous.size == width * height && current.size == width * height)
        val changed = BooleanArray(width * height)
        var count = 0
        for (i in 0 until width * height) {
            if (abs(current[i] - previous[i]) > threshold) {
                changed[i] = true
                count++
            }
        }
        if (count == 0) return GridDiff(0, width * height, emptyList())
        val visited = BooleanArray(width * height)
        val regions = ArrayList<ScreenRegion>()
        val queue = IntArray(width * height)
        for (start in 0 until width * height) {
            if (!changed[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            while (head < tail) {
                val cur = queue[head++]
                val x = cur % width
                val y = cur / width
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                fun visit(nx: Int, ny: Int) {
                    if (nx !in 0 until width || ny !in 0 until height) return
                    val idx = ny * width + nx
                    if (changed[idx] && !visited[idx]) {
                        visited[idx] = true
                        queue[tail++] = idx
                    }
                }
                visit(x - 1, y)
                visit(x + 1, y)
                visit(x, y - 1)
                visit(x, y + 1)
            }
            regions += ScreenRegion(minX, minY, maxX + 1, maxY + 1)
        }
        return GridDiff(
            changedCells = count,
            totalCells = width * height,
            regions = regions.sortedByDescending { it.area }.take(8),
        )
    }
}

/**
 * Хранит последний кадр для `screen_diff` (сетка 36×64) и сопоставляет
 * изменения с прямоугольниками в реальных пикселях экрана.
 */
object ScreenDiffTracker {
    private const val GRID_W = 36
    private const val GRID_H = 64
    private var lastGrid: IntArray? = null
    private var lastScreenW = 0
    private var lastScreenH = 0

    @Synchronized
    fun reset() {
        lastGrid = null
        lastScreenW = 0
        lastScreenH = 0
    }

    @Synchronized
    fun compare(bitmap: Bitmap, threshold: Int = 28): ScreenDiffResult {
        val screenW = bitmap.width
        val screenH = bitmap.height
        if (screenW <= 0 || screenH <= 0) {
            return ScreenDiffResult(false, 0, 0, 0, emptyList())
        }
        val scaled = Bitmap.createScaledBitmap(bitmap, GRID_W, GRID_H, true)
        val pixels = IntArray(GRID_W * GRID_H)
        try {
            scaled.getPixels(pixels, 0, GRID_W, 0, 0, GRID_W, GRID_H)
        } finally {
            if (scaled !== bitmap) runCatching { scaled.recycle() }
        }
        val grid = IntArray(GRID_W * GRID_H) { i ->
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            (r * 299 + g * 587 + b * 114) / 1000
        }
        val previous = lastGrid
        val prevW = lastScreenW
        val prevH = lastScreenH
        lastGrid = grid
        lastScreenW = screenW
        lastScreenH = screenH
        if (previous == null || prevW != screenW || prevH != screenH) {
            return ScreenDiffResult(true, 0, 0, GRID_W * GRID_H, emptyList())
        }
        val diff = ScreenDiffCore.diff(previous, grid, GRID_W, GRID_H, threshold)
        val regions = diff.regions.map { region ->
            ScreenRegion(
                left = region.left * screenW / GRID_W,
                top = region.top * screenH / GRID_H,
                right = region.right * screenW / GRID_W,
                bottom = region.bottom * screenH / GRID_H,
            )
        }
        return ScreenDiffResult(
            baseline = false,
            percent = ScreenDiffCore.percent(diff.changedCells, diff.totalCells),
            changedCells = diff.changedCells,
            totalCells = diff.totalCells,
            regions = regions,
        )
    }
}
