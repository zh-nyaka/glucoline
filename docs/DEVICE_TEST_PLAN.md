# Device test plan — v0.1

Everything in this plan is **passive**, except the explicitly marked Stage B research tests
(T-NFC-10, T-BLE-10+), which send commands to a **spare, deliberately sacrificed** sensor and
are irreversible for that sensor. Record each run in the results table at the end.

## Ground rules for the active FreeStyle Libre 2

1. Before any test: open the official app, scan the sensor normally, confirm a reading. Note the time.
2. Only tests marked **[active-sensor OK]** may be run with the active sensor.
3. After any test involving the active sensor: scan again with the official app and confirm it
   still reads normally. If it does not → **STOP** (see "Stop plan").
4. Never run any tool other than this app's SensorLab against the active sensor.
5. Spare (unactivated) sensors are **not used in 0.1**. Keep them sealed; a tap may be harmless,
   but there is no reason to risk it before the protocol milestone review.

### Stop plan
If the official app shows an error, a new "sensor not recognised/ended" message, or fails to read
after a SensorLab tap:
1. Stop using SensorLab immediately; uninstall the app if in doubt.
2. Use the finger-stick meter for decisions until the official app works again.
3. Follow the manufacturer's instructions / contact the manufacturer's support as you normally
   would for a sensor fault. Do not attempt any "fix" with third-party tools.
4. Record what happened (time, steps, screenshots of both apps) in the results table.

## Environment

- Phone model, Android version, NFC antenna location (usually upper-middle of the back).
- APK: `app-debug.apk` version 0.1.0, build date.
- Airplane mode **on** for T-OFF-*, otherwise any.

## Tests

