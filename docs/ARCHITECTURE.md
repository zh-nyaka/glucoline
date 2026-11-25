# Architecture

## Goals that shape the design

- Offline-first; no network code or permission.
- Data provenance is explicit end-to-end: every value carries its source and quality, and
  different sources are never merged into one series or statistic.
- Device support is added driver-by-driver behind a capability contract, and a driver can only
  advertise what has been verified.
- Pure logic lives in plain Kotlin modules so it is unit-tested on the JVM without Android.

## Module graph

| Module | Depends on |
|---|---|
| `app` | all modules below (wiring only) |
| `features:dashboard` | `core:ui`, `core:charts`, `core:database`, `drivers:demo` |
| `features:readings` | `core:ui`, `core:database` |
| `features:sensorlab` | `core:ui`, `core:export`, `drivers:api`, `drivers:libre2-diagnostics` |
| `features:settings` | `core:ui`, `core:database`, `core:export` |
| `drivers:libre2-diagnostics` | `drivers:api` |
| `drivers:demo`, `drivers:ottai-stub` | `drivers:api` |
| `drivers:api` | `core:model`, coroutines |
| `core:ui`, `core:database`, `core:charts`, `core:export` | `core:model` |
| `core:model` | — (JDK only) |

Rules:

- `core:*` and `drivers:*` never depend on `features:*` or `app`.
- Features never depend on each other; `app` wires them together.
- Pure Kotlin (JVM) modules: `core:model`, `core:charts`, `core:export`, `drivers:api`,
  `drivers:demo`, `drivers:ottai-stub`. Android library modules: everything else.
- Room is an implementation detail of `core:database` (`createMeasurementRepository()` is the
  only entry point the app uses).

The spec's proposed module list was followed, with two adjustments: shared Compose components
live in an extra `core:ui` module, and the Devices screen lives in `features:sensorlab`
(it needs the same driver/registry dependencies). `docs/doctor-viewer` is documentation only.

## Layers

MVVM + repository:

- **Screens** (Compose) observe `StateFlow`s with `collectAsStateWithLifecycle`, send intents to
  the ViewModel, and contain no business logic.
- **ViewModels** combine repository flows and settings into immutable UI state; heavy work
  (chart model, demo series) runs on `Dispatchers.Default`.
- **Repositories**: `MeasurementRepository` (Room), `SettingsRepository` (DataStore).
- **Drivers**: `SensorDriver` implementations, registered in `DriverRegistry`.

DI is manual (`app/.../AppContainer.kt`). Hilt was not used: the graph has ~15 objects, and
manual wiring keeps the build small and every dependency visible in one file. ViewModels are
created with `viewModel { … }` initializers per navigation destination.

Navigation: single `MainActivity`, Navigation-Compose with a bottom bar
(Обзор / Измерения / SensorLab / Устройства / Настройки). First launch shows the disclaimer
onboarding until the user accepts it (stored in DataStore).

## Data contract

`core/model/.../Measurement.kt`

| Field | Meaning |
|---|---|
| `id` | Random UUID (manual) or deterministic name-based UUID (demo) |
| `measuredAt` | UTC instant the sample was taken |
| `measuredAtOffset` | Device UTC offset at that moment (for local display/export) |
| `receivedAt` | UTC instant the app received/saved it (kept unchanged on edit) |
| `valueMgDl` | **Canonical value, mg/dL, `Double`**. mmol/L = mg/dL ÷ 18.0182 |
| `sourceType` | `MANUAL_METER` · `DEMO` · `CGM` |
| `sourceDriverId` | `manual`, `demo`, or a driver id |
| `sessionRef` | Pseudonymous sensor/session reference, never a serial number |
| `qualityStatus` | see below |
| `trend` | Only allowed on `CGM` + `VERIFIED` (enforced in `init`) |
| `note` | Only allowed on `MANUAL_METER`, ≤ 500 chars |

Quality semantics:

- `VERIFIED` — from a driver whose decoding is verified against reference data for that
  device/firmware variant and passed integrity checks. Nothing produces this in 0.1.
- `UNVERIFIED` — plausible but not machine-verified: every manual entry and every demo value.
- `STALE` — already older than its source's freshness window when received (e.g. backfill);
  may be charted, never shown as current.
- `INVALID` — failed validation; kept only for diagnostics and excluded from charts.

Source kinds: `MANUAL_METER` = capillary blood, `CGM` = interstitial fluid, `DEMO` = synthetic.
They are always separate chart series (markers vs lines), separate legend entries and a separate
`sample_kind` CSV column.

Precision: mmol/L input with one decimal round-trips exactly through mg/dL (tested for
1.0–35.0). Editing a value without changing its text keeps the stored mg/dL value bit-for-bit,
so switching display units cannot cause drift.

Raw sensor payloads are never persisted. Demo values are never persisted
(`RoomMeasurementRepository.save` rejects them) and never exported (`MeasurementCsvExporter`
rejects them).

