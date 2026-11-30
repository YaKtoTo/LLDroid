package com.lldroid.agent

enum class VisionMode {
    A11Y,
    SHIZUKU,
    TESSERACT,
    VISION_LLM,
    ;

    val label: String
        get() = when (this) {
            A11Y -> AppText.t("Сервис доступности")
            SHIZUKU -> "Shizuku + uiautomator"
            TESSERACT -> "Tesseract OCR"
            VISION_LLM -> "Vision LLM"
        }

    val description: String
        get() = when (this) {
            A11Y -> AppText.t(
                "Стандартное дерево UI через AccessibilityService: текст, кнопки, координаты. " +
                    "На части прошивок может быть урезано — компенсируется контурами и OCR.",
            )
            SHIZUKU -> AppText.t(
                "Полное дерево UI через uiautomator dump. Нужен установленный Shizuku и одно " +
                    "ADB-разрешение. Лучшее качество. Пока не реализовано.",
            )
            TESSERACT -> AppText.t(
                "Скриншот + локальное OCR с поддержкой русского (rus+eng). Языковые данные " +
                    "скачиваются один раз (~6 МБ).",
            )
            VISION_LLM -> AppText.t(
                "Скриншот → DeepSeek/Gemini/GPT-4V. Тратит токены (~1–3 с на кадр), нужен " +
                    "интернет. Пока не реализовано.",
            )
        }
}
