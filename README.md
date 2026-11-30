# Universal CGM — SensorLab 0.1

Offline-first, experimental Android app for **diagnostics and manual glucose records**. It is
**not a medical device**. The **standard build** does not read glucose from any sensor. The
**research build** (since 2026-11-25) can read Libre 2 "gen2" sensors over BLE — see below.

What 0.1 does:

- Manual finger-stick entries (value, time, note) with edit/delete/search, stored on-device (Room).
- Dashboard chart (3 h / 6 h / 12 h / 24 h / 7 d) that keeps finger-stick, demo and CGM data as
  distinct series, never interpolates, and marks gaps.
- Optional, clearly labelled **demo mode** (synthetic data, never persisted or exported).
- **SensorLab**: passive, one-shot NFC tag detection (no commands sent to the tag) and a
  user-initiated, 20-second BLE discovery scan (no connect/bond), with a redacted event log and
  a previewable diagnostic report.
- **Devices**: driver registry showing exactly which capabilities exist (FreeStyle Libre 2: NFC
  discovery only, standard / BLE streaming + history, research; Ottai: research placeholder; Demo).
- CSV export of a chosen date range through the Storage Access Framework.
- No INTERNET permission, no accounts, analytics, ads or cloud. Backup/device-transfer disabled.

## Research build: Libre 2 direct reading (Stage B)

The research flavor (`app-research-debug.apk`) contains the Juggluco-style Libre 2 gen2 pipeline
(`drivers/libre2-ble`, absent from the standard APK): NFC enable-streaming session, GATT login,
frame decryption and raw-value capture. Glucose values are produced from your own finger-stick
calibration (no vendor algorithm), marked **не проверено**. Calibration is optional: without it
you still see values — computed by a documented placeholder scale and marked **не
откалибровано (приблизительно)**. The fit is anchored at the newest calibration pair (2026-11-30):
right after entering a meter value the display shows it, older pairs only shape the slope.
Calibration pairs belong to ONE physical sensor (owner rule 2026-11-30): raw scales differ per
sensor, so a sensor change — a different UID on the NFC enable/scan, or the stream's sensor
minute going backwards — drops the previous sensor's pairs; the next meter reading starts the
new sensor's calibration.
Display units follow the app setting (mmol/L by default).

⚠️ Enabling streaming **permanently breaks LibreLink alarms for that sensor** — use only spare
sensors. The gen2 keys come from community reverse engineering (GPL-3.0 Juggluco); their legal
status is unclear (docs/PROTOCOL_RESEARCH.md, "Provenance log").

Daily use (replacing a dedicated reader app) is supported in the research build: a foreground
service keeps the stream alive in the background (notification with the current value, per-frame
wake lock, boot receiver), calibration pairs are persisted (newest-first after the 2026-11-30
restore fix), Bluetooth toggles are retried, and reconnects use exponential backoff. Threshold
alarms (owner decision 2026-11-25) are included as **best effort** — since 2026-11-30 they ring
like an alarm clock (owner request): a looping ALARM-stream melody plus repeating strong
vibration until dismissed (tap, swipe, or the notification's «Отключить сигнал» button —
all work from the locked screen, no full-screen page), for both low and high. They are not
a medical alarm system. The rollout order for switching from
another app is documented in docs/USER_GUIDE_RU.md ("Переход с Juggluco") — spare sensor first.

Russian user guide: [docs/USER_GUIDE_RU.md](docs/USER_GUIDE_RU.md). Screenshots: [docs/screenshots/](docs/screenshots/).

## Repository layout

```
app/                         Activity, navigation, manual DI (AppContainer), onboarding
core/model                   Measurement, sources, quality, capabilities, states, pseudonymizer (pure Kotlin)
core/database                Room storage, DataStore settings, install salt (Android)
core/charts                  Chart model: windowing, gap detection, 7-day aggregation (pure Kotlin)
core/export                  CSV exporter, diagnostic report formatter (pure Kotlin)
core/ui                      Theme, accessible shared components, formatters (Compose)
drivers/api                  SensorDriver contract, DriverRegistry policy, in-memory log (pure Kotlin)
drivers/libre2-diagnostics   Passive NFC discovery + Libre 2 diagnostic driver (Android)
drivers/libre2-ble           Libre 2 gen2 BLE streaming: crypto, NFC enable, GATT, driver
                             (research builds only — not in the standard APK)
drivers/ottai-stub           Research placeholder, no I/O (pure Kotlin)
drivers/demo                 Deterministic synthetic generator + demo driver (pure Kotlin)
features/dashboard           Overview screen + Canvas chart
features/readings            Manual entry, history, search
features/sensorlab           NFC/BLE diagnostics, event log, Devices screen
features/settings            Units, demo mode, CSV export, privacy, about
docs/                        Architecture, privacy, test plan, protocol research, limitations, CSV schema, user guide
```

## Build

Requirements: JDK 17, Android SDK with platform `android-36` and build-tools `35.0.0`.
The Gradle wrapper (8.13) downloads everything else.

```bash
# point Gradle at the SDK (or set ANDROID_HOME)
echo "sdk.dir=/path/to/android/sdk" > local.properties

./gradlew test            # all JVM + Robolectric tests (debug variant)
./gradlew lint            # Android lint (abortOnError = true)
./gradlew assembleDebug   # -> app/build/outputs/apk/{standard,research}/debug/*.apk
adb install -r app/build/outputs/apk/standard/debug/app-standard-debug.apk
```

Two flavors: **standard** (passive only) and **research** (adds the single allowlisted Libre
identification command, Stage A; **and Stage B since 2026-11-25: direct Libre 2 gen2 BLE reading
"как Juggluco"** — NFC enable + GATT stream + decryption + user finger-stick calibration; separate
app id, can be installed alongside). See docs/PROTOCOL_RESEARCH.md.

Without Android Studio, a minimal local toolchain (no sudo) can be set up like this (macOS arm64):

```bash
mkdir -p ~/android-toolchain && cd ~/android-toolchain
curl -fL -o jdk17.tar.gz "https://api.adoptium.net/v3/binary/latest/17/ga/mac/aarch64/jdk/hotspot/normal/eclipse"
mkdir jdk && tar -xzf jdk17.tar.gz -C jdk --strip-components=1
curl -fL -o cmdline.zip "https://dl.google.com/android/repository/commandlinetools-mac-13114758_latest.zip"
mkdir -p sdk/cmdline-tools && unzip -q cmdline.zip -d sdk/cmdline-tools && mv sdk/cmdline-tools/cmdline-tools sdk/cmdline-tools/latest
export JAVA_HOME=~/android-toolchain/jdk/Contents/Home
yes | sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$PWD/sdk --licenses
sdk/cmdline-tools/latest/bin/sdkmanager --sdk_root=$PWD/sdk "platforms;android-36" "build-tools;35.0.0" "platform-tools"
```

Release builds (`assembleRelease`) are minified but unsigned; signing is intentionally not configured.

## Status and safety

Read [docs/KNOWN_LIMITATIONS.md](docs/KNOWN_LIMITATIONS.md) and
[docs/SECURITY_PRIVACY.md](docs/SECURITY_PRIVACY.md) before using the app next to an active sensor.
Hardware behaviour (NFC, BLE) can only be verified on a physical phone; see
[docs/DEVICE_TEST_PLAN.md](docs/DEVICE_TEST_PLAN.md).

License: GPL-3.0-or-later ([LICENSE](LICENSE), rationale in [LICENSE_DECISION.md](LICENSE_DECISION.md)).
