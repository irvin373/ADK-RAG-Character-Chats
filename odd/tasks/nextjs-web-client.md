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
| T1 | S1 | inline | in_progress | - |
| T2 | S2 | inline | pending | - |
| T3 | S3 | inline | pending | - |
| T4 | S4 | inline | pending | - |
| T5 | S5 | inline | pending | - |

## Log
- L1 (2026-12-03): User requests verbatim:
  - "can you create a different client in nextjs"
  - "yes in web/ yes a copy of android"
  - "is possible only send api key to supabase to consume ?"
  - "continua"
  - "si"
