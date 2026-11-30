package org.universalcgm.drivers.libre2ble

import org.universalcgm.core.model.Capability
import org.universalcgm.core.model.DeviceVariant
import org.universalcgm.core.model.DriverMaturity
import org.universalcgm.core.model.MeasurementSource
import org.universalcgm.core.model.SensorDescriptor
import org.universalcgm.core.model.VerificationStatus

/**
 * The Libre 2 BLE driver's identity card for the Devices screen and the driver registry:
 * experimental, BLE stream + history + alerts, RU and world gen2 variants, produces CGM
 * values. Verification is UNTESTED on purpose — see docs/PROTOCOL_RESEARCH.md.
 */
internal fun libre2BleDescriptor(): SensorDescriptor = SensorDescriptor(
    driverId = Libre2BleDriver.DRIVER_ID,
    family = "FreeStyle Libre 2",
    vendor = "Abbott",
    maturity = DriverMaturity.EXPERIMENTAL,
    capabilities = setOf(Capability.BLE_STREAM, Capability.HISTORY, Capability.ALERTS),
    variants = listOf(
        DeviceVariant(region = "RU", firmware = "gen2", verification = VerificationStatus.UNTESTED),
        DeviceVariant(region = "*", firmware = "gen2", verification = VerificationStatus.UNTESTED),
    ),
    producesSource = MeasurementSource.CGM,
)
