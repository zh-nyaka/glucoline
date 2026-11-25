package org.universalcgm.drivers.api

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSink

/**
 * Bounded, process-lifetime diagnostic log. Never written to disk; cleared on process death.
 */
class InMemoryDiagnosticLog(private val capacity: Int = 300) : DiagnosticSink {
    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()

    override fun record(event: DiagnosticEvent) {
        _events.update { (it + event).takeLast(capacity) }
    }

    fun clear() {
        _events.value = emptyList()
    }
}
