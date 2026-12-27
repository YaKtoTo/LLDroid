package com.lldroid.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizationLanguagesTest {
    @After
    fun resetLanguage() {
        AppText.select(AppLanguage.RU)
    }

    @Test
    fun onlyAvailableLanguagesAreRegistered() {
        assertEquals(listOf("ru", "en"), AppLanguage.entries.map { it.code })
        assertTrue(AppLanguage.entries.all { it.nativeLabel.isNotBlank() })
        assertTrue(AppText.catalogs.containsKey(AppLanguage.EN))
        assertFalse(AppText.catalogs.containsKey(AppLanguage.RU))
    }

    @Test
    fun fromCodeSupportsRegionsAndUnknownFallback() {
        assertEquals(AppLanguage.RU, AppLanguage.fromCode(null))
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("xx"))
        assertEquals(AppLanguage.EN, AppLanguage.fromCode(" en "))
        // Языки, которых пока нет в приложении, откатываются на русский.
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("es"))
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("fr"))
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("de-AT"))
    }

    @Test
    fun placeholdersAndLineBreaksMatchSourceKeys() {
        val placeholder = Regex("\\{(\\d+)\\}")
        for ((key, value) in AppText.catalogs.getValue(AppLanguage.EN)) {
            val expectedPlaceholders = placeholder.findAll(key).map { it.value }.toSet()
            val actualPlaceholders = placeholder.findAll(value).map { it.value }.toSet()
            assertEquals(
                "en: несовпадение плейсхолдеров для <$key>",
                expectedPlaceholders,
                actualPlaceholders,
            )
            assertEquals(
                "en: неверное число строк для <$key>",
                key.count { it == '\n' },
                value.count { it == '\n' },
            )
        }
    }

    @Test
    fun tAndFFormatTranslatedStrings() {
        AppText.select(AppLanguage.EN)
        assertEquals("Settings", AppText.t("Настройки"))
        assertEquals("Error: Test", AppText.f("Ошибка: {0}", "Test"))

        AppText.select(AppLanguage.RU)
        assertEquals("Настройки", AppText.t("Настройки"))
        assertEquals("Ошибка: Test", AppText.f("Ошибка: {0}", "Test"))
    }

    @Test
    fun missingKeysFallBackToEnglishThenRussian() {
        AppText.select(AppLanguage.EN)
        assertEquals(
            "Linux environment (Debian)",
            AppText.t("Linux-среда (Debian)"),
        )
        AppText.select(AppLanguage.RU)
        assertNotEquals("Settings", AppText.t("Настройки"))
        assertEquals("Настройки", AppText.t("Настройки"))
    }
}
