package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiEventFilterTest {
    private val window = UiEvent(
        at = 1000L,
        kind = UiEventFilter.KIND_WINDOW,
        packageName = "com.android.settings",
        className = "com.android.settings.Settings",
        text = "Settings",
    )
    private val notification = UiEvent(
        at = 2000L,
        kind = UiEventFilter.KIND_NOTIFICATION,
        packageName = "com.whatsapp",
        className = "android.app.Notification",
        text = "Alice: привет",
    )

    @Test
    fun parsesKindFiltersAndIgnoresAny() {
        assertEquals(
            setOf("window", "notification"),
            UiEventFilter.parseKinds("Window", listOf("notification", "any", " ")),
        )
        assertTrue(UiEventFilter.parseKinds("any", null).isEmpty())
    }

    @Test
    fun matchesByPackageKindAndText() {
        assertTrue(UiEventFilter.matches(window, null, emptySet(), null))
        assertTrue(UiEventFilter.matches(window, "com.android.settings", emptySet(), null))
        assertFalse(UiEventFilter.matches(window, "com.whatsapp", emptySet(), null))
        assertTrue(
            UiEventFilter.matches(
                notification,
                null,
                setOf(UiEventFilter.KIND_NOTIFICATION),
                "привет",
            ),
        )
        assertFalse(
            UiEventFilter.matches(
                window,
                null,
                setOf(UiEventFilter.KIND_NOTIFICATION),
                null,
            ),
        )
        assertFalse(UiEventFilter.matches(notification, null, emptySet(), "нет такого"))
    }

    @Test
    fun mapsAccessibilityEventTypes() {
        assertNull(UiEventFilter.kindOf(-12345))
    }
}
