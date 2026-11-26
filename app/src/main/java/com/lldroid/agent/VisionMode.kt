package com.lldroid.agent

enum class VisionMode(val label: String, val description: String) {
    A11Y(
        "Сервис доступности",
        "Стандартное дерево UI через AccessibilityService: текст, кнопки, координаты. На части прошивок может быть урезано — компенсируется контурами и OCR."
    ),
    SHIZUKU(
        "Shizuku + uiautomator",
        "Полное дерево UI через uiautomator dump. Нужен установленный Shizuku и одно ADB-разрешение. Лучшее качество. Пока не реализовано."
    ),
    TESSERACT(
        "Tesseract OCR",
        "Скриншот + локальное OCR с поддержкой русского (rus+eng). Языковые данные скачиваются один раз (~6 МБ)."
    ),
    VISION_LLM(
        "Vision LLM",
        "Скриншот → DeepSeek/Gemini/GPT-4V. Тратит токены (~1–3 с на кадр), нужен интернет. Пока не реализовано."
    ),
}