| ID | Area | Steps | Expected |
|---|---|---|---|
| T-OFF-01 | Install / offline | Airplane mode on. `adb install`. Launch. | App opens on the disclaimer; no network error anywhere. |
| T-OFF-02 | Permissions | Settings → Apps → Universal CGM → Permissions | No "Internet"/"Network" listed; only "Nearby devices" (12+) or "Location" (8–11), both not granted until requested. |
| T-ONB-01 | Onboarding | Read disclaimer, tap "Понимаю, продолжить". Kill & relaunch. | Disclaimer not shown again. |
| T-MAN-01 | Manual entry | Add 5,6 mmol/L at current time with note "тест". | Appears in history with "Глюкометр · не проверено" and the note; dashboard "Последнее измерение" shows 5,6 with time and age. |
| T-MAN-02 | Validation | Try "56", "abc", empty, a time 1 h in the future. | Each shows a specific error; nothing is saved. |
| T-MAN-03 | Persistence | Add 3 entries. Force-stop app. Reboot phone. Reopen. | All 3 entries present with identical values/times. |
| T-MAN-04 | Edit/delete | Edit a note; switch units to mg/dL and back; delete one entry (confirm). | Value unchanged after unit switch; deleted entry gone after restart. |
| T-MAN-05 | Search | Search by note text, by "5,6", by date "24.11". | Matching rows only. |
| T-CHT-01 | Chart | Entries at different times; switch 3h/6h/12h/24h/7d. | Diamonds only, never connected by lines; x labels in local time; y axis in mmol/L. |
| T-DEM-01 | Demo | Settings → Демо-режим on. Dashboard. | Warning card "Включён демо-режим"; dashed curve with "ДЕМО" watermark; nightly gap hatched; "Последнее измерение" still shows only finger-stick. |
| T-DEM-02 | Demo isolation | With demo on, export CSV for today. | CSV contains only manual rows. |
| T-EXP-01 | CSV | Export last 30 days (standard). Open in LibreOffice/Google Sheets. | Columns as in CSV_SCHEMA.md; Cyrillic notes readable; times correct with offset. |
| T-EXP-02 | CSV Excel RU | Export with "Excel с русскими настройками". Open in Excel (ru). | Splits into columns; decimals with comma. |
| T-EXP-03 | Cancel | Start export, cancel the file picker. | Nothing written, no message. |
| T-NFC-01 | NFC off | Disable NFC, open SensorLab. | Card says NFC off with "Настройки NFC" button; no wait button. |
| T-NFC-02 | Non-sensor tag | Enable NFC. "Ждать метку". Tap a bank/transit card. | "Метка обнаружена", classification "Не ISO 15693…"; UID not shown (only length and pseudonym). Wait ends. |
| T-NFC-03 | Timeout | "Ждать метку", tap nothing for 60 s. | "Метка не обнаружена за отведённое время"; reader mode off (tapping a card now does nothing in this app). |
| T-NFC-04 | Background | "Ждать метку", press Home within 60 s. Reopen. | Log shows "ожидание остановлено (приложение свернуто)"; state idle. |
| T-NFC-05 **[active-sensor OK]** | Libre 2 passive detection | Pre-check per ground rules. In SensorLab tap "Ждать метку", hold phone to the sensor 1–2 s. Then post-check with the official app. | SensorLab shows "Метка обнаружена", techs include NfcV, UID length 8, manufacturer 0x07 (TI), class "похоже на семейство FreeStyle Libre". Official app reads normally afterwards. Record DSFID shown. |
| T-NFC-06 **[active-sensor OK]** | No interference when idle | With SensorLab **not** waiting (or app closed), scan the sensor with the official app. | Official app handles the tap; Universal CGM does not open or react. |
| T-NFC-07 | Stage A on a **spare** Libre 2 (research build) | Install `app-research-debug.apk`. SensorLab → tick "Прочитать сведения о датчике" → "Ждать метку" → hold phone to the sealed spare sensor 2–3 s without moving. | "Сведения о датчике": code, family LIBRE_2, region, security generation. Record the first 4 code bytes in results. Log shows `nfc.patch_info`. Spare sensor state unchanged (it stays "not activated" — do not scan it with the official app unless you intend to start it). |
| T-NFC-08 **[active-sensor OK, optional]** | Stage A on the active sensor | Pre-check per ground rules. Repeat T-NFC-07 on the active sensor. Post-check with the official app. | Same fields; official app still reads normally. The official app sends this same command on every scan. |
| T-NFC-09 | Allowlist holds | In the research build, check the log after T-NFC-07: only one `nfc.patch_info` per armed scan; a second tap without re-arming shows nothing new. | One command per armed scan. |
| T-NFC-10 **[spare sensor only — destroys LibreLink for that sensor]** | Stage B: enable BLE streaming | Research build. SensorLab → Libre 2 BLE section → read the warning → "Подключить датчик по NFC" → confirm the spare-sensor dialog → hold phone to the **spare** sensor 2–3 s without moving. | Log: `nfc.patch_info` (gen 2 confirmed), then `ble.streaming_enabled` with root slot 1 or 2. SensorLab shows "Поток включён". **LibreLink can no longer use this sensor — expected and irreversible.** |
| T-BLE-10 **[after T-NFC-10]** | BLE connect and login | Same screen → "Начать приём" → grant "Устройства поблизости" if asked. | Phase goes подключение → аутентификация gen2 → приём данных; frames received/decoded counters grow; no crash. |
| T-BLE-11 | Frames arrive every minute | Watch the counters for ~5 min. | ~1 frame per minute; decoded ≈ received; "Сырое значение" shows a plausible 14-bit number (roughly 1000–13000, varies with glucose). |
| T-BLE-12 | Calibration flow | Measure with the meter, enter the value in "Калибровка по глюкометру", add the pair. After a second pair 30+ min later, compare the next app value with a fresh meter reading. | A CGM series appears on the dashboard as "не проверено". Values are plausible but **not** validated; differences are recorded in the results table. |
| T-BLE-13 | Reconnect | Walk away until the sensor is out of range (phase → закрыто/переподключение), then return. | Stream resumes automatically; counters continue growing. |
| T-BLE-14 | Restart persistence | Kill the app, relaunch, "Начать приём". | Connects again from the stored provisioning without a new NFC tap. |
| T-BLE-16 | Background collection | With the stream running, press Home, turn the screen off for 30 min, then return. | Frames kept arriving (counters grew by ~30); notification updated; dashboard has the last 30 min of values. |
| T-BLE-17 | Reboot | Reboot the phone with the stream active. | The service restarts by itself within a minute (or after exempting the app from battery optimisation) and the stream resumes. |
| T-BLE-18 | Bluetooth toggle | Turn Bluetooth off for 5 min, then back on. | The stream does not die: phase cycles to reconnecting and recovers to "приём данных". |
| T-BLE-19 | Calibration persistence | Add a calibration pair, kill the app, relaunch. | The pair is still there ("Пар калибровки: 1"); values continue without re-entering. |
| T-BLE-20 | Threshold alarms | With the stream calibrated, set the low threshold above the current value and wait 2 min. Then set it back, wait 5 min, and set it below. | LOW alarm notification with insistent sound; tapping it stops the sound; a new crossing after ≥5 min in range raises again. |
| T-BLE-21 | No-data notification | Turn the sensor side (or walk out of range) for 15+ min with the service running. | "Нет данных с датчика" notification appears; disappears when frames resume. |
| T-BLE-15 | Standard build purity | Install `app-standard-debug.apk` alongside. | No Libre 2 BLE section in SensorLab; Devices shows Libre 2 as NFC-discovery-only. |
| T-BLE-01 | Permission flow | Fresh install, SensorLab → "Разрешить". Deny. Then "Настройки приложения" and grant. | Denied → stays in permission state, log records denial; after granting → "Искать (20 с)" available. |
| T-BLE-02 | Bluetooth off | Turn Bluetooth off. | Card shows "Bluetooth выключен" + settings button; no scan possible. |
| T-BLE-03 | Scan & stop | "Искать (20 с)". Watch list. Then run again and press "Остановить" after ~5 s. | Devices listed with RSSI, pseudonym, masked/hidden names; scan stops at 20 s / on button; "Поиск завершён/остановлен" with count. |
| T-BLE-04 | Throttle | Start/stop the scan 5 times quickly. | 5th start shows "Повторите через N с" instead of silently finding nothing. |
| T-BLE-05 | Background | Start scan, press Home. | Scan stops (log: scan finished, stopped_by_user=true). |
| T-BLE-06 **[active-sensor OK]** | Official link unaffected | While the official app is receiving BLE readings/alarms, run one 20-s scan. | Official app continues normally; no pairing prompts appear. Note whether an `ABBOTT…` device is listed (do not expect it — Libre 2 behaviour varies by region/firmware). |
| T-DIA-01 | Report | SensorLab → "Отчёт…". Toggle pseudonyms; copy; save to a file. | Preview has no glucose values, UIDs, MACs or names; pseudonyms appear only when toggled. |
| T-PRV-01 | Rotate pseudonyms | Detect the same card twice, rotate pseudonyms between detections. | Pseudonym changes after rotation. |
| T-PRV-02 | Delete all | Settings → "Удалить все измерения" → confirm. Restart. | History empty. |
| T-A11Y-01 | TalkBack | Enable TalkBack; navigate all 5 tabs. | Every control announced; chart announces period, unit, series counts and gaps; status cards announce text status (not just colour). |
| T-THM-01 | Dark mode | Switch system to dark theme. | All screens legible; demo still distinguishable by dash + label. |

## Results

| Date | Tester | Phone / Android | Test ID | Result (pass/fail) | Notes |
|---|---|---|---|---|---|
| 2026-11-25 | owner | Android 14 (sdk 36) | T-NFC-05, T-NFC-07, T-NFC-10 | pass | RU Libre 2 gen2 (root_slot=1). Patch info, FRAM auth, enable streaming all work. NFC instant reads stable across the day (raw 1172–1936). |
| 2026-11-25 | owner | Android 14 (sdk 36) | T-BLE-10 | pass | **First successful end-to-end BLE run** (19:39): scan_found_match → connected → login handshake → streaming; first_frame at 19:40 (raw=1893, minute=16528). BLE raw consistent with NFC raw (1893 vs 1889). Required: scan-first connect, reversed sensor address, transient-write retry, fresh-enable fast retry. Bonding is NOT used (sensor refuses SMP pairing — drops the link). |
| 2026-11-25 | owner | Android 14 (sdk 36) | T-BLE-16 | partial | Stream stayed alive across subsequent NFC scans (no disconnects in the 3-min window). Overnight/background persistence not yet observed. |