## Driver API

`drivers/api/.../SensorDriver.kt`

```kotlin
interface SensorDriver {
    val descriptor: SensorDescriptor              // id, family, vendor, maturity, capabilities, variants
    fun observeState(): Flow<ConnectionState>
    suspend fun diagnose(): DiagnosticReport
    fun readings(): Flow<Measurement>
    suspend fun start(): DriverResult<Unit>
    suspend fun stop(): DriverResult<Unit>
    suspend fun readHistory(): DriverResult<List<Measurement>>
    suspend fun activate(): DriverResult<Unit>    // final → Unsupported in BaseSensorDriver
}
```

- `DriverResult` = `Success` | `Unsupported(capability)` | `Failure(DriverError)`.
  Unsupported operations never pretend to succeed.
- `BaseSensorDriver.guarded(cap) { … }` runs a block only if the capability is advertised.
- `ConnectionState` has a `Streaming` state used **only** by the research Libre 2 BLE driver
  (Stage B); the standard build never sees it.
- `SensorDescriptor.variants` lists region / firmware / verification status per variant.
- `DriverRegistry` validates every driver at startup (and in tests):
  - `ACTIVATION` and `ALERTS` are forbidden in 0.1;
  - `NFC_READ` / `BLE_STREAM` require `DriverMaturity.VERIFIED`, **except** in research builds
    with the explicit `researchDataStreams` flag, which exists solely for the Stage B Libre 2
    driver (values stay `UNVERIFIED` there; the standard app keeps the strict policy);
  - research placeholders have no capabilities; diagnostic drivers produce no data;
    synthetic drivers produce only `DEMO`; sensor drivers produce only `CGM`.

| Driver | Build | Maturity | Capabilities | Produces |
|---|---|---|---|---|
| `libre2-nfc-diagnostics` | both | DIAGNOSTIC_ONLY | NFC_DISCOVERY | nothing |
| `libre2-ble-research` | research only | EXPERIMENTAL | BLE_STREAM, HISTORY | CGM (UNVERIFIED, user-calibrated) |
| `ottai-research` | both | RESEARCH_PLACEHOLDER | — | nothing |
| `demo` | both | SYNTHETIC | HISTORY | DEMO |

## NFC discovery

`drivers/libre2-diagnostics`

- `NfcDiscoveryMachine` — pure reducer: `NoHardware | Disabled | Idle | Waiting | Detected |
  TimedOut | Failed`. One-shot: the first tag ends the wait; stray callbacks are ignored.
- `AndroidNfcDiscoveryController` — enables reader mode only while armed **and** the activity is
  resumed (`MainActivity.onResume/onPause`), with `FLAG_READER_SKIP_NDEF_CHECK`. 60 s timeout.
  Never calls `connect()`/`transceive()`. Builds an `NfcTagSnapshot` from cached tag data
  (tech list, UID length, ISO 15693 manufacturer byte, DSFID, pseudonym), then drops the `Tag`.
- `TagClassifier` — `ISO15693_LIBRE_LIKE` (NfcV + TI manufacturer code) / `ISO15693_OTHER` /
  `NOT_ISO15693`. "Libre-like" is not a compatibility claim.
- The manifest declares **no NFC intent filters**, so the app is never launched by a tap.

## BLE discovery

`features/sensorlab/.../ble`

- `BleDiagnostics` — state machine: `Unsupported | PermissionRequired | BluetoothOff |
  LocationServicesOff | Ready | Scanning | Throttled | Completed | Failed`.
- Scans only on user action, for 20 s, `SCAN_MODE_LOW_LATENCY`; stops on user stop, timeout,
  screen `ON_STOP`, and `ViewModel.onCleared`.
- `ScanRateLimiter` keeps below Android's 5-starts-per-30-s silent throttle and shows a countdown.
- `BleSanitizer` — MAC → per-install pseudonym; names hidden unless they start with an
  allow-listed vendor prefix (then masked, e.g. `ABBOTT…`); SIG UUIDs shortened; only company
  IDs from manufacturer data, never payload bytes.
- Never connects, bonds, reads GATT or subscribes.

## Libre 2 BLE streaming (research builds only)

`drivers/libre2-ble` — Stage B (docs/PROTOCOL_RESEARCH.md). The module is a
`researchImplementation` dependency, so the standard APK contains none of this code
(verified in the built artifacts) and requests no `BLUETOOTH_CONNECT`.

- `SpeckCipher` / `Gen2Crypto` / `Gen2RootKeys` — algorithmic port of Juggluco's gen2 crypto
  (Speck-27/128, CMAC KDF, session keys, CTR frame decryption, CRC16). Test vectors come from
  an independent Python implementation of the same C source; the key provenance risk is
  documented in the provenance log.
