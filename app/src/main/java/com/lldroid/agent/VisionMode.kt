package com.lldroid.agent

enum class VisionMode(val label: String, val description: String) {
    A11Y(
        "Accessibility Service",
        "Standard UI tree via AccessibilityService (current). Width/shape info, but text/clickable are empty on Xiaomi HyperOS."
    ),
    SHIZUKU(
        "Shizuku + uiautomator",
        "Full UI tree via uiautomator dump. Requires Shizuku app installed and ADB grant once. Best quality."
    ),
    TESSERACT(
        "Tesseract OCR",
        "Screenshot + on-device OCR with Russian support (rus+eng). Downloads language data once (~6 MB)."
    ),
    VISION_LLM(
        "Vision LLM (not implemented)",
        "Screenshot -> DeepSeek/Gemini/GPT-4V. Uses API tokens (~1-3s per frame). Requires internet."
    ),
}
