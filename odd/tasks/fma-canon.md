# Feature: fma-canon
Objective: replace the previous demo story with a small Fullmetal Alchemist canon (Edward, Alphonse) and update references.
Branch: `feat/nextjs-web-client` (uncommitted). Runners: `npm run test:scripts`, `npm run test:deno`, `cd adk-lab && node --test`, `cd android && ./gradlew testDebugUnitTest`.

## Specs
- S1: Alphonse profile with the same shape as `edward.json`.
- S2: Small early-story canon (events, facts, manifest) under `content/fullmetal-alchemist/`, summaries and dialogue written in our own words.
- S3: `publish-canon.mjs` and the SQL seed publish that canon with Edward and Alphonse playable.
- S4: Update references in tests, Android previews, `adk-lab` and docs.

## Tasks
| ID | Spec | Route | Status |
|---|---|---|---|
| T1 | S1, S2 | inline | done, uncommitted |
| T2 | S3 | inline | done, uncommitted |
| T3 | S4 | inline | done, uncommitted |

## Log
- L1 (2026-12-05): "I update the characters to other characterts for full metal alchemist can you update the refences", then "Yes, write them".
- Engram mirror pending.
- L2 (2026-12-05): Done. `test:scripts` 13/13, `test:deno` 87/87, `adk-lab` 13/13, Android `testDebugUnitTest` exit 0. New seed `supabase/seed/canon-fma.sql` not applied to a database, so `test:sql` and live retrieval are unverified.
  - `ingest-hbth.mjs` still parses the old DOCX outline; its tests that checked old content were removed.
  - `docs/` design specs keep the old story names as history.
- L3 (2026-12-05): User: "Yes, reset it". `supabase db reset --local` loaded `canon-fma.sql`; `test:sql` exit 0, 323 PASS lines, no FAIL. Embeddings and live chat with the new characters not run.
