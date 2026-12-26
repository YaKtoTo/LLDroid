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
    fun allSupportedLanguagesAreRegistered() {
        val expected = listOf("ru", "en", "es", "fr", "de", "pt", "zh", "ja")
        assertEquals(expected, AppLanguage.entries.map { it.code })
        assertTrue(AppLanguage.entries.all { it.nativeLabel.isNotBlank() })
        assertEquals(
            AppLanguage.entries.size,
            AppLanguage.entries.map { it.nativeLabel }.distinct().size,
        )

        val nonRussian = AppLanguage.entries.filter { it != AppLanguage.RU }
        assertTrue(nonRussian.all { it in AppText.catalogs })
        assertTrue(AppText.catalogs.keys.containsAll(nonRussian))
    }

    @Test
    fun fromCodeSupportsRegionsAndUnknownFallback() {
        assertEquals(AppLanguage.RU, AppLanguage.fromCode(null))
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("xx"))
        assertEquals(AppLanguage.EN, AppLanguage.fromCode(" en "))
        assertEquals(AppLanguage.ES, AppLanguage.fromCode("es"))
        assertEquals(AppLanguage.FR, AppLanguage.fromCode("fr"))
        assertEquals(AppLanguage.DE, AppLanguage.fromCode("de-AT"))
        assertEquals(AppLanguage.PT, AppLanguage.fromCode("pt_BR"))
        assertEquals(AppLanguage.ZH, AppLanguage.fromCode("zh-CN"))
        assertEquals(AppLanguage.JA, AppLanguage.fromCode("ja-JP"))
    }

    @Test
    fun newLanguagesOnlyUseExistingKeys() {
        val englishKeys = AppText.catalogs.getValue(AppLanguage.EN).keys
        for (lang in listOf(
            AppLanguage.ES,
            AppLanguage.FR,
            AppLanguage.DE,
            AppLanguage.PT,
            AppLanguage.ZH,
            AppLanguage.JA,
        )) {
            val catalog = AppText.catalogs.getValue(lang)
            val unknown = catalog.keys - englishKeys
            assertTrue("${lang.code}: неизвестные ключи $unknown", unknown.isEmpty())
            assertTrue("${lang.code}: слишком мало переводов", catalog.size >= 100)
            assertEquals(
                "${lang.code}: пустые переводы",
                0,
                catalog.values.count { it.isBlank() },
            )
        }
    }

    @Test
    fun placeholdersAndLineBreaksMatchSourceKeys() {
        val placeholder = Regex("\\{(\\d+)\\}")
        for (lang in listOf(
            AppLanguage.ES,
            AppLanguage.FR,
            AppLanguage.DE,
            AppLanguage.PT,
            AppLanguage.ZH,
            AppLanguage.JA,
        )) {
            for ((key, value) in AppText.catalogs.getValue(lang)) {
                val expectedPlaceholders = placeholder.findAll(key).map { it.value }.toSet()
                val actualPlaceholders = placeholder.findAll(value).map { it.value }.toSet()
                assertEquals(
                    "${lang.code}: плейсхолдеры для «$key»",
                    expectedPlaceholders,
                    actualPlaceholders,
                )
                assertEquals(
                    "${lang.code}: переводы строк для «$key»",
                    key.count { it == '\n' },
                    value.count { it == '\n' },
                )
            }
        }
    }

    @Test
    fun coreKeysAreTranslatedForEveryNewLanguage() {
        val coreKeys = listOf(
            "Настройки",
            "Язык",
            "Отправить",
            "Отмена",
            "Чат",
            "Поиск…",
            "Ошибка: {0}",
            "Готово: {0}\n{1}\nДействий выполнено: {2}",
        )
        for (lang in AppLanguage.entries.filter { it != AppLanguage.RU && it != AppLanguage.EN }) {
            AppText.select(lang)
            for (key in coreKeys) {
                assertTrue(
                    "${lang.code}: нет перевода для «$key»",
                    key in AppText.catalogs.getValue(lang),
                )
                assertNotEquals("${lang.code}: остался русский текст «$key»", key, AppText.t(key))
            }
            val settings = AppText.t("Настройки")
            assertNotEquals("${lang.code}: нет собственного перевода настроек", "Settings", settings)
        }
    }

    @Test
    fun tAndFFormatTranslatedStrings() {
        AppText.select(AppLanguage.DE)
        assertEquals("Einstellungen", AppText.t("Настройки"))
        assertEquals("Fehler: Test", AppText.f("Ошибка: {0}", "Test"))

        AppText.select(AppLanguage.JA)
        assertEquals("完了: ok\nstep\n実行したアクション: 2", AppText.f(
            "Готово: {0}\n{1}\nДействий выполнено: {2}",
            "ok",
            "step",
            2,
        ))

        AppText.select(AppLanguage.ZH)
        assertEquals("搜索…", AppText.t("Поиск…"))
    }

    @Test
    fun missingKeysFallBackToEnglishThenRussian() {
        val debianOnlyKey = "Linux-среда (Debian)"
        for (lang in AppLanguage.entries.filter { it != AppLanguage.RU }) {
            AppText.select(lang)
            assertEquals(
                "${lang.code}: fallback на EN для отсутствующего ключа",
                "Linux environment (Debian)",
                AppText.t(debianOnlyKey),
            )
            assertFalse(AppText.t(debianOnlyKey) == debianOnlyKey)
        }
        AppText.select(AppLanguage.FR)
        assertEquals("неизвестный ключ", AppText.t("неизвестный ключ"))

        AppText.select(AppLanguage.RU)
        assertEquals("Настройки", AppText.t("Настройки"))
        AppText.select(AppLanguage.EN)
        assertEquals("Settings", AppText.t("Настройки"))
        AppText.select(AppLanguage.DE)
        assertEquals("Deutsch", AppLanguage.DE.nativeLabel)
        assertTrue(AppText.t("Linux-среда (Debian)").startsWith("Linux"))
    }
}
