package org.universalcgm.drivers.libre2ble

/** Shared test helper: build a ByteArray from ints (each masked to a byte). */
internal fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
