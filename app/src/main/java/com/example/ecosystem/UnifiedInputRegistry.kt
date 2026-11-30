package com.example.ecosystem

import com.example.model.OperatingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Single source of truth for all active and discovered video & audio InputSources
 * across Only Mobile Mode, Termux Mode, and Only PC Mode.
 */
class UnifiedInputRegistry(
    private val eventBus: EcosystemEventBus
) {
    private val _sources = MutableStateFlow<Map<String, InputSource>>(emptyMap())
    val sources: StateFlow<Map<String, InputSource>> = _sources.asStateFlow()

    fun registerOrUpdate(source: InputSource) {
        _sources.update { current ->
            val next = current.toMutableMap()
            next[source.sourceId] = source.copy(updatedAtMs = System.currentTimeMillis())
            next
        }
        eventBus.emit(EcosystemEvent.SourceRegistered(source))
    }

    fun unregister(sourceId: String) {
        val removed = _sources.value.containsKey(sourceId)
        if (!removed) return
        _sources.update { current ->
            current.toMutableMap().apply { remove(sourceId) }
        }
        eventBus.emit(EcosystemEvent.SourceRemoved(sourceId))
    }

    fun clearByTypeAndOwner(type: InputSourceType, ownerMode: OperatingMode? = null) {
        val idsToRemove = _sources.value.values
            .filter { it.type == type && (ownerMode == null || it.ownerMode == ownerMode) }
            .map { it.sourceId }
        if (idsToRemove.isEmpty()) return
        _sources.update { current ->
            current.toMutableMap().apply { idsToRemove.forEach { remove(it) } }
        }
        idsToRemove.forEach { eventBus.emit(EcosystemEvent.SourceRemoved(it)) }
    }

    fun clearAllForOwner(ownerMode: OperatingMode) {
        val idsToRemove = _sources.value.values
            .filter { it.ownerMode == ownerMode }
            .map { it.sourceId }
        if (idsToRemove.isEmpty()) return
        _sources.update { current ->
            current.toMutableMap().apply { idsToRemove.forEach { remove(it) } }
        }
        idsToRemove.forEach { eventBus.emit(EcosystemEvent.SourceRemoved(it)) }
    }

    fun listByMode(mode: OperatingMode): List<InputSource> =
        _sources.value.values.filter { it.ownerMode == mode }.sortedBy { it.name }

    fun cameraSources(mode: OperatingMode): List<InputSource> =
        _sources.value.values.filter { it.ownerMode == mode && it.type.isCamera }.sortedBy { it.name }

    fun audioSources(mode: OperatingMode): List<InputSource> =
        _sources.value.values.filter { it.ownerMode == mode && it.type.isAudio }.sortedBy { it.name }
}
