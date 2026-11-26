package org.universalcgm.features.sensorlab

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.ConnectionState
import org.universalcgm.core.ui.ScreenScaffold
import org.universalcgm.drivers.api.CheckStatus
import org.universalcgm.drivers.api.DiagnosticReport
import org.universalcgm.drivers.api.DriverRegistry
import org.universalcgm.drivers.api.SensorDriver

class DevicesViewModel(private val registry: DriverRegistry) : ViewModel() {
    val drivers: List<SensorDriver> = registry.drivers

    val states: StateFlow<Map<String, ConnectionState>> =
        combine(drivers.map { d -> d.observeState().map { d.descriptor.driverId to it } }) { it.toMap() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _reports = MutableStateFlow<Map<String, DiagnosticReport>>(emptyMap())
    val reports: StateFlow<Map<String, DiagnosticReport>> = _reports.asStateFlow()

    fun diagnose(driverId: String) {
        val driver = registry.byId(driverId) ?: return
        viewModelScope.launch {
            val report = driver.diagnose()
            _reports.update { it + (driverId to report) }
        }
    }
}

@Composable
fun DevicesScreen(
    viewModel: DevicesViewModel,
    diagnostics: @Composable () -> Unit = {},
) {
    ScreenScaffold(title = stringResource(R.string.devices_title)) { padding ->
        DevicesContent(viewModel, diagnostics, Modifier.padding(padding))
    }
}

/**
 * The devices list + diagnostics, hosted by the «Устройства» tab in Настройки since the
 * bottom-nav tab was removed (owner request 2026-11-26).
 */
@Composable
fun DevicesContent(
    viewModel: DevicesViewModel,
    diagnostics: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val states by viewModel.states.collectAsStateWithLifecycle()
    val reports by viewModel.reports.collectAsStateWithLifecycle()
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
            item { diagnostics() }
            items(viewModel.drivers, key = { it.descriptor.driverId }) { driver ->
                DriverCard(
                    driver = driver,
                    state = states[driver.descriptor.driverId],
                    report = reports[driver.descriptor.driverId],
                    onDiagnose = { viewModel.diagnose(driver.descriptor.driverId) },
                )
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.devices_other_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(stringResource(R.string.devices_other_body), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
    }
}

@Composable
private fun DriverCard(driver: SensorDriver, state: ConnectionState?, report: DiagnosticReport?, onDiagnose: () -> Unit) {
    val d = driver.descriptor
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(d.family, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.devices_maturity, maturityLabel(d.maturity)), style = MaterialTheme.typography.bodyMedium)
            state?.let { Text(stringResource(R.string.devices_state, connectionStateLabel(it)), style = MaterialTheme.typography.bodyMedium) }
            driverNote(d.driverId)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

            Text(stringResource(R.string.devices_capabilities), style = MaterialTheme.typography.labelLarge)
            Capability.entries.forEach { CapabilityRow(it, it in d.capabilities) }

            Text(stringResource(R.string.devices_variants), style = MaterialTheme.typography.labelLarge)
            d.variants.forEach { v ->
                Text(
                    stringResource(
                        R.string.devices_variant,
                        if (v.region == "*") stringResource(R.string.variant_any_region) else v.region,
                        v.firmware ?: stringResource(R.string.variant_unknown_fw),
                        verificationLabel(v.verification),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(onClick = onDiagnose) { Text(stringResource(R.string.devices_diagnose)) }
            report?.checks?.forEach { c ->
                val status = stringResource(
                    when (c.status) {
                        CheckStatus.OK -> R.string.check_ok
                        CheckStatus.WARNING -> R.string.check_warning
                        CheckStatus.FAILED -> R.string.check_failed
                        CheckStatus.NOT_APPLICABLE -> R.string.check_na
                    },
                )
                Text("${c.code}: $status", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun CapabilityRow(capability: Capability, available: Boolean) {
    val label = capabilityLabel(capability)
    val status = stringResource(if (available) R.string.capability_available else R.string.capability_unavailable)
    Row(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "$label: $status" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (available) Icons.Filled.CheckCircle else Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(status, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun driverNote(driverId: String): String? = when (driverId) {
    "libre2-nfc-diagnostics" -> stringResource(R.string.note_libre2)
    "ottai-research" -> stringResource(R.string.note_ottai)
    "demo" -> stringResource(R.string.note_demo)
    else -> null
}
