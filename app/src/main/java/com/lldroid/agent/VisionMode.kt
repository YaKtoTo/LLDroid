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
    ML_KIT(
        "Google ML Kit OCR",
        "Screenshot + on-device OCR. Adds ~15 MB to APK. Works offline, gives text + positions."
    ),
    VISION_LLM(
        "Vision LLM",
        "Screenshot -> DeepSeek/Gemini/GPT-4V. Uses API tokens (~1-3s per frame). Requires internet."
    ),
}
