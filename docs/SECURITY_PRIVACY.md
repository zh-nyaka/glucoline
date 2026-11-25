# Security & privacy

## Threat model (v0.1)

Assets: the user's glucose records and notes; identifiers of their sensors and nearby devices;
the correct functioning of an **active medical sensor** and its official app.

Out of scope for 0.1: a rooted/compromised phone, physical access to an unlocked phone.

## Controls

### No network
- The merged manifest contains **no `INTERNET` or `ACCESS_NETWORK_STATE` permission**; both are
  explicitly removed with `tools:node="remove"` in case a future library adds them.
- No analytics, crash reporting, ads, accounts, or remote config SDKs.
- Verify after every dependency change:
  `aapt2 dump permissions app/build/outputs/apk/debug/app-debug.apk`

Permissions in the 0.1 APK (as built):

| Permission | Why | Scope |
|---|---|---|
| `NFC` | Passive tag discovery | normal, install-time |
| `BLUETOOTH_SCAN` (`neverForLocation`) | BLE discovery on Android 12+ | runtime, requested only when the user taps "Разрешить" |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` | BLE scanning on Android 8–11 | `maxSdkVersion=30` |
| `ACCESS_FINE_LOCATION` | Android 8–11 return no BLE results without it | `maxSdkVersion=30`, runtime |
| `…DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Added by AndroidX Core; signature-level, app-internal | — |

`BLUETOOTH_CONNECT` is **not** requested: the app never connects, and advertised names are read
from the scan record. No location is computed or stored. All hardware features are declared
`required="false"`.

### Storage
- Measurements: Room DB in app-private storage. Settings: DataStore. Salt: private SharedPreferences.
- `android:allowBackup="false"` and `data_extraction_rules.xml` exclude every domain from cloud
  backup **and** device-to-device transfer (Android 12+).
- Raw NFC/BLE payloads are never persisted. Demo data is never persisted.
- "Удалить все измерения" in Settings deletes every row (with confirmation).

### Identifiers
- NFC UIDs and BLE MAC addresses are replaced immediately by an 8-hex-digit HMAC-SHA256
  pseudonym keyed with a random per-install salt (`Pseudonymizer`, `InstallSaltStore`).
  The raw value is never stored, logged or displayed.
- "Сбросить псевдонимы" rotates the salt; old pseudonyms become unlinkable.
- BLE device names are hidden unless they start with an allow-listed vendor prefix, and then
  everything after the prefix is masked (`ABBOTT…`) — serial numbers and personal device names
  ("Ivan's phone") are never shown.
- Pseudonyms are tagged as sensitive in `DiagnosticEvent` and are **redacted** in diagnostic
  reports unless the user ticks "Включить псевдонимы" in the preview.

### Logging
- The diagnostic log is in memory only (300 events max) and is cleared when the process dies.
- Events contain codes and sanitized metadata only — no glucose values, no UIDs/MACs, no names.
- The app does not write to Logcat.

### Exports
- Only through `ACTION_CREATE_DOCUMENT`: the user picks the destination; nothing is shared
  automatically. Diagnostic reports are previewed before copy/save.
- CSV cells that start with `= + - @ TAB CR` in user text are prefixed with `'` to block
  spreadsheet formula injection.
- Exported files are outside the app sandbox once written; the user is responsible for them.
  `.gitignore` excludes `*.csv` and `diagnostics-*.txt` so test exports are not committed.

## Builds

| Build | APK | NFC commands it can send |
|---|---|---|
| `standard` | `app-standard-debug.apk` | none |
| `research` | `app-research-debug.apk` (separate app id `…sensorlab.research`) | exactly `02 A1 07` (read patch info), only after the user ticks it for one scan, only to a TI ISO 15693 tag |

All transmission goes through `GuardedNfcTransport` → `NfcCommandPolicy` (allowlist). The
policy is unit-tested against every known state-changing command (docs/PROTOCOL_RESEARCH.md,
"Command blocklist").

## Interaction with an active sensor

| Risk | Mitigation |
|---|---|
| App sends commands that alter the sensor | Standard build: the tag is never connected. Research build: only the allowlisted read command `02 A1 07`; no write, activation, streaming or reset command can pass the policy. `FLAG_READER_SKIP_NDEF_CHECK` stops Android's automatic NDEF read. Only the standard anticollision/inventory the NFC stack performs on any tap occurs. |
| App steals NFC taps from the official app | Reader mode only while the user has pressed "Ждать метку", only while SensorLab is in the foreground, auto-off after first tag or 60 s. No manifest NFC intent filters. |
| App disrupts the official app's BLE link | No BLE connections, bonding or GATT. Scans are passive, short and user-initiated. |
| App shows misleading "connected/live" status | No such state exists in the model; dashboard always shows "Нет живых данных с датчика". |

## Future features (not implemented)

- **Local Wi-Fi transfer** must use explicit pairing with user approval on both ends,
  authenticated encryption (e.g. TLS with a pinned per-pairing key or Noise), session expiry and
  revocation, and must never run an unattended or unauthenticated listener.
- **Protocol drivers** need a separate review: see PROTOCOL_RESEARCH.md.
