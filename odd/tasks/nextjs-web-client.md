# Feature: nextjs-web-client
Objective: build a standalone Next.js web client under `web/` with full feature parity to `android/` against the existing Supabase backend (zero backend edits).
Branch: `feat/nextjs-web-client`. Runners: `cd web && pnpm test`, `cd web && pnpm typecheck`, `cd web && pnpm build`, `npm run test:deno`, `npm run test:scripts`.

## Specs
- S1: Design spec (`docs/superpowers/specs/2026-12-03-nextjs-web-client-design.md`) and ODD task logbook.
- S2: `web/` Next.js 15 + React 19 + Tailwind 4 + TypeScript scaffold, `.gitignore` updates, `web/.env.example`, and Route Handler proxies (`chat` SSE stream, `chat-image`, `delete-account`, `note-responses`) + proxy tests.
- S3: Domain models (`web/src/domain/models.ts`) + pure logic modules and AC13 Vitest suites (`chat-segments`, `emoji-message`, `chat-rows`, `chat-turn-completed`, `note-reactions`, `conversation-time`, `recent-conversations-freshness`, `sse-parser`, `image-resize`, `theme`).
- S4: Supabase data layer (`supabase-client`, `auth-service`, `chat-service`, `notes-service`) + reactive client store (`chat-store.tsx`) honoring V1–V7, R4, R14, and `chat_session_view` + `last_read_at`.
- S5: Editorial warm-obsidian/warm-ivory UI (`SignInView`, `ChatsSidebar`, `NotesRow` + dialogs, `CharacterPickerDialog`, `ChatHeader`/`ChatThreadView`/`ChatComposer`/`ReportReplyDialog`, `AccountDialog`, `ModalDialog`), `README.md` Web setup guide, and full verification (`pnpm test`, `pnpm typecheck`, `pnpm build`, `npm run test:deno`, `npm run test:scripts`).

## Tasks
| ID | Spec | Owner / Route | Status | Commit |
|---|---|---|---|---|
| T1 | S1 | inline | done | 3027f04 |
| T2 | S2 | inline | in_progress (`.env.example` not created, see L4) | uncommitted |
| T3 | S3 | inline | done (see L3) | uncommitted |
| T4 | S4 | inline | done, not run against real Supabase | uncommitted |
| T5 | S5 | inline | in_progress (see L4) | uncommitted |

## Log
- L1 (2026-12-03): User requests verbatim:
  - "can you create a different client in nextjs"
  - "yes in web/ yes a copy of android"
  - "is possible only send api key to supabase to consume ?"
  - "continua"
  - "si"
- L2 (2026-12-04): User: "Full approved plan", then "Yes, install".
  - Done: `web/` config, dependencies (`pnpm install`; esbuild build script left unapproved), four proxy routes, models, `chat-segments`, `sse-parser`, `chat-turn-completed`. RED then GREEN: 20/20 Vitest, `tsc --noEmit` clean.
  - T2 pending: `web/.env.example`, app layout/page, `pnpm build`. `.gitignore` already lists `web/` outputs (uncommitted, pre-existing change).
  - T3 pending: `chat-rows`, `emoji-message`, `note-reactions`, `conversation-time`, `recent-conversations-freshness`, `image-resize`, `theme`.
  - Next: finish T3, then T4 (data layer, store) and T5 (UI).
- L3 (2026-12-04): User: "Continue". T3 done and T4 mostly done: all logic modules, `thread-store` (V1-V4 tested with a fake API), `chat-service`, `auth-service`, `notes-service`. RED then GREEN: 66/66 Vitest, `tsc --noEmit` clean. Not run against a real Supabase.
  - T4 pending: conversations/auth React hooks, demo sign-in.
  - T5 pending: UI, `layout`/`page`, `web/.env.example`, README, `pnpm build`.
  - `note-responses` body field `note_id` verified against `handler.ts`.
  - Check during T5: exact row shape of `my_note()` against SQL; `chat_messages` has no `note_quote` column, so a quote is kept only locally.
- L4 (2026-12-04): User: "Yes, build UI".
  - Done: chat store hooks, error messages (RED then GREEN), all views and dialogs, theme, `web/README.md`.
  - Verified: 69/69 Vitest, `tsc --noEmit`, `next build`, `test:deno` 87/87, `test:scripts` 19/19. Browser smoke with a dummy key: sign-in view renders in dark theme, no console errors.
  - Not verified: any signed-in view (list, thread, streaming, notes, upload, report, account), light theme, mobile width. UI has no automated tests.
  - Decisions: demo button only for a local Supabase URL; env variables documented in README (`.env.example` not created, `.env*` access is restricted); input limit fixed at 2000 instead of reading `chat_config`.
  - Next: manual end-to-end run with real anon key and `supabase functions serve`.
- L5 (2026-12-04): Manual run against local Supabase + `functions serve`. User: "yes, the character replied". Three `/api/chat` requests returned 200, no function errors logged. Notes, upload, report, delete, account and theme still unchecked.
