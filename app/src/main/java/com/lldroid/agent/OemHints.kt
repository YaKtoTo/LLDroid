package com.lldroid.agent

/**
 * Чистые (без Android API) данные об устройстве для определения OEM-подсказок.
 * Сервис заполняет профиль из android.os.Build при интеграции.
 */
data class DeviceProfile(
    val manufacturer: String? = null,
    val brand: String? = null,
    val model: String? = null,
    val sdkInt: Int = 0,
    val fingerprint: String? = null,
    val display: String? = null,
) {
    companion object {
        val GENERIC = DeviceProfile()
    }
}

enum class OemVendor(val label: String) {
    XIAOMI_HYPEROS("Xiaomi / HyperOS"),
    OPPO_COLOROS("OPPO / ColorOS"),
    VIVO_ORIGINOS("vivo / OriginOS"),
    SAMSUNG_ONEUI("Samsung / OneUI"),
    GENERIC("Android"),
}

/** Стабильные id действий для UI/сервиса. */
object HealthActionIds {
    const val OPEN_ACCESSIBILITY_SETTINGS = "open_accessibility_settings"
    const val OPEN_APP_DETAILS = "open_app_details"
    const val OPEN_AUTOSTART_SETTINGS = "open_autostart_settings"
    const val OPEN_BATTERY_SETTINGS = "open_battery_settings"
    const val OPEN_RECENT_APPS = "open_recent_apps"
    const val LOCK_IN_RECENTS = "lock_in_recents"
}

/** Системные intent-action, которые сервис может открыть напрямую. */
object AndroidSettingsActions {
    const val ACCESSIBILITY = "android.settings.ACCESSIBILITY_SETTINGS"
    const val APPLICATION_DETAILS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val IGNORE_BATTERY_OPTIMIZATION =
        "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
}

/**
 * Человеческое действие для восстановления службы.
 * [settingsAction] — Android intent action (если есть); для OEM-экранов
 * (автозапуск, закрепление в недавних) его может не быть — тогда UI
 * показывает инструкцию или открывает настройки приложения.
 */
data class HealthAction(
    val id: String,
    val label: String,
    val settingsAction: String? = null,
)

/** Подсказка для конкретной прошивки: текст, шаги и действия. */
data class OemHint(
    val vendor: OemVendor,
    val title: String,
    val message: String,
    val steps: List<String>,
    val actions: List<HealthAction>,
    /** Английская подсказка для структурированной ошибки инструмента (LLM). */
    val toolHint: String,
)

/** Определение OEM по строковым признакам; тестируется на JVM. */
object OemHints {
    private val SAMSUNG_MODEL = Regex("""\bsm-[a-z]\d""")

    fun detect(device: DeviceProfile): OemHint {
        val raw = listOf(
            device.manufacturer,
            device.brand,
            device.model,
            device.fingerprint,
            device.display,
        ).filterNotNull().joinToString(" ").lowercase()
        val vendor = when {
            hasAny(raw, "xiaomi", "redmi", "poco", "blackshark", "hyperos", "miui") ->
                OemVendor.XIAOMI_HYPEROS
            hasAny(raw, "oppo", "realme", "oneplus", "coloros", "oxygenos") ->
                OemVendor.OPPO_COLOROS
            hasAny(raw, "vivo", "iqoo", "originos", "funtouch") ->
                OemVendor.VIVO_ORIGINOS
            hasAny(raw, "samsung", "oneui", "one ui") || SAMSUNG_MODEL.containsMatchIn(raw) ->
                OemVendor.SAMSUNG_ONEUI
            else -> OemVendor.GENERIC
        }
        return forVendor(vendor)
    }

    fun detect(
        manufacturer: String? = null,
        brand: String? = null,
        model: String? = null,
        sdkInt: Int = 0,
        fingerprint: String? = null,
        display: String? = null,
    ): OemHint = detect(DeviceProfile(manufacturer, brand, model, sdkInt, fingerprint, display))

    fun generic(): OemHint = forVendor(OemVendor.GENERIC)

