package org.universalcgm.features.sensorlab

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.universalcgm.core.export.DiagnosticReportFormatter
import org.universalcgm.core.export.DocumentSink
import org.universalcgm.core.model.DiagnosticCategory
import org.universalcgm.core.model.DiagnosticEvent
import org.universalcgm.core.model.DiagnosticSeverity
import org.universalcgm.drivers.api.InMemoryDiagnosticLog
import org.universalcgm.drivers.libre2.NfcDiscoveryController
import org.universalcgm.drivers.libre2.NfcDiscoveryState
import org.universalcgm.features.sensorlab.ble.BleDiagnostics
import org.universalcgm.features.sensorlab.ble.BleScanState
import org.universalcgm.features.sensorlab.ble.SanitizedBleDevice
import java.time.Clock

data class ReportPreview(val includePseudonyms: Boolean, val text: String)

enum class SensorLabMessage { REPORT_COPIED, REPORT_SAVED, REPORT_SAVE_FAILED }

class SensorLabViewModel(
    private val nfc: NfcDiscoveryController,
    private val ble: BleDiagnostics,
    private val log: InMemoryDiagnosticLog,
    private val clock: Clock,
    private val documents: DocumentSink,
    private val appVersion: String,
    private val sdkInt: Int,
    /**
     * How much data the basal / ISF / carb-ratio analyses have, as report lines (owner
     * request 2026-12-01). Reads the database — called off the main thread.
     */
    private val dataSummary: () -> List<String> = { emptyList() },
) : ViewModel() {
    /** Computed once per opened report; the pseudonym toggle reuses it. */
    private var summaryLines: List<String> = emptyList()
    val nfcState: StateFlow<NfcDiscoveryState> = nfc.state
    val bleState: StateFlow<BleScanState> = ble.state
    val bleDevices: StateFlow<List<SanitizedBleDevice>> = ble.devices
    val events: StateFlow<List<DiagnosticEvent>> = log.events

    /** Research builds only: send the allowlisted identification command on the next tap. */
    val patchInfoSupported: Boolean = nfc.patchInfoSupported

    /** Research builds only: Stage B — run the Gen2 enable-streaming session on the next tap. */
    val bleEnableSupported: Boolean = nfc.bleEnableSupported

    /** Research builds only: an armed NFC tap reads the sensor's glucose instantly. */
    val nfcReadSupported: Boolean = nfc.nfcGlucoseReadSupported
    private val _readPatchInfo = MutableStateFlow(false)
    val readPatchInfo: StateFlow<Boolean> = _readPatchInfo.asStateFlow()

    private val _report = MutableStateFlow<ReportPreview?>(null)
    val report: StateFlow<ReportPreview?> = _report.asStateFlow()

    private val _messages = Channel<SensorLabMessage>(Channel.BUFFERED)
    val messages: Flow<SensorLabMessage> = _messages.receiveAsFlow()

    fun refresh() {
        nfc.refreshAvailability()
        ble.refresh()
    }

    fun setReadPatchInfo(enabled: Boolean) {
        _readPatchInfo.value = enabled && patchInfoSupported
    }

    fun startNfc() = nfc.arm(readPatchInfo = _readPatchInfo.value)

    /** Research builds only: arm the next tap to run the Gen2 enable-streaming exchange. */
    fun startNfcEnableBle() = nfc.arm(enableBleStreaming = true)

    /** Research builds only: arm the next tap to read the sensor's glucose instantly. */
    fun startNfcGlucoseRead() = nfc.arm(readGlucose = true)

    fun stopNfc() = nfc.disarm()

    fun startBle() = ble.start(viewModelScope)

    fun stopBle() = ble.stop()

    fun onPermissionsResult(results: Map<String, Boolean>) {
        log.record(
            DiagnosticEvent(
                at = clock.instant(),
                category = DiagnosticCategory.PERMISSION,
                severity = if (results.values.all { it }) DiagnosticSeverity.INFO else DiagnosticSeverity.WARNING,
                code = "permission.result",
                details = results.mapKeys { it.key.substringAfterLast('.') }.mapValues { if (it.value) "granted" else "denied" },
            ),
        )
        ble.refresh()
    }

    /** Screen left the foreground (other tab or app backgrounded): stop all discovery. */
    fun onBackground() {
        ble.stop()
        nfc.disarm()
    }

    fun openReport() {
        viewModelScope.launch(Dispatchers.Default) {
            summaryLines = runCatching(dataSummary).getOrElse { listOf("data_summary_error: ${it::class.simpleName}") }
            _report.value = buildReport(includePseudonyms = false)
        }
    }

    fun setIncludePseudonyms(include: Boolean) {
        _report.update { it?.let { buildReport(include) } }
    }

    fun closeReport() {
        _report.value = null
    }

    fun onReportCopied() {
        _messages.trySend(SensorLabMessage.REPORT_COPIED)
    }

    fun saveReport(target: String) {
        val text = _report.value?.text ?: return
        viewModelScope.launch {
            val ok = runCatching { documents.write(target) { it.write(text.toByteArray(Charsets.UTF_8)) } }.isSuccess
            _messages.send(if (ok) SensorLabMessage.REPORT_SAVED else SensorLabMessage.REPORT_SAVE_FAILED)
        }
    }

    fun clearLog() = log.clear()

    private fun buildReport(includePseudonyms: Boolean) = ReportPreview(
        includePseudonyms,
        DiagnosticReportFormatter.format(log.events.value, clock.instant(), appVersion, sdkInt, includePseudonyms, summaryLines),
    )

    override fun onCleared() {
        ble.stop()
        nfc.disarm()
    }
}
