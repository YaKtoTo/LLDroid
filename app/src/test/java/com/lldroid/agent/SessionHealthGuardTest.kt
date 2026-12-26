package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionHealthGuardTest {
    private class FakeClock(var now: Long = 0L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    private fun guard(
        clock: FakeClock,
        graceMs: Long = SessionHealthGuard.DEFAULT_GRACE_MS,
        device: DeviceProfile = DeviceProfile.GENERIC,
    ) = SessionHealthGuard(graceMs = graceMs, clock = { clock.now }, device = device)

    @Test
    fun initialStateIsHonestAccessibilityNotConnected() {
        val clock = FakeClock()
        val g = guard(clock)
        val s = g.status()
        assertEquals(SessionHealthState.DISCONNECTED, s.state)
        assertFalse(s.connected)
        assertFalse(s.canAct)
        assertTrue(s.shouldAbortRun)
        assertFalse(s.retryable)
        assertEquals(SessionHealthGuard.ERROR_ACCESSIBILITY_NOT_CONNECTED, s.errorCode)
        assertEquals(SessionHealthGuard.REASON_SERVICE_LOST, s.reasonCode)
        assertTrue(s.userMessage.orEmpty().contains("accessibility_not_connected"))
        assertNotNull(s.oemHint)
        assertTrue(s.steps.isNotEmpty())
        assertTrue(s.actions.isNotEmpty())
        assertEquals(0L, s.graceRemainingMs)
        assertNull(s.retryAfterMs)
        assertNull(g.captureEpoch())
        assertFalse(g.isEpochCurrent(0L))
        assertFalse(g.canAct())
        assertTrue(g.shouldAbortRun())
    }

    @Test
    fun lossBeforeFirstConnectionNeverGetsGrace() {
        val clock = FakeClock()
        val g = guard(clock)
        val s = g.onAccessibilityLost()
        assertEquals(SessionHealthState.DISCONNECTED, s.state)
        assertTrue(s.shouldAbortRun)
        assertFalse(s.retryable)
        clock.advance(100)
        assertEquals(SessionHealthState.DISCONNECTED, g.status().state)
    }

    @Test
    fun connectStartsEpochAndDuplicateConnectIsIdempotent() {
        val clock = FakeClock()
        val g = guard(clock)
        val connected = g.onServiceConnected()
        assertEquals(SessionHealthState.CONNECTED, connected.state)
        assertTrue(connected.connected)
        assertTrue(connected.canAct)
        assertFalse(connected.shouldAbortRun)
        assertFalse(connected.retryable)
        assertNull(connected.errorCode)
        assertNull(connected.reasonCode)
        assertNull(connected.userMessage)
        assertTrue(connected.actions.isEmpty())
        assertTrue(connected.steps.isEmpty())
        assertEquals(1L, connected.epoch)
        assertEquals(1L, g.captureEpoch())
        assertTrue(g.isEpochCurrent(1L))
        assertTrue(g.acceptEvent(1L))
        assertNull(g.toolErrorJson())

        val again = g.onServiceConnected()
        assertEquals(1L, again.epoch)
        assertEquals(1L, g.captureEpoch())
    }

    @Test
    fun shortLossWithinGraceRecoversAndDropsOldEpoch() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        val oldEpoch = g.captureEpoch()!!
        assertEquals(1L, oldEpoch)

        val lost = g.onAccessibilityLost("service_unbound")
        assertEquals(SessionHealthState.RECONNECTING, lost.state)
        assertFalse(lost.connected)
        assertFalse(lost.canAct)
        assertFalse(lost.shouldAbortRun)
        assertTrue(lost.retryable)
        assertEquals(SessionHealthGuard.ERROR_ACCESSIBILITY_NOT_CONNECTED, lost.errorCode)
        assertEquals(SessionHealthGuard.REASON_SERVICE_LOST, lost.reasonCode)
        assertEquals(3_000L, lost.graceRemainingMs)
        assertEquals(3_000L, lost.retryAfterMs)
        assertEquals("service_unbound", lost.detail)
        assertEquals(2L, lost.epoch)
        assertNotNull(lost.userMessage)
        assertTrue(lost.actions.isNotEmpty())

        // Во время grace старые батчи/события уже недействительны.
        assertNull(g.captureEpoch())
        assertFalse(g.isEpochCurrent(oldEpoch))
        assertFalse(g.acceptEvent(oldEpoch))

        clock.advance(1_500L)
        val mid = g.status()
        assertEquals(SessionHealthState.RECONNECTING, mid.state)
        assertEquals(1_500L, mid.graceRemainingMs)
        assertTrue(mid.retryable)

        val reconnected = g.onServiceConnected()
        assertEquals(SessionHealthState.CONNECTED, reconnected.state)
        assertEquals(3L, reconnected.epoch)
        // Нет «догоняющего» replay: эпоха до разрыва навсегда устарела.
        assertFalse(g.isEpochCurrent(oldEpoch))
        val newEpoch = g.captureEpoch()!!
        assertEquals(3L, newEpoch)
        assertTrue(g.isEpochCurrent(newEpoch))
        assertTrue(g.acceptEvent(newEpoch))
    }

    @Test
    fun graceExpiresAtThreeSecondsIntoHonestError() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        g.onAccessibilityLost()

        clock.advance(2_999L)
        val stillGrace = g.status()
        assertEquals(SessionHealthState.RECONNECTING, stillGrace.state)
        assertTrue(stillGrace.retryable)
        assertEquals(1L, stillGrace.graceRemainingMs)
        assertFalse(stillGrace.shouldAbortRun)

        clock.advance(1L)
        val expired = g.status()
        assertEquals(SessionHealthState.DISCONNECTED, expired.state)
        assertFalse(expired.connected)
        assertFalse(expired.retryable)
        assertTrue(expired.shouldAbortRun)
        assertEquals(SessionHealthGuard.ERROR_ACCESSIBILITY_NOT_CONNECTED, expired.errorCode)
        assertEquals(SessionHealthGuard.REASON_SERVICE_LOST, expired.reasonCode)
        assertEquals(0L, expired.graceRemainingMs)
        assertNull(expired.retryAfterMs)
        assertTrue(expired.userMessage.orEmpty().contains("accessibility_not_connected"))
        assertTrue(expired.steps.isNotEmpty())
        assertTrue(expired.actions.isNotEmpty())
        assertEquals(3L, expired.epoch)
        assertNull(g.captureEpoch())

        val json = g.toolErrorJson()
        assertNotNull(json)
        assertFalse(json!!.getBoolean("ok"))
        val error = json.getJSONObject("error")
        assertEquals("accessibility_not_connected", error.getString("code"))
        assertFalse(error.getBoolean("retryable"))
        assertTrue(error.getString("hint").isNotBlank())
        assertEquals(json.toString(), g.toolErrorMessage())
    }

    @Test
    fun repeatedLossSignalDoesNotExtendGrace() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        g.onAccessibilityLost()
        clock.advance(2_000L)
        val repeated = g.onAccessibilityLost("again")
        assertEquals(SessionHealthState.RECONNECTING, repeated.state)
        assertEquals(1_000L, repeated.graceRemainingMs)
        clock.advance(999L)
        assertEquals(SessionHealthState.RECONNECTING, g.status().state)
        clock.advance(1L)
        assertEquals(SessionHealthState.DISCONNECTED, g.status().state)
    }

    @Test
    fun reconnectAfterGraceExpiryGivesFreshEpoch() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        val old = g.captureEpoch()!!
        g.onAccessibilityLost()
        clock.advance(3_000L)
        val expired = g.status()
        assertEquals(SessionHealthState.DISCONNECTED, expired.state)
        val afterExpiryEpoch = expired.epoch

        val reconnected = g.onServiceConnected()
        assertEquals(SessionHealthState.CONNECTED, reconnected.state)
        assertTrue(reconnected.epoch > afterExpiryEpoch)
        assertTrue(reconnected.epoch > old)
        assertFalse(g.isEpochCurrent(old))
        assertTrue(g.isEpochCurrent(reconnected.epoch))
    }

    @Test
    fun toolErrorDuringGraceIsRetryable() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        g.onAccessibilityLost()
        clock.advance(500L)

        val json = g.toolErrorJson()!!
        val error = json.getJSONObject("error")
        assertEquals("accessibility_not_connected", error.getString("code"))
        assertTrue(error.getBoolean("retryable"))
        assertTrue(error.getString("hint").contains("reconnecting"))
        assertEquals(json.toString(), g.toolErrorMessage())

        clock.advance(2_500L)
        val expired = g.toolErrorJson()!!
        assertFalse(expired.getJSONObject("error").getBoolean("retryable"))
    }

    @Test
    fun zeroGraceExpiresImmediately() {
        val clock = FakeClock()
        val g = guard(clock, graceMs = 0L)
        g.onServiceConnected()
        val lost = g.onAccessibilityLost()
        assertEquals(SessionHealthState.DISCONNECTED, lost.state)
        assertTrue(lost.shouldAbortRun)
        assertFalse(lost.retryable)
    }

    @Test
    fun refreshTracksActualServiceAvailability() {
        val clock = FakeClock()
        val g = guard(clock)
        val on = g.refresh(true)
        assertEquals(SessionHealthState.CONNECTED, on.state)
        val epoch1 = g.captureEpoch()!!

        val off = g.refresh(false)
        assertEquals(SessionHealthState.RECONNECTING, off.state)
        assertFalse(g.isEpochCurrent(epoch1))

        clock.advance(1_000L)
        val back = g.refresh(true)
        assertEquals(SessionHealthState.CONNECTED, back.state)
        assertFalse(g.isEpochCurrent(epoch1))
        assertTrue(g.isEpochCurrent(back.epoch))

        g.refresh(false)
        clock.advance(3_000L)
        val dead = g.refresh(false)
        assertEquals(SessionHealthState.DISCONNECTED, dead.state)
        assertTrue(dead.shouldAbortRun)
    }

    @Test
    fun securityExceptionAndInjectEventsAreDetected() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        val old = g.captureEpoch()!!

        val denied = g.recordException(
            SecurityException("Permission Denial: inject_events requires INJECT_EVENTS"),
        )
        assertNotNull(denied)
        assertEquals(SessionHealthState.DISCONNECTED, denied!!.state)
        assertEquals(SessionHealthGuard.REASON_INJECT_EVENTS_DENIED, denied.reasonCode)
        assertEquals(SessionHealthGuard.ERROR_ACCESSIBILITY_NOT_CONNECTED, denied.errorCode)
        assertFalse(denied.retryable)
        assertTrue(denied.shouldAbortRun)
        assertTrue(denied.detail.orEmpty().contains("INJECT_EVENTS"))
        assertTrue(denied.userMessage.orEmpty().contains("INJECT_EVENTS"))
        assertTrue(denied.epoch > old)
        assertFalse(g.isEpochCurrent(old))

        // Несвязанное исключение не переводит guard в ошибку.
        val clock2 = FakeClock()
        val g2 = guard(clock2)
        g2.onServiceConnected()
        assertNull(g2.recordException(IllegalStateException("socket timeout")))
        assertEquals(SessionHealthState.CONNECTED, g2.status().state)

        // Сообщение без исключения (из dispatchGesture/лога) тоже детектится.
        val byMessage = g2.recordFailureMessage("java.lang.SecurityException: not allowed to inject events")
        assertNotNull(byMessage)
        assertEquals(SessionHealthGuard.REASON_INJECT_EVENTS_DENIED, byMessage!!.reasonCode)

        // Обёрнутое исключение в cause-цепочке.
        val clock3 = FakeClock()
        val g3 = guard(clock3)
        g3.onServiceConnected()
        val wrapped = g3.recordException(
            RuntimeException("dispatch failed", SecurityException("denied")),
        )
        assertNotNull(wrapped)
        assertEquals(SessionHealthState.DISCONNECTED, wrapped!!.state)

        // Текстовая классификация.
        assertNotNull(SessionHealthGuard.classifyFailureMessage("INJECT_EVENTS"))
        assertNotNull(
            SessionHealthGuard.classifyFailureMessage("AccessibilityService is not connected"),
        )
        assertNotNull(
            SessionHealthGuard.classifyFailureMessage("", isSecurityException = true),
        )
        assertNull(SessionHealthGuard.classifyFailureMessage("network timeout"))
        assertNull(SessionHealthGuard.classifyFailureMessage(null))
    }

    @Test
    fun injectionDeniedErrorJsonCarriesVendorToolHint() {
        val clock = FakeClock()
        val g = guard(
            clock,
            device = DeviceProfile(
                manufacturer = "Xiaomi",
                brand = "Xiaomi",
                model = "2311DRK48C",
                sdkInt = 35,
                fingerprint = "Xiaomi/hyperos/miui",
            ),
        )
        g.onServiceConnected()
        g.recordException(SecurityException("INJECT_EVENTS"))
        val json = g.toolErrorJson()!!
        val error = json.getJSONObject("error")
        assertEquals("accessibility_not_connected", error.getString("code"))
        assertTrue(error.getString("reason").contains("INJECT_EVENTS"))
        assertTrue(error.getString("hint").contains("HyperOS"))
        assertFalse(error.getBoolean("retryable"))
    }

    @Test
    fun oemHintsDetectVendors() {
        assertEquals(
            OemVendor.XIAOMI_HYPEROS,
            OemHints.detect(DeviceProfile(manufacturer = "Xiaomi")).vendor,
        )
        assertEquals(
            OemVendor.XIAOMI_HYPEROS,
            OemHints.detect(DeviceProfile(brand = "Redmi", fingerprint = "Xiaomi/hyperos")).vendor,
        )
        assertEquals(
            OemVendor.XIAOMI_HYPEROS,
            OemHints.detect(DeviceProfile(brand = "POCO")).vendor,
        )
        assertEquals(
            OemVendor.OPPO_COLOROS,
            OemHints.detect(DeviceProfile(manufacturer = "OPPO", display = "ColorOS 14")).vendor,
        )
        assertEquals(
            OemVendor.OPPO_COLOROS,
            OemHints.detect(DeviceProfile(manufacturer = "realme")).vendor,
        )
        assertEquals(
            OemVendor.OPPO_COLOROS,
            OemHints.detect(DeviceProfile(manufacturer = "OnePlus")).vendor,
        )
        assertEquals(
            OemVendor.VIVO_ORIGINOS,
            OemHints.detect(DeviceProfile(manufacturer = "vivo", display = "OriginOS 4")).vendor,
        )
        assertEquals(
            OemVendor.VIVO_ORIGINOS,
            OemHints.detect(DeviceProfile(brand = "iQOO", fingerprint = "funtouch")).vendor,
        )
        assertEquals(
            OemVendor.SAMSUNG_ONEUI,
            OemHints.detect(DeviceProfile(manufacturer = "samsung", display = "One UI 6")).vendor,
        )
        assertEquals(
            OemVendor.SAMSUNG_ONEUI,
            OemHints.detect(DeviceProfile(model = "SM-G991B")).vendor,
        )
        assertEquals(
            OemVendor.GENERIC,
            OemHints.detect(DeviceProfile(manufacturer = "Google", model = "Pixel 8")).vendor,
        )
    }

    @Test
    fun everyVendorHintHasHumanTextStepsAndActions() {
        for (vendor in OemVendor.entries) {
            val hint = OemHints.forVendor(vendor)
            assertEquals(vendor, hint.vendor)
            assertTrue(hint.title.isNotBlank())
            assertTrue(hint.message.isNotBlank())
            assertTrue(hint.steps.isNotEmpty())
            assertTrue(hint.steps.all { it.isNotBlank() })
            assertTrue(hint.actions.isNotEmpty())
            assertTrue(hint.actions.all { it.id.isNotBlank() && it.label.isNotBlank() })
            assertTrue(hint.actions.any { it.id == HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS })
            assertTrue(hint.toolHint.isNotBlank())
        }
        val generic = OemHints.generic()
        assertEquals(OemVendor.GENERIC, generic.vendor)
    }

    @Test
    fun guardExposesDeviceSpecificHintAndActions() {
        val clock = FakeClock()
        val g = guard(
            clock,
            device = DeviceProfile(manufacturer = "Xiaomi", fingerprint = "HyperOS"),
        )
        val s = g.status()
        assertEquals(OemVendor.XIAOMI_HYPEROS, s.oemHint.vendor)
        assertTrue(s.userMessage.orEmpty().contains("HyperOS"))
        assertTrue(s.actions.any { it.id == HealthActionIds.OPEN_AUTOSTART_SETTINGS })
        assertTrue(s.actions.any { it.id == HealthActionIds.LOCK_IN_RECENTS })
        assertTrue(
            s.actions.first { it.id == HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS }
                .settingsAction == AndroidSettingsActions.ACCESSIBILITY,
        )
    }

    @Test
    fun structuredErrorJsonMatchesToolProtocolShape() {
        val clock = FakeClock()
        val g = guard(clock)
        g.onServiceConnected()
        g.onAccessibilityLost()
        val raw = JSONObject(g.toolErrorMessage())
        assertFalse(raw.getBoolean("ok"))
        val error = raw.getJSONObject("error")
        assertTrue(error.has("code"))
        assertTrue(error.has("reason"))
        assertTrue(error.has("hint"))
        assertTrue(error.has("retryable"))
    }
}
