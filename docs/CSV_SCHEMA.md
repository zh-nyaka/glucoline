# CSV export schema — version 1

One row per measurement, sorted by `measured_at_utc`. Produced by
`core/export/MeasurementCsvExporter`.

- Encoding: UTF-8 **with BOM** (so Excel detects UTF-8 and shows Cyrillic notes correctly).
- Line endings: CRLF. Quoting: RFC 4180 (fields containing the delimiter, `"`, CR/LF, or
  leading/trailing spaces are quoted; `"` is doubled).
- Dialects (chosen in Settings):
  - `STANDARD` — `,` delimiter, `.` decimal mark (LibreOffice, Google Sheets, pandas, R).
  - `EXCEL_RU` — `;` delimiter, `,` decimal mark (Excel with Russian regional settings).
- Demo data is never exported.

| Column | Type | Description |
|---|---|---|
| `schema_version` | int | `1`. Repeated on every row so files can be concatenated |
| `id` | UUID | Stable measurement id |
| `measured_at_utc` | ISO 8601 instant | e.g. `2026-11-24T09:30:00Z` |
| `measured_at_local` | ISO 8601 with offset | Local wall time with the offset in effect on the device when recorded, e.g. `2026-11-24T12:30:00+03:00`; a zero offset is written as `Z` |
| `received_at_utc` | ISO 8601 instant | When the app saved/received the value (unchanged by later edits) |
| `value_mg_dl` | decimal, 1 dp | Canonical value |
| `value_mmol_l` | decimal, 1 dp | `value_mg_dl / 18.0182`, rounded half-up |
| `source_type` | enum | `MANUAL_METER` · `CGM` (· `DEMO` never appears) |
| `sample_kind` | enum | `CAPILLARY_BLOOD` (meter) · `INTERSTITIAL_FLUID` (CGM) |
| `source_driver_id` | string | `manual` or a driver id |
| `session_ref` | string | Pseudonymous sensor/session reference, may be empty |
| `quality_status` | enum | `VERIFIED` · `UNVERIFIED` · `UNCALIBRATED` (research CGM: placeholder scale, no finger-stick pairs yet) · `STALE` · `INVALID` (see ARCHITECTURE.md) |
| `trend` | enum | Empty unless a verified CGM driver supplied it |
| `note` | string | User note; formula-injection guarded (leading `= + - @` prefixed with `'`) |

Notes for analysis:

- Capillary (`CAPILLARY_BLOOD`) and interstitial (`INTERSTITIAL_FLUID`) values are different
  physiological quantities; interstitial glucose typically lags blood glucose by ~5–15 minutes.
  Do not pool them in one statistic.
- Missing data is simply missing rows; nothing is interpolated.

Any incompatible change (renamed/removed column, changed meaning) must bump `schema_version`.
Adding a column at the end is a compatible change but should still be documented here.
