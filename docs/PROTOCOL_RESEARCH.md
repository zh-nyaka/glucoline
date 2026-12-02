# Protocol research notes

Status: **research only.** Nothing in this document is implemented in 0.1, and nothing here is a
promise that direct sensor reading or activation will ever be supported.

Statements marked *(community-reported)* come from public discussion and open-source projects and
have **not** been verified by this project. Treat them as hypotheses to test, not facts.

## FreeStyle Libre 2 (owner's region: Russia)

What 0.1 can observe passively (T-NFC-05 in DEVICE_TEST_PLAN.md):
- NFC technology list (expected: `NfcV`, ISO 15693).
- UID length and the ISO 15693 IC manufacturer byte (expected `0x07`, Texas Instruments).
- DSFID as cached by Android.

Background *(community-reported)*:
- Libre-family sensors use a TI RF430-series NFC chip with a small FRAM.
- Compared with Libre 1, Libre 2 data on NFC and over BLE is reported to be encrypted, and BLE
  streaming is reported to require an NFC-side enable/authorization step performed by an
  authorised app.
- Behaviour reportedly differs across regions and firmware generations (e.g. EU vs US, later
  "Plus"/updated-firmware sensors). **Russian-market sensors are not documented** in the sources
  we know of; region and firmware must be determined empirically and recorded per variant.
- Community decoders exist in open projects (e.g. xDrip+, Juggluco, DiaBLE). Some approaches rely
  on vendor-derived libraries or constants whose provenance and legality are unclear.

Open questions for the next milestone:
1. Exact product variant of the owner's sensors (packaging, region code, firmware/patch info) —
   which parts can be learned **without** sending vendor commands?
2. Is any data readable with standard ISO 15693 commands only, and is reading it side-effect
   free? (Requires review of the command set before any experiment.)
3. Does the official app's BLE link tolerate a second scanner nearby? (T-BLE-06 gives a first,
   passive answer.)
4. Licensing and legal position of each candidate decoding approach (see below).

## Findings from source review (2026-11-24)

Reviewed read-only, nothing executed: xDrip+ `cb3a3a8` (GPL-3.0), Juggluco `81f5968` (GPL-3.0),
DiaBLE `e6a909c` (MIT). File/line references are to those revisions.

Upstream repositories (owner-provided, 2026-11-26): Juggluco —
https://github.com/j-kaltes/Juggluco ; xDrip org —
https://github.com/orgs/xdrip/repositories .

- **Identification** is ISO 15693 custom command `0xA1` to IC manufacturer `0x07`, sent by all
  three apps at the start of every scan (Juggluco `AlgNfcV.java:243`, xDrip `NFCReaderX.java:652`,
  DiaBLE `NFC.swift:281`). Reply: flags byte + 6 bytes "patch info". byte[2] high nibble = family
  (3 = Libre 2), low nibble = generation; byte[3] = region (1 EU, 2 US, 4 AU/CA, 8 rest of world).
- **Russian Libre 2 is reported as `2B 0A 39 08` — security generation 2** (DiaBLE
  `Libre.swift:73`; rule `Libre.swift:47-56`, Juggluco `patch_profile.hpp:34-40`). To be confirmed
  on the owner's sensors (Stage A).
- **Gen1 (classic EU Libre 2)**: FRAM readable with standard `0x23` without authentication; the
  cipher is publicly documented and identical in DiaBLE and Juggluco.
- **Gen2**: FRAM and BLE require an authenticated session (`A1 22/20/1F/21`). The only open
  implementation is Juggluco (`cpp/libre2_imp/gen2/`), using hard-coded root keys with **no stated
  provenance**; they appear to be recovered from Abbott software. Importing them is a decision
  for the owner with legal risk — not done.
