package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleGeneratorTest {
    @Test
    fun stripsQuotesAndMarkdown() {
        assertEquals("Настройка Wi-Fi", TitleGenerator.cleanTitle("**\"Настройка Wi-Fi\"**"))
        assertEquals("Проверка Debian", TitleGenerator.cleanTitle("`Проверка Debian`"))
    }

    @Test
    fun stripsKnownPrefixes() {
        assertEquals("Ремонт ноутбука", TitleGenerator.cleanTitle("Название: Ремонт ноутбука"))
        assertEquals("Fix build", TitleGenerator.cleanTitle("Title: Fix build"))
    }

    @Test
    fun takesFirstNonEmptyLine() {
        assertEquals("Поиск файлов", TitleGenerator.cleanTitle("\n  \nПоиск файлов\nлишняя строка"))
    }

    @Test
    fun collapsesWhitespace() {
        assertEquals("Мой проект", TitleGenerator.cleanTitle("  Мой    проект  "))
    }

    @Test
    fun emptyOrBlankReturnsNull() {
        assertNull(TitleGenerator.cleanTitle(""))
        assertNull(TitleGenerator.cleanTitle("   \n  "))
        assertNull(TitleGenerator.cleanTitle("\"\""))
    }

    @Test
    fun limitsLength() {
        val title = TitleGenerator.cleanTitle("a".repeat(120))!!
        assertEquals(60, title.length)
    }
}
