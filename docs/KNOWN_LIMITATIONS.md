# Known limitations — v0.1

## By design
- **No sensor data in the standard build.** The standard app reads glucose from nothing: no
  driver for FreeStyle Libre 2, Ottai or any other device. The dashboard always states
  "Нет живых данных с датчика". The standard build contains **no native code** (the
  `drivers:libre2-abbott` module is research-only, like `drivers:libre2-ble`).
- **Research builds (Stage B) read Libre 2 "gen2" sensors over BLE**, following the Juggluco
  path (docs/PROTOCOL_RESEARCH.md). Hard boundaries:
  - Enabling streaming **permanently re-targets the sensor to this phone**: LibreLink alarms
    stop working for that sensor. Only spare sensors may be used.
  - Values are **UNVERIFIED**: raw ADC converted only through the user's own finger-stick
    calibration; no trend arrows; the factory calibration algorithm is not used. The fit is
    **anchored at the newest calibration pair** (2026-11-30, after raw 1226 showed 161 mg/dL
    against a meter 97.3): the display reproduces the meter value right after calibrating,
    older pairs only shape the slope (recency-weighted, xDrip/Juggluco style), and the
    sensor-age wear drift (−4.8 %/day, xDrip) is applied between calibrations. Estimates
    outside the meter range 1.1–33.3 mmol/L = 20–600 mg/dL (owner 2026-11-27) are refused
    outright — never displayed, stored or alarmed on (added 2026-11-26 after an owner scan
    displayed −0.5 mmol/L).
  - Until at least one calibration pair exists, values use the documented placeholder scale
    and are marked `UNCALIBRATED` (owner decision 2026-11-25: calibration optional, values
    always flow).
  - Gen2 crypto requires root keys recovered from Abbott software (Juggluco, GPL-3.0); their
    legal status is unclear and the owner accepted that risk explicitly.
  - Threshold alarms exist (research, best effort — see the alarms bullet below); no
    treatment advice, no clinical thresholds. Keep the meter for decisions.
- **No treatment advice, no clinical thresholds.** Keep using the official app and
  the meter for decisions.
- **Abbott factory-calibration bridge (research, added 2026-12-02, owner decision "путь 1").**
  `drivers/libre2-abbott` builds `libabbottbridge.so`, which dlopens Abbott's own
  `libDataProcessing.so` and feeds it raw stream packets / FRAM scans through a substitute
  JNI environment (a port of Juggluco's jnisub.cpp). Consequences:
  - The binary is **extracted at runtime from the user's installed LibreLink APK**
    (`LibreLinkLibrarySource`) and is **never downloaded, bundled or committed** — Abbott
    proprietary code, personal use only, same model Juggluco uses. No LibreLink installed ⇒
    no factory values (the finger-stick calibration remains the fallback).
  - Values it produces are the **same numbers LibreLink displays** (factory calibration,
    per-sensor coefficients, temperature compensation, filtering, trend arrows and rate —
    `Measurement.trend` is populated from the algorithm's own rate, measurements are
    `QualityStatus.FACTORY`). Expect meter agreement ~9–12% MARD — the physical ceiling of
    interstitial-vs-blood; exact coincidence is impossible during rapid changes regardless
    of software.
  - Integrated end-to-end: every decrypted stream packet and every NFC FRAM scan goes to
    the bridge first; when it answers, its value replaces the finger-stick estimate, when
    it does not (or throws) the finger-stick path runs unchanged — the bridge failing never
    stops the stream. The bridge's per-sensor algorithm state is persisted in filesDir;
    the 6-byte patch info it feeds on is captured by the NFC sessions and stored in
    SharedPreferences. The estimator calls run on the GATT/NFC threads behind one mutex.
  - It has never run against a real sensor yet (the C++ is syntax-checked and a faithful
    port of code Juggluco runs in production, but the first end-to-end test is on hardware).
  - Fallback order: Abbott bridge → finger-stick `RawCalibration` (placeholder slope) —
    the status (`estimateSource`) and the measurement quality say which one produced a number.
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
    boot receiver — best effort), but OEM battery "optimisation" can still kill it; the
    research build now asks for the Doze exemption directly in SensorLab («Подготовка
    телефона», added 2026-11-26 — one button per system setting: notifications, battery
    exemption, Bluetooth, NFC, plus a link for OEM autostart screens), the way
    Juggluco/xDrip do it. Nothing is toggled silently; each button opens the system's own
    dialog.
  - **Calibration is optional (owner decision 2026-11-25):** without finger-stick pairs the
    driver still produces values, using a documented placeholder scale
    (`RawCalibration.DEFAULT_SLOPE`) and marking them `UNCALIBRATED`. They show that data
    flows and its rough direction, but absolute numbers can be far off; they are never fed
    to the alarm engine. Pairs are persisted (plain preferences) and survive restarts.
    A single pair anchors the placeholder slope through the pair (fixed 2026-11-26: the
    previous unit slope, 1 mg/dL per raw unit ≈ 10× the physical one, extrapolated one
    morning pair into −0.5 mmol/L).
  - **First overnight run (owner log 2026-11-26, fixed the same day):** every successful
    login emitted a spurious FAILED event (the login response arrives as 7+18 fragments and
    "incomplete" was misread as "failed"), so the first routine disconnect (supervision
    timeout at 00:45) permanently killed the reconnect loop — no data until a manual NFC
    tap, which is why the clock digits showed "?" by morning. Reconnects after routine
    disconnects (status 8/19/147) now continue; deep Doze can still stretch the retry
    cadence (exempt the app from battery optimisation), and a sensor orphaned for hours
    still wants one NFC re-enable tap — a failed tap now shows its error in the UI instead
    of failing silently.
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
    alive, and aggressive OEM battery management can silence them. Since 2026-11-30 an alarm
    rings like an alarm clock (owner request: «прям как будильник»): the melody loops on the
    ALARM audio stream and a strong amplitude-255 vibration pattern repeats — both played by
    the app itself (Juggluco's `Notify`/`ScanNfcV` recipe, not the notification channel,
    whose insistent behaviour OEMs break); no full-screen page and no screen wake (owner
    decision 2026-11-30: the ringing alone must alert, the display stays dark). The ringing
    stops only on a user action — tap, swipe of the notification, or its «Отключить сигнал»
    button, all three working from the locked screen — or when values are back in range for
    5 minutes (deliberate: a recovered hypo at 3 a.m. should not wake anyone). If the
    process is killed mid-ring, the system restarts it and the next out-of-range value
    re-raises within a minute. The channel asks to bypass Do Not Disturb — honoured only after the user
    grants "Do Not Disturb access" (also in the checklist). The value/clock-digits channel
    follows Juggluco's recipe (IMPORTANCE_HIGH, no channel sound) so the digit icon always
    renders in the status bar. The user guide says so next to the settings.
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
