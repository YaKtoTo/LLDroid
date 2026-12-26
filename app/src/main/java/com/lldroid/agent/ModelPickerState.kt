package com.lldroid.agent

import androidx.compose.runtime.Immutable

/**
 * Чистая логика листа «Модель»:
 * - модели текущего провайдера показываются сверху ([currentModels]);
 * - остальные провайдеры ([otherProviders]) раскрываются по одному
 *   ([isExpanded]/[toggleProvider]);
 * - выбор модели другого провайдера переключает активного провайдера
 *   ([selectModel]).
 *
 * Состояние не зависит от Android/SettingsManager — интеграция сохраняет
 * результат [selectModel] в настройки и закрывает лист.
 */
@Immutable
data class ModelPickerState(
    val providers: List<ProviderConfig>,
    val activeProviderId: String,
    val selectedModels: Map<String, String> = emptyMap(),
    val modelsByProvider: Map<String, List<String>> = emptyMap(),
    val expandedProviderIds: Set<String> = emptySet(),
) {
    val activeProvider: ProviderConfig?
        get() = providers.firstOrNull { it.id == activeProviderId }

    /** Модели активного провайдера — верхняя секция листа. */
    val currentModels: List<String>
        get() = modelsFor(activeProviderId)

    /** Провайдеры, кроме активного, в исходном порядке. */
    val otherProviders: List<ProviderConfig>
        get() = providers.filter { it.id != activeProviderId }

    val currentModel: String?
        get() = selectedModels[activeProviderId]?.takeIf { it.isNotBlank() }

    fun modelsFor(providerId: String): List<String> =
        modelsByProvider[providerId].orEmpty()

    /** Активный провайдер всегда развёрнут сверху; раскрытие к нему не применимо. */
    fun isExpanded(providerId: String): Boolean =
        providerId != activeProviderId && providerId in expandedProviderIds

    fun isSelected(providerId: String, model: String): Boolean =
        selectedModels[providerId] == model.trim()

    fun toggleProvider(providerId: String): ModelPickerState {
        if (providerId == activeProviderId) return this
        if (providers.none { it.id == providerId }) return this
        val next = if (providerId in expandedProviderIds) {
            expandedProviderIds - providerId
        } else {
            expandedProviderIds + providerId
        }
        if (next == expandedProviderIds) return this
        return copy(expandedProviderIds = next)
    }

    fun expandProvider(providerId: String): ModelPickerState {
        if (providerId == activeProviderId) return this
        if (providers.none { it.id == providerId }) return this
        if (providerId in expandedProviderIds) return this
        return copy(expandedProviderIds = expandedProviderIds + providerId)
    }

    fun collapseProvider(providerId: String): ModelPickerState {
        if (providerId !in expandedProviderIds) return this
        return copy(expandedProviderIds = expandedProviderIds - providerId)
    }

    /**
     * Выбирает модель у провайдера [providerId]. Если это другой провайдер,
     * активным становится он (и его модели переезжают наверх).
     */
    fun selectModel(providerId: String, model: String): ModelPickerState {
        val id = model.trim()
        if (id.isEmpty()) return this
        if (providers.none { it.id == providerId }) return this
        if (activeProviderId == providerId && selectedModels[providerId] == id) return this
        return copy(
            activeProviderId = providerId,
            selectedModels = selectedModels + (providerId to id),
        )
    }

    /**
     * Выбор модели по одному id (для `/model <id>`): сначала ищем в активном
     * провайдере, затем у остальных (переключая провайдера). Если id нигде не
     * найден — применяем к активному провайдеру (как ручной ввод модели).
     */
    fun selectModelId(modelId: String): ModelPickerState {
        val id = modelId.trim()
        if (id.isEmpty()) return this
        val activeMatch = currentModels.firstOrNull { it.equals(id, ignoreCase = true) }
        if (activeMatch != null) return selectModel(activeProviderId, activeMatch)
        val owner = providers.firstOrNull { provider ->
            provider.id != activeProviderId &&
                modelsFor(provider.id).any { it.equals(id, ignoreCase = true) }
        }
        if (owner != null) {
            val canonical = modelsFor(owner.id)
                .firstOrNull { it.equals(id, ignoreCase = true) }
                ?: id
            return selectModel(owner.id, canonical)
        }
        val fallback = activeProviderId.ifEmpty { providers.firstOrNull()?.id.orEmpty() }
        if (fallback.isEmpty()) return this
        return selectModel(fallback, id)
    }

    /** Обновляет данные из настроек, сохраняя раскрытые провайдеры. */
    fun withData(
        providers: List<ProviderConfig> = this.providers,
        activeProviderId: String = this.activeProviderId,
        selectedModels: Map<String, String> = this.selectedModels,
        modelsByProvider: Map<String, List<String>> = this.modelsByProvider,
        expandedProviderIds: Set<String> = this.expandedProviderIds,
    ): ModelPickerState = create(
        providers = providers,
        activeProviderId = activeProviderId,
        selectedModels = selectedModels,
        modelsByProvider = modelsByProvider,
        expandedProviderIds = expandedProviderIds,
    )

    companion object {
        fun create(
            providers: List<ProviderConfig>,
            activeProviderId: String,
            selectedModels: Map<String, String> = emptyMap(),
            modelsByProvider: Map<String, List<String>> = emptyMap(),
            expandedProviderIds: Set<String> = emptySet(),
        ): ModelPickerState {
            val cleanProviders = providers.distinctBy { it.id }
            val ids = cleanProviders.map { it.id }.toSet()
            val active = if (activeProviderId in ids) {
                activeProviderId
            } else {
                cleanProviders.firstOrNull()?.id.orEmpty()
            }
            val cleanSelected = selectedModels.entries
                .filter { it.key in ids }
                .mapNotNull { entry ->
                    val model = entry.value.trim()
                    if (model.isEmpty()) null else entry.key to model
                }
                .toMap()
            val cleanModels = modelsByProvider.entries
                .filter { it.key in ids }
                .associate { entry ->
                    entry.key to entry.value
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                }
            val cleanExpanded = expandedProviderIds
                .filter { it in ids && it != active }
                .toSet()
            return ModelPickerState(
                providers = cleanProviders,
                activeProviderId = active,
                selectedModels = cleanSelected,
                modelsByProvider = cleanModels,
                expandedProviderIds = cleanExpanded,
            )
        }
    }
}
