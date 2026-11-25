# Doctor viewer — future architecture (not part of 0.1)

Goal: let a clinician or the user look at exported data on a computer **without any server,
upload, CDN or internet access**.

## Shape

A single self-contained `viewer.html` (HTML + inline JS + inline CSS, no external requests),
opened from disk in any modern browser. Alternative: a small desktop app (e.g. Kotlin Compose
Desktop) reusing `core:model`, `core:charts` and a CSV reader — heavier, but shares code.

Recommended: the single HTML file, because it needs no install and is easy to audit.

## Input
- CSV schema v1 (docs/CSV_SCHEMA.md), opened via `<input type="file">`; parsed locally.
- Must accept both dialects (`,`/`.` and `;`/`,`) and the UTF-8 BOM.
- Rejects unknown `schema_version` with a clear message.

## Features
- Day/week/14-day charts with the same encoding as the app: finger-stick = markers,
  CGM = line split at gaps, gaps shaded, no interpolation.
- Source filters; capillary and interstitial data never pooled.
- Statistics only with a documented method shown next to the number:
  - Time-in-range per *CGM* series only, with configurable range (default display 3.9–10.0
    mmol/L as commonly used in consensus reports — labelled as a reference, not a target), the
    denominator = number of valid readings, and the % of expected readings present (coverage).
    Do not compute TIR when coverage is below a stated threshold (e.g. 70 %).
  - Finger-stick: count, mean, min/max per day — no TIR from sparse data.
- Print / "Save as PDF" through the browser's print dialog with a print stylesheet.

## Security
- Content-Security-Policy meta tag `default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'`
  (or hashes) so the page cannot make network requests.
- No `localStorage` of health data; everything lives in memory until the tab closes.
- Text from CSV is inserted with `textContent`, never `innerHTML`.

## Not in scope
- Any server, sync, account, or sharing link.
- Any network-based transfer from the phone. If ever added: explicit pairing, authenticated
  encryption, expiry/revocation, no unattended listener (see SECURITY_PRIVACY.md).
