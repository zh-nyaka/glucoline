# Known limitations — v0.1

## By design
- **No sensor data in the standard build.** The standard app reads glucose from nothing: no
  driver for FreeStyle Libre 2, Ottai or any other device. The dashboard always states
  "Нет живых данных с датчика".
- **Research builds (Stage B) read Libre 2 "gen2" sensors over BLE**, following the Juggluco
  path (docs/PROTOCOL_RESEARCH.md). Hard boundaries:
  - Enabling streaming **permanently re-targets the sensor to this phone**: LibreLink alarms
    stop working for that sensor. Only spare sensors may be used.
  - Values are **UNVERIFIED**: raw ADC converted only through the user's own finger-stick
    calibration; no trend arrows; the factory calibration algorithm is not used.
  - Until at least one calibration pair exists, no glucose value is shown at all (raw only).
  - Gen2 crypto requires root keys recovered from Abbott software (Juggluco, GPL-3.0); their
    legal status is unclear and the owner accepted that risk explicitly.
  - No alarms, no treatment advice, no clinical thresholds. Keep the meter for decisions.
- **No alarms, no treatment advice, no clinical thresholds.** Keep using the official app and
  the meter for decisions.
- Demo data is synthetic, in-memory only, and excluded from export.
- No statistics (TIR, averages, GMI) — deliberately postponed so that methods and limitations
  can be documented first (see doctor-viewer plan).

## Technical
- **Not yet tested on a physical phone.** Verified so far: unit/Robolectric tests (including
  the Libre 2 gen2 crypto port, cross-checked against an independent Python implementation of
  the Juggluco algorithm), lint (no issues), debug builds of both flavors, and a manual run on
  an Android 15 (API 35) emulator in airplane mode: onboarding, manual entry, persistence
  across force-stop and reinstall, demo chart with gap, BLE permission grant + 20-s scan that
  stops by itself, NFC "no hardware" state, Devices screen, and CSV export through the system
  file picker. Screenshots: docs/screenshots/.
  The emulator has no NFC and no BLE peers, so tag detection, the gen2 handshake and real BLE
  streaming still require DEVICE_TEST_PLAN.md on real hardware.
- **Stage B (research only) additional limitations:**
  - The gen2 handshake, GATT transport and frame decoding have never run against a real
    sensor; the protocol details come from Juggluco rev 81f5968 and may differ on later
    firmware. Test on a spare sensor first (T-NFC-10, T-BLE-10+).
  - Background collection exists since 2026-11-25 (foreground service, wake lock per frame,
    boot receiver — best effort), but OEM battery "optimisation" can still kill it; the user
    guide tells the user to exempt the app, as with Juggluco/xDrip.
  - **Calibration is optional (owner decision 2026-11-25):** without finger-stick pairs the
    driver still produces values, using a documented placeholder scale
    (`RawCalibration.DEFAULT_SLOPE`) and marking them `UNCALIBRATED`. They show that data
    flows and its rough direction, but absolute numbers can be far off; they are never fed
    to the alarm engine. Pairs are persisted (plain preferences) and survive restarts.
  - BLE history records (3 per frame, 15-min values) are decoded but not backfilled into the
    chart yet; only the per-minute current value is used.
  - The provisioning record is persisted unencrypted in private preferences (34 bytes); it
    grants stream access to whoever holds the device, like the sensor data itself.
  - Sensor minute → wall-clock anchoring uses the first received frame; phone clock jumps
    shift timestamps.
  - Bluetooth off is retried every 5 s indefinitely; other failures (bad key, missing
    service) stop the stream with an error instead of spinning.
  - **Threshold alarms (research, owner decision 2026-11-25) are best effort, not a medical
    alarm system**: they run on every value, calibrated or not — before calibration the
    numbers come from the placeholder scale, so false alarms and missed hypos are possible
    (the notification is marked "(не откалибровано)"); they depend on the process staying
    alive, they do not bypass Do Not Disturb, and OEM battery management can silence them.
    The user guide says so next to the settings.
- NFC classification is heuristic: "Libre-like" only means "ISO 15693 tag with a TI chip". It
  does not identify model, region (e.g. Russian-market variants), firmware, or sensor state.
  Some phones report NfcV UIDs in different byte order; both orders are accepted.
- BLE results depend on the OEM stack. Many devices use rotating random addresses, so the same
  physical device can appear with different pseudonyms across scans. `neverForLocation` may
  filter some beacon-type advertisements on Android 12+.
- Android 8–11 require system location to be on for BLE scan results (the app explains this
  but cannot change it).
- The diagnostic log is lost when the process is killed (intentional, privacy).
- The history list loads all measurements into memory; fine for years of manual entries,
  would need paging for high-frequency CGM data.
- Chart x-axis uses the phone's current time zone; entries keep their original offset in
  storage and in the `measured_at_local` CSV column.
- Robolectric UI tests run at a small default screen size; real-device layout on very small
  or very large screens is not yet checked.
- Release build is unsigned; no CI configured.
- Dependency versions are pinned to stable mid-2025 releases; newer versions exist.

## Localization
- UI strings are Russian, in `res/values/strings.xml` per module; adding `values-en/` etc. is
  enough to localize. Diagnostic event codes and the report header are intentionally English
  (stable identifiers for bug reports).
