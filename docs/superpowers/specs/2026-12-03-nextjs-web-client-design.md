# Character chat: standalone Next.js web client (`web/`)

Status: approved. Date: 2026-12-03.
Target backend: existing Supabase project (`supabase/migrations/20261201000100` .. `20261203000100`, Edge Functions `chat`, `chat-image`, `delete-account`, `note-responses`), with zero backend modifications.
Sibling client: `android/` (`com.meetup.ragclient`, non-commercial meetup app).

## 1. Intent

Build a feature-parity standalone **Next.js (App Router, TypeScript, Tailwind CSS) web client** under `web/` in this repository, consuming the exact same Supabase database, RPCs, Storage bucket, and Edge Functions as the Android client while keeping backend code untouched.

## 2. Goals, non-goals, anti-goals

Goals
- G1. Feature parity with `android/` for: Sign-In, Chats list (unread badges, swipe/action delete with confirmation), character picker (active characters + optional scenarios), streaming RAG chat (dialogue segments, narration lines, emoji-only bubbles, signed image attachments, mood indicator, typing indicator, day stamps, seen mark, idempotent turn retries, reply reporting), character & user notes ("Your note", 100-char limit, 24h TTL, quick-reply quote), light/dark theme toggle (system, light, dark), and Account screen (profile, sign-out, account deletion).
- G2. Zero backend modifications: no new migrations, no CORS changes to existing Edge Functions, and no service-role keys exposed to client or server bundle.
- G3. Works immediately with only `NEXT_PUBLIC_SUPABASE_URL` and `NEXT_PUBLIC_SUPABASE_ANON_KEY`.

Non-goals
- N1. No offline database / IndexedDB sync in v1.
- N2. No video, coins, VIP, billing, or episode gating.
- N3. No automated CI/CD or production hosting scripts.

Anti-goals
- A1. No dead reference-app fields (`series`, `episodes`, `profiles`, `coins`, `charged`, `free_turn`, `balance`).
- A2. No `service_role` key or Gemini API key anywhere in `web/` (`SUPABASE_SERVICE_ROLE_KEY` and `GEMINI_API_KEY` stay exclusively inside Supabase).
- A3. No buffered responses for `/api/chat`: SSE must stream incrementally via `ReadableStream`.

## 3. Architecture Decisions

- **Option A — Next.js Route Handler Proxy (chosen)**:
  - The existing Edge Functions (`chat`, `chat-image`, `delete-account`, `note-responses`) reject `OPTIONS` preflight with `405` and omit CORS headers because they target native clients.
  - `web/src/app/api/chat/route.ts`, `chat-image/route.ts`, `delete-account/route.ts`, and `note-responses/route.ts` forward incoming `Authorization: Bearer <user-jwt>` headers plus `apikey` (`NEXT_PUBLIC_SUPABASE_ANON_KEY`) to `${SUPABASE_URL}/functions/v1/*`.
  - `/api/chat` runs on Node runtime (`dynamic = 'force-dynamic'`) and passes through `upstream.body` directly as `text/event-stream; charset=utf-8` with `Cache-Control: no-cache, no-transform` and `X-Accel-Buffering: no`.
  - Browser code talks directly to Supabase Auth, PostgREST RPCs/tables, and Storage signed URLs via `@supabase/supabase-js`.
- **Auth (works with URL + anon key alone)**:
  - 1-click **"Enter Meetup Demo"** button using local/meetup demo credentials (`signInWithPassword`, auto-creating via `signUp` when unconfirmed email signups are enabled as in `supabase/config.toml`).
  - Standard **Email / Password** Sign-In and Sign-Up form with browser autofill & accessible post-interaction validation.
  - Optional **Google OAuth** button gated by `NEXT_PUBLIC_ENABLE_GOOGLE_AUTH=true`.
- **Modern Web Standards**:
  - Native `<dialog>` via `showModal()` with `closedby="any"` + Safari click-outside fallback, `overscroll-behavior: contain`, and `dialog::backdrop { overflow: hidden; overscroll-behavior: contain; }` (never locking `<html>`/`<body>` overflow).
  - Theme system matching `ChatColors.kt` dark (warm obsidian) and light (warm ivory) palettes using `<meta name="color-scheme" content="light dark" />`, inline FOUC-prevention script, `:root:has(> head > meta[name="color-scheme"])`, `light-dark()` with `@media (prefers-color-scheme: dark)` fallback, cross-tab `storage` sync, and a 2-state header toggle (removing override when reverting to OS preference) plus a 3-state selector (`System`, `Light`, `Dark`) in Account settings.

## 4. Backend Contracts & Surviving Invariants

- **RPCs & Views**:
  - `start_chat_session(p_character_id, p_scenario_id)`
  - `mark_session_read(p_session_id)`
  - `recent_conversations()`
  - `delete_chat_session(p_session_id)`
  - `live_character_notes()`, `my_note()`, `post_my_note(p_body)`, `delete_my_note()`
  - `chat_session_view` (10 columns; `created_at`, `last_read_at`, `title` omitted) paired with `chat_sessions.select('last_read_at')` so `SeenMark` survives refreshes.
  - `message_reports`: INSERT-only (`{ reporter_id, session_id, message_id, reason }`) without `.select()` (`Prefer: return=minimal`).
  - `chat-image`: resize in browser `<canvas>` to <= 1280 px long edge JPEG (quality `0.82`, <= 6 MB, <= 4096 px), send raw base64 with zero newlines/prefix (`R14`).
- **Invariants V1–V12 & AC13**:
  - V1/AC9: stable `client_turn_id` reused on `retryTurn`.
  - V2: immutable client `ChatMessage.key` separate from `serverId`; `isPending` blocks reply reporting.
  - V3: auto-open / note-reply sends wait for `isLoaded && !isRefreshing` (`canAutoSend`).
  - V4: refresh on open and visibility resume, skipped unconditionally while `isStreaming === true`; `reconcileThreadMessages` deduplicates by `turnId` or matching user payload within 30s while keeping `local.key`.
  - V5: `withCompletedTurn` merges confirmed turns cleanly.
  - V6: `recent_conversations` omits empty threads and refreshes when marked dirty after `turn_completed`.
  - V7: `delete_chat_session` permanently deletes messages, turns, and session memories after confirmation dialog.
  - AC13: Vitest suites in `web/src/lib/__tests__/` cover `chat-segments`, `emoji-message`, `chat-rows`, `chat-turn-completed`, `note-reactions`, `conversation-time`, `recent-conversations-freshness`, `sse-parser`, `theme`, and `proxy`.

## 5. Verification Plan

- `cd web && pnpm test` (Vitest unit & proxy tests)
- `cd web && pnpm typecheck` (`tsc --noEmit`)
- `cd web && pnpm build` (`next build`)
- `npm run test:deno` and `npm run test:scripts` (ensure zero backend regressions)