- **Raw → glucose**: every factory-calibrated path is Abbott code (Juggluco default loads
  Abbott's `libDataProcessing.so`; xDrip+ delegates to the external OOP2 app) or reverse-engineered
  from it (DiaBLE formula from LibreLink 2.3; Juggluco "independent" mode). The only path free of
  Abbott-derived algorithms is raw value + the user's own finger-stick calibration (xDrip+ style).
- **Enabling BLE streaming breaks LibreLink alarms/pairing** (DiaBLE README:22, Juggluco
  README:11, xDrip `strings.xml:1791`). Never on the active sensor.
- **Ottai**: none of the three projects talks to Ottai sensors (xDrip+ only reads the Ottai app's
  notifications, `UiBasedCollector.java:110-139`).

## Command blocklist

Enforced by `NfcCommandPolicy` as an **allowlist** — only `02 A1 07` can be transmitted in any
build; everything below is explicitly refused (and anything unknown is refused too):

| Command | Meaning (reported) |
|---|---|
| `A0` | Activate |
| `A1 1B` | Activate Libre 2 |
| `A1 1E` | Enable BLE streaming (breaks LibreLink alarms) |
| `A1 1A` | Unlock / decrypt FRAM in place |
| `A1 1D` | Disable Bluetooth |
| `A1 1F` | Authenticate (Gen2 session) |
| `A1 10`, `A1 1C` | Unknown |
| `A2`, `A3`, `A4` | Libre 1 vendor lock / raw read / unlock |
| `A8`, `A9` | Libre 3 receiver switch / event log |
| `B1`, `B2`, `B4` | Vendor write / lock blocks |
| `E0`, `E1`, `E2` | Reset / related (E1/E2 linked to sensor failure code 0x34) |
| `21`, `22`, `24`, `27`–`2A` | ISO 15693 write / lock / AFI / DSFID |

Never brute-force or "probe" commands (DiaBLE's `testNFCCommands()` does; do not replicate).

## Stage A — identification (implemented, research build only)

- Build: `researchDebug` (`app-research-debug.apk`, app name "SensorLab (исследование)",
  installs alongside the standard app). The standard build cannot send any command.
- User ticks "Прочитать сведения о датчике" before an armed scan. On the next tap of a TI
  ISO 15693 tag the app sends exactly `02 A1 07` once, closes the tag, and shows product code,
  family/generation, region and security generation. Bytes 4–5 are treated as sensitive in logs.
- Tests: `StageACommandTest` (allowlist, every blocklisted command, guarded transport, decoding).
- Device tests: T-NFC-07 (spare) then optionally T-NFC-08 (active) in DEVICE_TEST_PLAN.md.

### Decision after Stage A
- **Security gen 1** → Stage B can use the public Gen1 cipher; glucose via raw + finger-stick
  calibration.
- **Security gen 2** → choose: (a) use Juggluco as the reader and import its data;
  (b) port Juggluco's Gen2 code including keys of unknown provenance (owner's legal risk);
  (c) stop direct reading for this sensor type.

**Decision recorded 2026-11-25: the owner chose (b)** — "сделать как Juggluco читает".
Stage B below implements it; the keys and provenance are recorded in the log at the end of
this document.

## Stage B — Libre 2 gen2 BLE direct reading (implemented, research build only)

> **STATUS 2026-11-25 19:39: first successful end-to-end run on real hardware** (owner's
> RU Libre 2, Android): connect → Gen2 login → stream → decrypted frames (raw ≈ NFC raw).
> What it took: scan-first connect (name or stored address), REVERSED sensor address
> (Juggluco libre2.cpp:1757), adaptive write types, retryable transient GATT failures
> (write_133), deprecated write APIs, fast retry after a fresh NFC enable, watchdog for wedged
> stacks. NOT used: bonding/pairing (the sensor refuses SMP and drops the link when asked).

The research flavor now contains a full Libre 2 "security generation 2" pipeline
(`drivers/libre2-ble`; **not on the classpath of the standard build at all** — the standard
APK has no gen2 code and no `BLUETOOTH_CONNECT` permission, verified in the built artifacts):

1. **NFC enable** (`Gen2NfcSession`): user-initiated armed tap on a spare sensor → read root
   slot (`A1 22`), read challenge (`A1 20`), derive the sensor key, send the authenticated
   enable command (`A1 1E`, 19 bytes). All four command shapes are byte-exact allowlisted in
   `NfcCommandPolicy` (research mode only). The controller first identifies the sensor
   (`02 A1 07`) and refuses to enable anything that is not security generation 2.
2. **Provisioning** (`SensorProvisioning`): the 12-byte record + BLE address from the reply
   are persisted (research store, private preferences).
3. **BLE GATT** (`Libre2BleTransport`): connect to the reported address, discover service
   `0xFDE3`, login via characteristic `0xF001` (challenge → 19-byte authenticated request →
   25-byte response), subscribe to data characteristic `0xF002`, reassemble 20+18+8-byte
   fragments into 46-byte frames. Auto-reconnect with exponential backoff.
4. **Crypto** (`Gen2Crypto`, `SpeckCipher`): Speck-27/128 block cipher, CMAC KDF, session key
   derivation, CTR decryption of frames. Port of Juggluco's `gen2/protocol.c`; correctness is
   pinned by tests with vectors from an independent Python implementation of the same source
   (including Juggluco's published cipher self-test vector).
5. **Decode** (`BleFrame`): 7 trend + 3 history records (14-bit raw ADC, 12-bit temperature),
   sensor minute, payload CRC. Frames with a wrong CRC are dropped entirely.
6. **Glucose** (`RawCalibration`): raw → mg/dL through the user's own finger-stick calibration
   (least squares over up to 4 recent pairs; single pair = unit slope; slope clamped to a
   physically plausible range). No Abbott-derived conversion algorithm. Calibration is
   optional (owner decision 2026-11-25): without pairs, a documented placeholder scale
   produces provisional values marked `QualityStatus.UNCALIBRATED` — they are charted and
   visible, but never alarm-worthy; calibrated values are `QualityStatus.UNVERIFIED`, no
   trend arrows. Since 2026-11-30 the pairs are **per-sensor** (owner rule: «если датчик
   менялся, то прошлые калибровки к нему не относятся»): sensor minutes are only comparable
   within one sensor's lifetime, so every pair carries the sensor's NFC UID, and a sensor
   change (UID mismatch or a minute regression on the stream) drops the list — the very
   thing that made a replaced sensor show values from the previous sensor's calibration.

Driver: `Libre2BleDriver` (`libre2-ble-research`, EXPERIMENTAL, BLE_STREAM + HISTORY + ALERTS). The
`DriverRegistry` gained an explicit, documented research exception (`researchMode`) allowing
EXPERIMENTAL drivers to advertise data-stream capabilities and ALERTS (standard builds keep the
strict v0.1 policy; `ACTIVATION` stays forbidden everywhere). The ALERTS exception is the owner's
decision of 2026-11-25: best-effort threshold alarms with a loudly documented non-medical status
(docs/KNOWN_LIMITATIONS.md).

Safety gates kept: every NFC byte still passes `NfcCommandPolicy` (the gen2 shapes are
allowlisted only in research mode, after the user confirmed the spare-sensor warning dialog);
the enable command is never sent to an unidentified or non-gen2 tag.

Device tests for Stage B: T-NFC-10, T-BLE-10…T-BLE-14 in DEVICE_TEST_PLAN.md. All of them
require a **spare** sensor and assume it may be destroyed by the experiment.

## Ottai

Unknowns: exact model name/number, transport (BLE only? NFC for start-up?), whether the official
app uses bonding/encryption, data cadence, warm-up, regional variants.

Known from vendor manuals (Syai/Ottai share one stack, 2026-11-27 research):
the embedded firmware exposes two ports — **Port 1** GATT service/characteristics for glucose,
**Port 2** NFC NDEF carrying the transmitter MAC to the app at setup. Activation as described
for the M8: register an account → apply the sensor → scan the QR (sensor ID) → tap the phone
to the sensor (NFC, beep/vibration) → 30–60 min warm-up. Chinese-market sensors only activate
through the Chinese app (requires a +86 phone number); the international app rejects them
(community-reported error 103102).

**Probe tool (research builds, 2026-11-27):** Настройки → Диабет → «Ottai — проба датчика».
Read-only, three steps that mirror the READ halves of the vendor flow — no vendor app, no
account, no writes:
1. «Прочитать NFC-метку» — dumps the tag techs/UID and every NDEF record (type, hex, text);
   a MAC-looking payload auto-fills the field below.
2. «Сканировать BLE» — 15 s scan, optionally filtered by that MAC; dumps raw advertisement
   payloads (hex + service UUIDs).
3. «Дамп GATT» — connects, dumps the full service/characteristic table with property flags
   and the value of every readable characteristic.

Everything lands in the diagnostics log under `ottai.*` codes (dumps are `sensitiveKeys`:
present in reports only when pseudonyms are included — that is what to send for analysis).
If the GATT table shows a glucose-like characteristic, the next step is a notification
subscription test; if reads are blocked with insufficient-authentication, the vendor app's
handshake must first be captured via an HCI snoop log.

First passive steps (no pairing):
1. Record the exact model from packaging/app "About".
2. With the official Ottai app working, run a 20-s SensorLab BLE scan and note whether any
   allow-listed name prefix or service UUID appears (add the prefix to
   `BleSanitizer.VENDOR_PREFIXES` only if observed).
3. Check whether the sensor exposes an NFC tag (SensorLab NFC detection; passive).

The `ottai-research` driver stays a placeholder with no capabilities until these are answered.

## Safety and legal gates (must all pass before any non-passive experiment)

1. **Written experiment plan** per test: exact commands/bytes to be sent, expected effect, why
   it is believed safe, and how success/failure is detected.
2. **Only spare, unused sensors**, never the active one. Assume each test may destroy the
   spare sensor; budget for that.
3. **No activation, reset, or "enable streaming" commands** unless the plan explicitly covers
   them and a second person has reviewed it.
4. **Legal/licensing review** of any algorithm, table, key or code that originates from another
   project or from the vendor. Do not copy proprietary algorithms, binaries or keys, and do not
   bypass authentication without that review.
5. **Provenance log** (below) updated before code from any other project enters the repo.
6. Results recorded in DEVICE_TEST_PLAN.md style tables; capability flags in a driver are only
   added after the test proving them passes on the stated variant (`VerificationStatus`).

### Stop / rollback plan for experiments
- Stop immediately on any unexpected response, error or change in tag state.
- Never retry an unknown failure "to see what happens".
- Keep the official app and meter workflow untouched throughout.
- Code for experimental commands lives on a separate branch and is never merged into the
  release app without the review above.

## Provenance log

| Date | File(s) in this repo | Source project | Revision | Path in source | License | Reviewed by |
|---|---|---|---|---|---|---|
| — | — | (no code imported) | — | — | — | — |
| 2026-11-24 | `PatchInfo.kt` (field meanings and known-code table only, re-written, no code copied) | DiaBLE | e6a909c | `DiaBLE/Libre.swift:8-73`, `Sensor.swift:58-74` | MIT | Claude (assistant), pending owner |
| 2026-11-24 | `NfcCommandPolicy.kt` (command meanings for the blocklist, no code copied) | DiaBLE, Juggluco, xDrip+ | as above | see "Command blocklist" | MIT / GPL-3.0 | Claude (assistant), pending owner |
| 2026-11-25 | `SpeckCipher.kt`, `Gen2Crypto.kt`, `Gen2RootKeys.kt` (algorithmic port: Speck 27-round 128/64 cipher, CMAC KDF, auth request/response, frame decryption, CRC16; **includes the four 16-byte root keys and the two KDF labels, believed recovered from Abbott software, provenance unstated upstream**) | Juggluco | 81f5968 | `cpp/libre2_imp/gen2/protocol.c`, `protocol.h` | GPL-3.0 (compatible: this project is GPL-3.0) | Claude (assistant), owner accepted the risk 2026-11-25 ("как Juggluco") |
| 2026-11-25 | `Gen2NfcSession.kt` (FRAM read: `A1 1F` auth session + `A1 21` block reads + provisioning assembly), `NfcFram.kt` (344-byte FRAM layout: trend/history rings, age/pointers/CRC segments, 6-byte record format) | Juggluco | 81f5968 | `Gen2.java` (readAuthenticatedFram), `cpp/libre2_imp/processing/nfc_payload.hpp` | GPL-3.0 | Claude (assistant), pending owner |
| 2026-11-25 | `RawCalibration.kt` (wear-drift heuristic: `−0.048 × days` applied to extrapolated values, floor 0.5 — constants only, re-derived, no code copied) | xDrip+ | master (2026-11-21) | `app/src/main/java/com/eveningoutpost/dexdrip/models/Calibration.java` (~line 860, `LiParameters`) | GPL-3.0 | Claude (assistant), pending owner |
| 2026-11-25 | `Libre2BleTransport.kt` (service/characteristic UUIDs `FDE3`/`F001`/`F002`, login phases, 20+18+8 fragment assembly) | Juggluco | 81f5968 | `Libre2GattCallback.java`, `SuperGattCallback.java` | GPL-3.0 | Claude (assistant), pending owner |
| 2026-11-25 | `BleFrame.kt` (frame layout: 10 records, minute at 40, CRC at 42 of the 44-byte payload; record unpacking 14/12/5 bits) | Juggluco | 81f5968 | `cpp/libre2_imp/processing/ble_processing.hpp` | GPL-3.0 | Claude (assistant), pending owner |
| 2026-11-25 | `Gen2BleHandshake.kt` (login message flow, 7+18 response fragments) | Juggluco | 81f5968 | `Libre2GattCallback.java` (phase2/phase3) | GPL-3.0 | Claude (assistant), pending owner |
| 2026-12-02 | `drivers/libre2-abbott` (`abbott_jni_substitute.cpp` — substitute JNI environment: fake classes, va_list constructor dispatch, fake JavaVM; `abbott_bridge.cpp` — dlopen + symbol resolution (static `Java_..._DataProcessingNative_*` or RegisterNatives capture from the library's own `JNI_OnLoad`), `initialize`/`dpSetMaxAlgorithmVersion`/`P1` init sequence, `processScan`/`processStream` call shapes for the 2_7/2_10/pre-P1 signatures, sensor base 2010-01-01, parsertype 1095774808, the 69-byte token; `LibreLinkLibrarySource.kt` — runtime extraction of `lib/arm64-v8a/libDataProcessing.so` from the installed LibreLink APK) | Juggluco | primary (2026-11, `Sun Nov 15 13:57:27 CET 2026` file dates) | `cpp/jnisub.cpp`, `cpp/jnisub.hpp`, `cpp/jnisubin.hpp`, `cpp/subtrace.h`, `cpp/subtrace.c`, `cpp/glucose.hpp`, `cpp/libre2.cpp` (linklib, doabbottinit, subRegisterNatives, callAbbottAlg, processBlue, patchtimevalues), `java/tk/glucodata/getlibrary.java` | GPL-3.0 | Claude (assistant), pending owner |

**Deliberately NOT ported:** Juggluco's numeric pipeline (`libre2_imp/processing/numeric_*.hpp`,
the reverse-engineered Abbott calibration), and the Libre 1/EU "gen1" cipher (`eu_crypto.hpp`).
Abbott's `libDataProcessing.so` is **not ported and not bundled**: the `drivers/libre2-abbott`
bridge loads it at runtime after copying it out of the user's own installed LibreLink APK
(owner decision 2026-12-02, "путь 1" — the same distribution model Juggluco uses; the binary
is Abbott proprietary code and must never be redistributed with this project). The numeric
pipeline above remains available as the fallback if the owner later refuses the Abbott-binary
route (see KNOWN_LIMITATIONS.md).