    fun forVendor(vendor: OemVendor): OemHint = when (vendor) {
        OemVendor.XIAOMI_HYPEROS -> OemHint(
            vendor = vendor,
            title = "Xiaomi / HyperOS",
            message = "На Xiaomi (MIUI/HyperOS) система часто выключает службу специальных " +
                "возможностей. Включите автозапуск LLDroid, снимите ограничения батареи " +
                "и закрепите приложение в списке недавних.",
            steps = listOf(
                "Настройки → Специальные возможности → LLDroid → включить.",
                "Настройки → Приложения → LLDroid → Автозапуск → включить.",
                "Приложения → LLDroid → Батарея → Без ограничений (No restrictions).",
                "Откройте недавние приложения и закрепите LLDroid (значок замка).",
            ),
            actions = listOf(
                HealthAction(
                    HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS,
                    "Открыть Специальные возможности",
                    AndroidSettingsActions.ACCESSIBILITY,
                ),
                HealthAction(
                    HealthActionIds.OPEN_AUTOSTART_SETTINGS,
                    "Автозапуск LLDroid",
                    AndroidSettingsActions.APPLICATION_DETAILS,
                ),
                HealthAction(
                    HealthActionIds.OPEN_BATTERY_SETTINGS,
                    "Батарея → Без ограничений",
                    AndroidSettingsActions.IGNORE_BATTERY_OPTIMIZATION,
                ),
                HealthAction(
                    HealthActionIds.LOCK_IN_RECENTS,
                    "Закрепить в недавних",
                ),
            ),
            toolHint = "On Xiaomi/HyperOS ask the user to enable Autostart for LLDroid, " +
                "set Battery saver to No restrictions, lock LLDroid in Recents, and " +
                "re-enable the accessibility service.",
        )

        OemVendor.OPPO_COLOROS -> OemHint(
            vendor = vendor,
            title = "OPPO / ColorOS",
            message = "На OPPO/realme/OnePlus (ColorOS) включите автозапуск LLDroid, " +
                "разрешите фоновую работу и закрепите приложение в недавних.",
            steps = listOf(
                "Настройки → Специальные возможности → LLDroid → включить.",
                "Настройки → Приложения → LLDroid → Автозапуск → включить.",
                "Приложения → LLDroid → Батарея → Разрешить фоновую работу.",
                "Откройте недавние приложения и закрепите LLDroid.",
            ),
            actions = listOf(
                HealthAction(
                    HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS,
                    "Открыть Специальные возможности",
                    AndroidSettingsActions.ACCESSIBILITY,
                ),
                HealthAction(
                    HealthActionIds.OPEN_AUTOSTART_SETTINGS,
                    "Автозапуск в Диспетчере приложений",
                    AndroidSettingsActions.APPLICATION_DETAILS,
                ),
                HealthAction(
                    HealthActionIds.OPEN_BATTERY_SETTINGS,
                    "Батарея → Разрешить фоновую работу",
                    AndroidSettingsActions.IGNORE_BATTERY_OPTIMIZATION,
                ),
                HealthAction(
                    HealthActionIds.LOCK_IN_RECENTS,
                    "Закрепить в недавних",
                ),
            ),
            toolHint = "On OPPO/ColorOS ask the user to enable Auto-launch for LLDroid, " +
                "allow background battery usage, lock LLDroid in Recents, and re-enable " +
                "the accessibility service.",
        )

        OemVendor.VIVO_ORIGINOS -> OemHint(
            vendor = vendor,
            title = "vivo / OriginOS",
            message = "На vivo/iQOO (OriginOS/Funtouch OS) разрешите LLDroid автозапуск " +
                "и фоновую энергию, затем снова включите специальные возможности.",
            steps = listOf(
                "Настройки → Специальные возможности → LLDroid → включить.",
                "Настройки → Приложения → LLDroid → Автозапуск → включить.",
                "Приложения → LLDroid → Батарея → Управление фоновой энергией → Разрешить.",
                "Откройте недавние приложения и закрепите LLDroid.",
            ),
            actions = listOf(
                HealthAction(
                    HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS,
                    "Открыть Специальные возможности",
                    AndroidSettingsActions.ACCESSIBILITY,
                ),
                HealthAction(
                    HealthActionIds.OPEN_AUTOSTART_SETTINGS,
                    "Автозапуск LLDroid",
                    AndroidSettingsActions.APPLICATION_DETAILS,
                ),
                HealthAction(
                    HealthActionIds.OPEN_BATTERY_SETTINGS,
                    "Батарея → Фоновая энергия → Разрешить",
                    AndroidSettingsActions.IGNORE_BATTERY_OPTIMIZATION,
                ),
                HealthAction(
                    HealthActionIds.LOCK_IN_RECENTS,
                    "Закрепить в недавних",
                ),
            ),
            toolHint = "On vivo/OriginOS ask the user to allow Autostart and high background " +
                "power usage for LLDroid, lock it in Recents, and re-enable the accessibility " +
                "service.",
        )

        OemVendor.SAMSUNG_ONEUI -> OemHint(
            vendor = vendor,
            title = "Samsung / OneUI",
            message = "На Samsung (OneUI) уберите LLDroid из «Спящих приложений» и " +
                "разрешите неограниченную работу батареи.",
            steps = listOf(
                "Настройки → Специальные возможности → LLDroid → включить.",
                "Настройки → Батарея → Ограничения → Спящие приложения → убрать LLDroid.",
                "Приложения → LLDroid → Батарея → Без ограничений.",
            ),
            actions = listOf(
                HealthAction(
                    HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS,
                    "Открыть Специальные возможности",
                    AndroidSettingsActions.ACCESSIBILITY,
                ),
                HealthAction(
                    HealthActionIds.OPEN_BATTERY_SETTINGS,
                    "Батарея → Спящие приложения",
                    AndroidSettingsActions.IGNORE_BATTERY_OPTIMIZATION,
                ),
                HealthAction(
                    HealthActionIds.OPEN_APP_DETAILS,
                    "Настройки приложения LLDroid",
                    AndroidSettingsActions.APPLICATION_DETAILS,
                ),
                HealthAction(
                    HealthActionIds.OPEN_RECENT_APPS,
                    "Открыть недавние приложения",
                ),
            ),
            toolHint = "On Samsung OneUI ask the user to remove LLDroid from Sleeping apps, " +
                "set battery usage to Unrestricted, and re-enable the accessibility service.",
        )

        OemVendor.GENERIC -> OemHint(
            vendor = vendor,
            title = "Служба специальных возможностей отключена",
            message = "Включите LLDroid в разделе «Специальные возможности» и разрешите " +
                "приложению работу в фоне, иначе система будет останавливать службу.",
            steps = listOf(
                "Откройте Настройки → Специальные возможности → LLDroid и включите службу.",
                "Отключите ограничения батареи для LLDroid (Батарея → Без ограничений).",
                "На некоторых прошивках закрепите LLDroid в списке недавних приложений.",
            ),
            actions = listOf(
                HealthAction(
                    HealthActionIds.OPEN_ACCESSIBILITY_SETTINGS,
                    "Открыть Специальные возможности",
                    AndroidSettingsActions.ACCESSIBILITY,
                ),
                HealthAction(
                    HealthActionIds.OPEN_APP_DETAILS,
                    "Настройки приложения LLDroid",
                    AndroidSettingsActions.APPLICATION_DETAILS,
                ),
                HealthAction(
                    HealthActionIds.OPEN_BATTERY_SETTINGS,
                    "Отключить оптимизацию батареи",
                    AndroidSettingsActions.IGNORE_BATTERY_OPTIMIZATION,
                ),
                HealthAction(
                    HealthActionIds.OPEN_RECENT_APPS,
                    "Открыть недавние приложения",
                ),
            ),
            toolHint = "Ask the user to re-enable LLDroid in Settings → Accessibility, " +
                "disable battery optimization for LLDroid, and keep it locked in Recents.",
        )
    }

    private fun hasAny(haystack: String, vararg needles: String): Boolean =
        needles.any { haystack.contains(it) }
}
