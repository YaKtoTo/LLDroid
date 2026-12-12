package com.lldroid.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryStoreTest {
    @Test
    fun rejectsPasswordLikeFacts() {
        assertTrue(MemoryStore.isSecret("Мой пароль от Wi-Fi — 12345678"))
        assertTrue(MemoryStore.isSecret("api_key=sk-test"))
        assertTrue(MemoryStore.isSecret("Код 2FA приходит в SMS"))
        assertTrue(MemoryStore.isSecret("card number 4111 1111 1111 1111"))
    }

    @Test
    fun acceptsOrdinaryFacts() {
        assertFalse(MemoryStore.isSecret("Я живу в Казани"))
        assertFalse(MemoryStore.isSecret("Проект лежит в /workspace/LLDroid"))
        assertFalse(MemoryStore.isSecret("Любимый редактор — VS Code"))
        assertFalse(MemoryStore.isSecret("Предпочитаю тёмную тему"))
    }
}
