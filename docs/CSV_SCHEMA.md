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
| `quality_status` | enum | `VERIFIED` · `UNVERIFIED` · `UNCALIBRATED` (research CGM: placeholder scale, no finger-stick pairs yet) · `FACTORY` (research CGM: Abbott factory calibration via the `libre2-abbott` bridge) · `STALE` · `INVALID` (see ARCHITECTURE.md) |
| `trend` | enum | Empty unless a verified CGM driver supplied it |
| `note` | string | User note; formula-injection guarded (leading `= + - @` prefixed with `'`) |

Notes for analysis:

- Capillary (`CAPILLARY_BLOOD`) and interstitial (`INTERSTITIAL_FLUID`) values are different
  physiological quantities; interstitial glucose typically lags blood glucose by ~5–15 minutes.
  Do not pool them in one statistic.
- Missing data is simply missing rows; nothing is interpolated.

Any incompatible change (renamed/removed column, changed meaning) must bump `schema_version`.
Adding a column at the end is a compatible change but should still be documented here.

---

# Records CSV — version 1

Injections, meals and workouts in ONE file, one row per record, sorted by `at_utc`.
Produced by `core/export/RecordsCsvExporter` (Settings → Phone → «Экспортировать уколы,
еду и тренировки…»). Same encoding, line endings, quoting and dialects as the measurements
CSV above. Together the two files are everything the basal / ISF / carb-ratio analysis
reads.

A row fills only the columns of its `record_type`; the others are empty.

| Column | Type | Description |
|---|---|---|
| `schema_version` | int | `1` |
| `record_type` | enum | `insulin` · `meal` · `workout` |
| `id` | UUID | Stable record id |
| `at_utc` | ISO 8601 instant | Injected / eaten / workout start |
| `at_local` | ISO 8601 with offset | The same moment in the device's zone at export time |
| `insulin_id` | string | Catalog id (`aspart`, `fiasp`, `lantus`, `tresiba`, …; see `InsulinCatalog`) |
| `insulin_kind` | enum | `RAPID` · `SHORT` · `INTERMEDIATE` · `LONG` |
| `insulin_role` | enum | `bolus` (rapid/short) · `basal` (intermediate/long) |
| `units` | decimal | Units injected |
| `carbs_g` | decimal | Labelled carbs, g |
| `carb_kind` | enum | `fast` · `medium` · `slow` |
| `protein_g` | decimal | Protein, g (0 when not entered) |
| `fat_g` | decimal | Fat, g (0 when not entered) |
| `food_name` | string | Dish name, may be empty; matches a «Моя еда» dish by name. Formula-injection guarded |
| `workout_type` | enum | `CARDIO` · `LIFTING` |
| `duration_min` | int | Workout duration, minutes |

# Forecast log CSV — version 1

What the app forecast and advised, next to what happened. Produced by
`core/export/ForecastLogCsvExporter` as the third file of Settings → Phone → «Поделиться
всем». Same encoding, line endings, quoting and dialects as above. The log itself lives in
app-private storage (`AdviceLogStore`, kept 90 days).

Two sources are logged: `dashboard` — the Home forecast and advice, at most every 15 min,
only from a CGM value at most 15 min old; `meal_plan` — a started meal plan with its shots,
wait and the forecast WITH the plan (so the post-meal forecast is checked too).

One row per forecast point (horizons 30, 60, 90, 120, 180, 240 min where the forecast reaches).

| Column | Type | Description |
|---|---|---|
| `schema_version` | int | `1` |
| `logged_at_utc` | ISO 8601 instant | When the forecast was made |
| `logged_at_local` | ISO 8601 with offset | The same moment, local |
| `source` | enum | `dashboard` · `meal_plan` |
| `glucose_mmol_l` | decimal | Glucose the forecast started from (meter-recalibrated CGM) |
| `advice` | string | The advice as shown (dashboard) or the plan's title. Formula-injection guarded |
| `advised_units` | decimal | The plan's total, U (empty for the dashboard) |
| `shots` | string | Pen shots, `+<min>min:<units>U` space-separated, minutes from `logged_at` |
| `meal_offset_min` | int | The meal, minutes from `logged_at` |
| `carbs_g` | decimal | The planned meal's carbs, g |
| `horizon_min` | int | Minutes ahead |
| `target_at_local` | ISO 8601 with offset | `logged_at` + `horizon_min` |
| `forecast_mmol_l` | decimal | The forecast for that moment |
| `actual_mmol_l` | decimal | Meter-recalibrated CGM then; empty = not yet / no CGM |
| `error_mmol_l` | decimal | actual − forecast: > 0 = reality higher than forecast (too little insulin advised) |

Local times carry milliseconds as exactly three digits when they are not zero (since
2026-12-02; before that trailing zeros were dropped, e.g. `.56`).
