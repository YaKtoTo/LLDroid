package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenDiffCoreTest {
    @Test
    fun identicalFramesHaveNoChanges() {
        val grid = IntArray(20) { 100 }
        val diff = ScreenDiffCore.diff(grid, grid.copyOf(), 4, 5)
        assertEquals(0, diff.changedCells)
        assertTrue(diff.regions.isEmpty())
        assertEquals(0, ScreenDiffCore.percent(diff.changedCells, diff.totalCells))
    }

    @Test
    fun singleCellChangeBecomesRegion() {
        val prev = IntArray(100) { 50 }
        val cur = prev.copyOf()
        cur[2 * 10 + 3] = 200
        val diff = ScreenDiffCore.diff(prev, cur, 10, 10)
        assertEquals(1, diff.changedCells)
        assertEquals(1, diff.regions.size)
        val r = diff.regions.first()
        assertEquals(3, r.left)
        assertEquals(2, r.top)
        assertEquals(4, r.right)
        assertEquals(3, r.bottom)
        assertEquals(1, ScreenDiffCore.percent(diff.changedCells, diff.totalCells))
    }

    @Test
    fun thresholdIgnoresSmallNoise() {
        val prev = IntArray(9) { 100 }
        val cur = prev.copyOf()
        cur[4] = 120
        assertEquals(0, ScreenDiffCore.diff(prev, cur, 3, 3, threshold = 28).changedCells)
        assertEquals(1, ScreenDiffCore.diff(prev, cur, 3, 3, threshold = 10).changedCells)
    }

    @Test
    fun connectedCellsMergeAndSeparateRegionsStayApart() {
        val prev = IntArray(100) { 10 }
        val cur = prev.copyOf()
        // Две соседние ячейки в (1,1)-(2,1) и отдельная в (8,8).
        cur[1 * 10 + 1] = 200
        cur[1 * 10 + 2] = 200
        cur[8 * 10 + 8] = 200
        val diff = ScreenDiffCore.diff(prev, cur, 10, 10)
        assertEquals(3, diff.changedCells)
        assertEquals(2, diff.regions.size)
        val largest = diff.regions[0]
        assertEquals(ScreenRegion(1, 1, 3, 2), largest)
        assertEquals(ScreenRegion(8, 8, 9, 9), diff.regions[1])
    }

    @Test
    fun regionsAreCappedAtEight() {
        val prev = IntArray(400) { 0 }
        val cur = prev.copyOf()
        // 10 разнесённых одиночных ячеек в сетке 40×10.
        for (i in 0 until 10) {
            val x = (i % 5) * 8 + 1
            val y = (i / 5) * 5 + 1
            cur[y * 40 + x] = 255
        }
        val diff = ScreenDiffCore.diff(prev, cur, 40, 10)
        assertEquals(10, diff.changedCells)
        assertEquals(8, diff.regions.size)
    }
}
