package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Test

class ActionLimitScaleTest {
    @Test
    fun scaleHasFiftyPositions() {
        assertEquals(50, ActionLimitScale.POSITIONS)
        assertEquals(49, ActionLimitScale.MAX_INDEX)
    }

    @Test
    fun defaultsAreUnchanged() {
        assertEquals(10, SettingsManager.MIN_ACTION_LIMIT)
        assertEquals(500, SettingsManager.MAX_ACTION_LIMIT)
        assertEquals(100, SettingsManager.DEFAULT_ACTION_LIMIT)
        assertEquals(Int.MAX_VALUE, SettingsManager.UNLIMITED_ACTION_LIMIT)
    }

    @Test
    fun firstMiddleAndLastPositions() {
        assertEquals(10, ActionLimitScale.limitForIndex(0))
        assertEquals(100, ActionLimitScale.limitForIndex(9))
        assertEquals(500, ActionLimitScale.limitForIndex(49))
    }

    @Test
    fun limitsMapBackToTheirIndices() {
        assertEquals(0, ActionLimitScale.indexForLimit(10))
        assertEquals(9, ActionLimitScale.indexForLimit(100))
        assertEquals(49, ActionLimitScale.indexForLimit(500))
    }

    @Test
    fun unlimitedMapsToLastFinitePosition() {
        assertEquals(
            ActionLimitScale.MAX_INDEX,
            ActionLimitScale.indexForLimit(SettingsManager.UNLIMITED_ACTION_LIMIT),
        )
    }

    @Test
    fun everyIndexAddsExactlyTen() {
        for (index in 0 until ActionLimitScale.MAX_INDEX) {
            assertEquals(
                10,
                ActionLimitScale.limitForIndex(index + 1) -
                    ActionLimitScale.limitForIndex(index),
            )
        }
    }

    @Test
    fun outOfRangeValuesClamp() {
        assertEquals(10, ActionLimitScale.limitForIndex(-5))
        assertEquals(500, ActionLimitScale.limitForIndex(999))
        assertEquals(0, ActionLimitScale.indexForLimit(0))
        assertEquals(49, ActionLimitScale.indexForLimit(9_999))
    }
}