- `Gen2NfcSession` — the NFC enable exchange (root slot → challenge → authenticated `A1 1E`).
  Reaches the tag only through the policy-guarded transport, only in research mode, only on
  TI Libre-like tags identified as security generation 2, only after a user confirmation
  dialog. After it succeeds, **LibreLink alarms stop working for that sensor** (irreversible,
  spare sensors only).
- `Gen2BleHandshake` (pure logic) + `Libre2BleTransport` (Android GATT) — login on
  characteristic `0xF001`, frames on `0xF002` (service `0xFDE3`), 20+18+8-byte fragment
  reassembly, reconnect with backoff.
- `BleFrame` — 7 trend + 3 history records, sensor minute, CRC-checked; bad frames are
  dropped, never partially trusted.
- `RawCalibration` — glucose only from the user's finger-stick pairs (least squares, clamped
  slope); **no Abbott-derived algorithm**; uncalibrated ⇒ raw only, no glucose values.
- `Libre2BleDriver` — `EXPERIMENTAL`, BLE_STREAM + HISTORY, CGM values `UNVERIFIED`, no
  alarms, warm-up/expire handling, 24 h in-memory history.
- Research app wiring lives in `app/src/research` (flavor source set): the driver, the NFC
  hook for the discovery controller, a preference-backed provisioning store and a SensorLab
  section for enable/start/stop/calibration. `app/src/standard` provides empty no-ops with the
  same signatures, so shared code never references the research module.

## Charts

`core/charts`: `ChartModelBuilder.build(measurements, window, now, unit, sources)`

- Filters to `[now − window, now]`, drops `INVALID` and hidden sources.
- Continuous series are split where consecutive samples are > 15 min apart; each split is a
  `Gap`, plus a leading gap (window start → first sample) and a trailing gap (last sample → now)
  so stale data is visibly stale.
- 7-day view: continuous data is bucketed into 30-min buckets **within** segments (never across
  a gap); point time = mean timestamp of real samples; min/max kept as a band.
- Finger-stick values are unconnected markers and never aggregated.
- Y axis defaults to 2–14 mmol/L (50–250 mg/dL) and expands to fit data. No target-range band
  is drawn (no clinical thresholds in 0.1).

`features/dashboard/GlucoseChart.kt` draws with Compose Canvas. Source is encoded by shape:
diamonds (finger-stick), dashed line + "ДЕМО" watermark (demo), solid line (CGM). Gaps are
hatched. The chart has a full text description for screen readers.

## Export

`core/export/MeasurementCsvExporter` — see [CSV_SCHEMA.md](CSV_SCHEMA.md). The app writes only
to a URI the user creates via `ACTION_CREATE_DOCUMENT` (`DocumentSink`).
`DiagnosticReportFormatter` produces the plain-text SensorLab report (no glucose values; pseudonyms
redacted unless the user opts in on the preview).

## Persistence

- Room DB `universal-cgm.db`, schema v1 exported to `core/database/schemas/`.
  No destructive migration fallback; every schema change must add a `Migration`.
- DataStore `settings`: unit, demo mode, disclaimer accepted, CSV dialect.
- SharedPreferences `install_salt`: 32 random bytes for pseudonyms (rotatable in Settings).
- Diagnostic log: in memory only (bounded to 300 events).

## Toolchain

| Component | Version | Why |
|---|---|---|
| JDK | 17 | Required by AGP 8.x |
| Gradle | 8.13 (wrapper) | Required by AGP 8.11 |
| Android Gradle Plugin | 8.11.1 | Stable, supports compileSdk 36 |
| Kotlin / KSP | 2.1.21 / 2.1.21-2.0.1 | Stable K2 compiler; Compose compiler plugin |
| Compose BOM | 2025.06.01 | Material 3 1.3.x |
| Room | 2.7.2 | KSP, `@Upsert`, schema export |
| Lifecycle / Navigation | 2.9.1 / 2.9.0 | `collectAsStateWithLifecycle`, `LifecycleEventEffect` |
| DataStore | 1.1.7 | Preferences |
| Coroutines | 1.10.2 | |
| Robolectric | 4.15.1 | JVM tests for Room, DataStore and Compose UI |

SDK levels: `compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`.
minSdk 26 gives `java.time` without core-library desugaring, adaptive icons, and covers the vast
majority of phones in use; NFC reader mode (API 19) and the BLE scanner (API 21) are below it.

Versions are pinned rather than bleeding-edge; newer releases exist and can be adopted after
re-running the test suite.

## Testing

- Pure modules: JUnit4 + kotlin-test + coroutines-test.
- Android modules: Robolectric (SDK 34 runtime) for Room, DataStore, `InstallSaltStore`, and
  Compose UI tests (`features:readings`, `features:dashboard`).
- Unit tests run on the debug variant only (release unit-test variants are disabled in the root
  build file because the Compose test manifest is debug-only).
- Hardware behaviour is covered by [DEVICE_TEST_PLAN.md](DEVICE_TEST_PLAN.md).
