# License decision note

**Status: decided 2026-11-24 — GPL-3.0-or-later** (full text in `LICENSE`). Chosen so that
Libre protocol code from GPL-3.0 projects (xDrip+, Juggluco) can be reused with attribution in
the next milestone. Every distributed build must ship or offer the complete source.

## Facts that constrain the choice

1. **All code in 0.1 is original.** No source, binaries, keys, lookup tables or algorithms were
   copied from xDrip+, Juggluco, DiaBLE, LibreLink, Ottai apps or any other project. Dependencies
   are AndroidX / Kotlin / Compose / Room (Apache-2.0) and test-only JUnit (EPL-1.0) and Robolectric (MIT).
2. **Future protocol work may want to reuse community code.** The most relevant open projects
   (e.g. xDrip+, Juggluco) are, to our knowledge, distributed under GPL-family licenses. Their
   current license must be checked at the exact revision before any reuse; importing GPL code makes
   the combined app GPL.
3. Some community projects contain material whose provenance is unclear (e.g. vendor-derived
   tables or cryptographic constants). Such material must not be imported without a separate legal
   review regardless of the project's stated license.

## Options

| Option | Fits if | Consequence |
|---|---|---|
| **GPL-3.0-or-later** | You expect to reuse GPL community code later | Compatible with xDrip+/Juggluco-style reuse; all distributions must ship source |
| **Apache-2.0** | You want permissive reuse and will only write clean-room code | Cannot later import GPL code without relicensing the whole app to GPL |
| **Private / proprietary** | Personal use only | No redistribution; GPL code can still be studied but not shipped |

## Rationale (kept for the record)

If the next milestone may reuse community Libre code, choose **GPL-3.0-or-later now** so that no
relicensing is needed later. If all protocol work will be clean-room, Apache-2.0 is simpler.
Either way, record the provenance of every imported file (project, revision, path, license) in
`docs/PROTOCOL_RESEARCH.md` → "Provenance log".
