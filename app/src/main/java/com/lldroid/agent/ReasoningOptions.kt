package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Набор уровней рассуждений конкретной модели, полученный из API.
 *
 * Источники:
 *  - OpenCode Zen `/models`: `capabilities.reasoning = {supported, toggle, effort[]}`;
 *  - models.dev `/api.json`: `reasoning` + `reasoning_options[]` (`toggle`,
 *    `effort` со значениями, `budget_tokens`).
 */
data class ReasoningOptions(
    val supported: Boolean,
    val toggle: Boolean = false,
    val efforts: List<String> = emptyList(),
    val budgetMin: Int? = null,
    val budgetMax: Int? = null,
) {
    /** Уровни для UI в порядке API; выключение всегда первое. */
    val levels: List<ReasoningLevel>
        get() {
            if (!supported) return listOf(ReasoningLevel.OFF)
            val out = LinkedHashMap<String, ReasoningLevel>()
            out[ReasoningLevel.OFF.id] = ReasoningLevel.OFF
            for (raw in efforts) {
                val value = raw.trim().lowercase(Locale.ROOT)
                if (value.isEmpty()) continue
                if (value == "none" || value == "off" || value == "disabled") continue
                val level = ReasoningLevel.fromId(value)
                out.putIfAbsent(level.id, level)
            }
            if (out.size == 1) {
                // Только переключатель (toggle) или API не перечислил значения.
                if (toggle || efforts.isEmpty()) {
                    out[ReasoningLevel.ON.id] = ReasoningLevel.ON
                }
            }
            return out.values.toList()
        }

    /** Приводит выбранный уровень к допустимому для этой модели. */
    fun normalize(level: ReasoningLevel): ReasoningLevel {
        val all = levels
        return all.firstOrNull { it.id == level.id }
            ?: all.firstOrNull { it.isOff }
            ?: ReasoningLevel.OFF
    }

    fun toCompactJson(): JSONObject {
        val o = JSONObject()
        o.put("r", if (supported) 1 else 0)
        if (supported) {
            if (toggle) o.put("t", 1)
            if (efforts.isNotEmpty()) o.put("e", JSONArray(efforts))
            budgetMin?.let { o.put("bmin", it) }
            budgetMax?.let { o.put("bmax", it) }
        }
        return o
    }

    companion object {
        val UNSUPPORTED = ReasoningOptions(supported = false)
        val TOGGLE_ONLY = ReasoningOptions(supported = true, toggle = true)
        val DEFAULT = ReasoningOptions(
            supported = true,
            toggle = true,
            efforts = listOf("low", "medium", "high"),
        )

        fun fromCompactJson(o: JSONObject?): ReasoningOptions? {
            if (o == null) return null
            val supported = when {
                o.has("supported") -> o.optBoolean("supported", false)
                else -> o.optInt("r", 0) != 0 || o.optBoolean("r", false)
            }
            if (!supported) return UNSUPPORTED
            val toggle = when {
                o.has("toggle") -> o.optBoolean("toggle", false)
                else -> o.optInt("t", 0) != 0 || o.optBoolean("t", false)
            }
            val arr = o.optJSONArray("effort") ?: o.optJSONArray("e")
            val efforts = ArrayList<String>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i, "").trim()
                    if (v.isNotEmpty()) efforts += v
                }
            }
            val bmin = if (o.has("bmin")) o.optInt("bmin") else if (o.has("budgetMin")) {
                o.optInt("budgetMin")
            } else {
                null
            }
            val bmax = if (o.has("bmax")) o.optInt("bmax") else if (o.has("budgetMax")) {
                o.optInt("budgetMax")
            } else {
                null
            }
            return ReasoningOptions(
                supported = true,
                toggle = toggle,
                efforts = efforts.distinct(),
                budgetMin = bmin,
                budgetMax = bmax,
            )
        }

        fun parseJson(raw: String?): ReasoningOptions? {
            if (raw.isNullOrBlank()) return null
            return try {
                fromCompactJson(JSONObject(raw))
            } catch (_: Exception) {
                null
            }
        }

        /**
         * Разбор reasoning-полей из объекта модели `/models` или models.dev.
         * Поддерживает `capabilities.reasoning` (OpenCode Zen), `reasoning_options`
         * (models.dev) и просто `reasoning: bool`.
         */
        fun parseModel(item: JSONObject?): ReasoningOptions? {
            if (item == null) return null
            item.optJSONObject("capabilities")?.optJSONObject("reasoning")?.let { cap ->
                val supported = cap.optBoolean("supported", cap.optBoolean("reasoning", false))
                if (!supported) return UNSUPPORTED
                val efforts = ArrayList<String>()
                cap.optJSONArray("effort")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val v = arr.optString(i, "").trim()
                        if (v.isNotEmpty()) efforts += v
                    }
                }
                val toggle = cap.optBoolean("toggle", efforts.isEmpty())
                return ReasoningOptions(
                    supported = true,
                    toggle = toggle,
                    efforts = efforts.distinct(),
                )
            }
            item.optJSONArray("reasoning_options")?.let { opts ->
                var toggle = false
                val efforts = ArrayList<String>()
                var bmin: Int? = null
                var bmax: Int? = null
                for (i in 0 until opts.length()) {
                    val opt = opts.optJSONObject(i) ?: continue
                    when (opt.optString("type").lowercase(Locale.ROOT)) {
                        "toggle" -> toggle = true
                        "effort" -> {
                            opt.optJSONArray("values")?.let { arr ->
                                for (j in 0 until arr.length()) {
                                    val v = arr.optString(j, "").trim()
                                    if (v.isNotEmpty()) efforts += v
                                }
                            }
                        }
                        "budget_tokens" -> {
                            if (opt.has("min")) bmin = opt.optInt("min")
                            if (opt.has("max")) bmax = opt.optInt("max")
                        }
                    }
                }
                val supported = item.optBoolean("reasoning", true)
                if (!supported) return UNSUPPORTED
                return ReasoningOptions(
                    supported = true,
                    toggle = toggle || efforts.isEmpty(),
                    efforts = efforts.distinct(),
                    budgetMin = bmin,
                    budgetMax = bmax,
                )
            }
            if (item.has("reasoning")) {
                val supported = item.optBoolean("reasoning", false)
                return if (supported) TOGGLE_ONLY else UNSUPPORTED
            }
            return null
        }

        fun parseSaved(raw: String?): ReasoningOptions? = parseJson(raw)
    }
}
