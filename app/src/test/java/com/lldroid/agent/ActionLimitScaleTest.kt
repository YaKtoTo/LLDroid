package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ActionLimitScaleTest {
    @Test
    fun scaleHasOneExtraDivisionAfterFiveHundred() {
        assertEquals(510, ActionLimitScale.UNLIMITED_POSITION)
        assertEquals(49, ActionLimitScale.SLIDER_STEPS)
    }

    @Test
    fun defaultsAreUnchanged() {
        assertEquals(10, SettingsManager.MIN_ACTION_LIMIT)
        assertEquals(500, SettingsManager.MAX_ACTION_LIMIT)
        assertEquals(100, SettingsManager.DEFAULT_ACTION_LIMIT)
        assertEquals(Int.MAX_VALUE, SettingsManager.UNLIMITED_ACTION_LIMIT)
        assertEquals(100, ActionLimitScale.limitForPosition(100))
    }

    @Test
    fun regularPositionsMapToTheirLimits() {
        assertEquals(10, ActionLimitScale.limitForPosition(10))
        assertEquals(100, ActionLimitScale.limitForPosition(100))
        assertEquals(500, ActionLimitScale.limitForPosition(500))
    }

    @Test
    fun unlimitedPositionMapsToUnlimitedLimit() {
        assertEquals(
            SettingsManager.UNLIMITED_ACTION_LIMIT,
            ActionLimitScale.limitForPosition(510),
        )
    }

    @Test
    fun unlimitedLimitMapsToLastPosition() {
        assertEquals(
            510,
            ActionLimitScale.positionForLimit(SettingsManager.UNLIMITED_ACTION_LIMIT),
        )
        assertEquals(500, ActionLimitScale.positionForLimit(500))
    }

    @Test
    fun rawSliderValueSnapsToNearestDivision() {
        assertEquals(100, ActionLimitScale.snapPosition(104f))
        assertEquals(110, ActionLimitScale.snapPosition(106f))
        assertEquals(510, ActionLimitScale.snapPosition(508f))
    }

    @Test
    fun storedLimitIsClampedInsideRegularRange() {
        assertEquals(10, ActionLimitScale.positionForLimit(0))
        assertEquals(500, ActionLimitScale.positionForLimit(9_999))
    }

    @Test
    fun tickIndexChangesOncePerDivision() {
        val ticks = (10..510 step 10).map { ActionLimitScale.tickIndex(it) }
        assertEquals(51, ticks.size)
        assertEquals(51, ticks.distinct().size)
        assertEquals(0, ActionLimitScale.tickIndex(10))
        assertEquals(50, ActionLimitScale.tickIndex(510))
        assertNotEquals(
            ActionLimitScale.tickIndex(500),
            ActionLimitScale.tickIndex(510),
        )
    }
}
