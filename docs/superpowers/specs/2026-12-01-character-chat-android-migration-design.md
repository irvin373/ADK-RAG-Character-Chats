# Character chat: standalone Android app and Supabase backend (design)

Status: draft for approval. Date: 2026-12-01.
Reference implementation: this repository (Expo + Supabase), `main` branch. Every "source" path below is relative to it.

## 1. Intent

Move **only the conversational chat with story characters** (including character notes) out of the reference app into a new, independent product:

- a **native Android app** (Kotlin, Jetpack Compose), and
- its **own Supabase project** (new database, storage, edge functions, secrets).

The characters, the retrieval-augmented prompt, the streaming chat turn and the notes feed must behave as they do today. Everything that exists only because chat lives inside a video app (series, episodes, unlocks, VIP, coins, video playback, catalogue) does not come along.

## 2. Goals, non-goals, anti-goals

Goals
- G1. Feature parity for: chatting with a character (text and one image per message), the Chats list, character notes, "Your note", note replies, deleting a conversation, deleting the account.
- G2. A backend with **no dependency** on the reference app tables, functions, secrets or cron jobs.
- G3. Behaviour that was learned the hard way (section 7) survives the port.

Non-goals
- N1. No iOS client, no Expo/React Native client, no web client.
- N2. No video, catalogue, episodes, coins, store, VIP, push notifications, comments.
- N3. No guest mode in v1 (see call C2).
- N4. No generalisation of the canon ingestion to arbitrary stories (see call C5).
- N5. No data migration from the existing reference-app project (users, conversations and memories start empty).
- N6. No offline mode or local database in v1.

Anti-goals (a failure even if it technically works)
- A1. A schema that still carries dead reference-app columns, foreign keys or enum values "for later".
- A2. A second source of truth for the voice/typing rules: `TWEET_REGISTER` and its companions stay a single shared definition.
- A3. Client-side secrets: the Gemini key and the service-role key never reach the app.

## 3. Decisions

Made by the product owner
- D1. Native Android, Kotlin.
- D2. Own Supabase project.
- D3. **No spoiler limit**: characters may use the whole canon. No per-user episode ceiling.
- D4. Character notes are in scope for v1.
- D5. Backend is built as a **clean baseline schema**, not a replay of existing migrations (approach 1 below).

My calls (proposals; not yet confirmed by the owner, change freely)
- C1. Coins are removed entirely. A **daily turn cap** and the idempotent turn id are kept.
- C2. Sign-in is required to chat. The guest opening pool (`character_openings`, `seed-openings`, `useGuestOpening`) is dropped.
- C3. Auth is Google sign-in only, via Android Credential Manager, exchanged with Supabase by ID token.
- C4. `series` is replaced by a minimal `stories` table; `series_id` columns become `story_id`.
- C5. The existing "Hired by the Heir" canon (characters Vikar and Agon) is ported as-is, with its ingestion scripts adapted, not rewritten.
- C6. Canon is written by the service role only. `is_admin()` and the admin RLS policies are dropped.
- C7. User avatar and display name come from the Google identity (`auth.users.raw_user_meta_data`); there is no `profiles` table.
- C8. The scenario-based chronology filter (`chat_scenarios.story_time_order` -> `search_canon.p_story_time`) stays. It is part of how a scenario is staged, not a user entitlement.
- C9. The SSE contract is kept, minus billing fields (section 5.3).

### 3.1 Calls added after builder review (mine, same status as C1-C9)

- C10. **Canon visibility.** Because of D3, every canon fact, event and character-knowledge row is available to every character in every conversation. There is no per-fact "hidden" flag. The only temporal control left is the scenario filter (C8). `canon_facts` and `character_knowledge` columns that exist only to gate by episode are dropped.
- C11. **Playable characters** are the rows with `characters.active = true` (the source picker query, `fetchChatCharacters`). The v1 seed activates only Vikar and Agon. Notes visibility keeps the source rule: a user sees a character's note only after opening a conversation with them. With a flat picker, discovery happens through the picker, so a new user sees only "Your note" until they start a chat. This is carried over deliberately, not an oversight.
- C12. **Turn state machine** (replaces the coin-based lifecycle):
  - `begin_chat_turn` inserts `pending`. A repeat call with the same `(session_id, client_turn_id)` returns the existing turn; if that turn is `failed`, it is reset to `pending` (the retry re-runs it) and does not count twice.
  - The daily cap counts turns with status `pending` or `completed` created since the start of the **UTC** day, excluding the current turn. A `pending` turn older than 5 minutes is treated as `failed` (not counted, and reset on retry), so a crashed turn cannot burn a slot indefinitely.
  - `fail_chat_turn` moves `pending` -> `failed` once; it is one-way and idempotent.
  - Reaching the cap deletes the new turn row and raises `daily_chat_limit_reached`.
- C13. **Account deletion and background work.** Cascades remove every row owned by the user. `note-responses` and `post-notes` treat a missing user as a no-op (log, do not throw). `social_events` and `character_notes` describe the characters' world and hold no user data. The web account-deletion page required by Play is a static page hosted by the owner, linked from the store listing.
- C14. **Environments.** Two Supabase projects, `staging` and `production`, each with its own Gemini key; local `supabase start` is used for SQL self-checks during development. Slices 1, 2 and 5 are verified against staging before production.
- C15. **Tests.** Server-side logic (`chat-prompt.ts`, `triage.ts`, `quality.ts`) is tested with Deno's test runner next to the code; client logic is tested with JUnit. No logic is duplicated across both.
- C16. **Moderation.** v1 includes a minimal in-app "Report this reply" action that stores the message id, session id and a reason in a `message_reports` table (owner-insert only, service-role read). No automated filtering beyond what the model provider applies. This is slice 6 work and adds one table and one small sheet to the baseline.
- C17. **Content rights.** This design assumes the owner may ship the "Hired by the Heir" canon in a standalone app. The schema supports more than one story (`stories`, `story_id`), but v1 ships one and the picker is a flat list.

### 3.2 Visual fidelity (decided by the owner)

- D6. The Compose client targets **the same behaviour, layout and palette** as the Expo app, built with Material 3 components. It is **not** pixel-identical: animations (entrance, swipe, theme crossfade, typing indicator) need to feel equivalent, not match frame by frame.

## 4. Approaches considered

1. **Clean baseline (chosen, D5).** One new baseline migration containing only chat, canon and notes objects; edge functions ported with gating and billing removed. Trade-off: `begin_chat_turn`, `search_canon`, `recent_conversations` and a few others must be rewritten by hand; mitigated by porting the existing SQL self-checks and failing the build when they do not pass.
2. Replay the existing migrations plus stub `series`/`episodes`/`profiles` tables. Faster to start, but keeps dormant billing and gating code and foreign keys to tables nobody owns. Rejected.
3. Replay, then drop the reference-app parts in a final migration. Ends up where (1) does with more steps and brittle foreign-key surgery. Rejected.

## 5. Backend specification

### 5.1 Project bootstrap
- B1. New Supabase project. Extensions: `vector`, `pg_cron`, `pg_net`.
- B2. Secrets: `GEMINI_API_KEY` as an edge-function secret. Vault entries `project_url` and `service_role_key` for the notes cron. These are created by a documented bootstrap step, **never committed in a migration**. (In the reference app they came from an unrelated push-notification migration; the new project must create them itself.)
- B3. The embedding dimension is 768 (`gemini-embedding-001` truncated, normalised) and is fixed for the life of the project.
- B4. Models: chat model is the alias used in `supabase/functions/_shared/gemini.ts` (`CHAT_MODEL`); keep it an alias, not a pinned version, for the reason documented there.

### 5.2 Schema (one baseline migration)

Keep (source: `supabase/migrations/202611*`, read for column-level detail)

| Group | Objects |
|---|---|
| Story | `stories` (new: `id`, `slug`, `title`), `story_versions` (FK `stories`) |
| Canon | `source_documents`, `source_spans`, `characters` (`story_id`, `unique(story_id, slug)`), `character_profiles`, `canon_events`, `canon_facts`, `character_knowledge`, `canon_relationships`, `world_lore`, `dialogue_examples`, `rag_chunks` |
| Chat | `chat_scenarios`, `chat_config`, `chat_sessions`, `chat_turns`, `chat_messages`, `user_memories`, `relationship_states`, `chat_moods`, `chat_image_reviews`, view `chat_session_view` |
| Notes | `character_notes`, `user_notes`, `social_events` (`story_id`), `social_event_participants` |
| Logging | `ai_generations` and `log_generation` |
| Moderation (C16) | `message_reports` (new) |
| Storage | private bucket `chat-images` with size and MIME limits, owner-read policy, **no client insert policy** |

Change
- Drop `rag_chunks.unlock_episode` and rework its prefilter index; keep `chronology_order`.
- `chat_config`: remove `coins_per_turn` and `free_turns_per_day`; keep `max_turns_per_day` (default 100) and `max_input_chars` (default 2000).
- `chat_turns`: remove `charged` and `free_turn`. Status values keep `pending`, `completed`, `failed`. A `failed` turn does **not** count toward the daily cap.
- `chat_sessions`/`characters` foreign keys point at `stories`, not `series`.

Remove (do not recreate)
- `character_openings`; `profiles` (including `coin_balance`); `coin_transactions`; the `coin_source` enum; `episode_unlocks`; `is_vip`; `max_unlocked_episode`; `max_unlocked_episode_for`; `is_admin`; the `delete_own_chat_images` trigger (already dropped upstream).

Functions to port (rewrite where noted)
- Chat: `start_chat_session`, `ensure_chat_session`, `begin_chat_turn` (**rewrite**: no coins; same idempotency on `(session_id, client_turn_id)`; daily cap; returns `turn_id`), `fail_chat_turn` (**rewrite**: marks `failed`, no credit), `forget_memory`, `mark_session_read`, `recent_conversations` (**adjust**: story title from `stories`), `delete_chat_session`.
- Notes: `live_character_notes`, `my_note`, `post_my_note`, `delete_my_note`, `mark_note_answered`.
- Retrieval: `search_canon` (**rewrite**: drop `p_max_episode`; keep `p_story_time`, `p_record_types`, reciprocal-rank fusion), `search_user_memories`, `character_social_context`.
- All privileged functions: explicit `revoke ... from public, anon` **and** `from authenticated` where the original did, then verify with `pg_proc.proacl` for both roles. (Lesson recorded in this repo's CLAUDE.md: Supabase default privileges grant new functions to both roles.)

RLS: public read where the source had it (characters, scenarios, moods, config, live notes); owner-only on sessions, messages, turns, memories, relationship states, `user_notes`. No admin write policies; canon is written through the service role.

### 5.3 Edge functions

All use the caller's JWT where the source did and the service-role client only for server-side reads and writes. Service-role-only functions must call `requireServiceRole` first (`verify_jwt` alone is not authorization: the anon key is a valid JWT).

| Function | Port | Required changes |
|---|---|---|
| `chat` | yes | Remove the `max_unlocked_episode_for` call and the `episodes` count. Remove `maxEpisode`/`totalEpisodes` from the prompt input. Map the errors `daily_chat_limit` -> 429 `daily_chat_limit_reached`; drop `insufficient_coins`. |
| `chat-image` | yes | None beyond the table rename. Keep classify-then-store and the 6 MB / 4096 px limits. |
| `note-responses` | yes (with `triage.ts`) | Remove the episode ceiling; pass `p_story_time: null` as today. |
| `post-notes` (with `quality.ts`, `world.ts`) | yes | `series_id` -> `story_id`. Cron stays: `0 12,14,16,18,20,22,0,2,4 * * *` UTC via `net.http_post` and the vault secrets. |
| `embed-canon` | yes | Service-role only. Fills `rag_chunks.embedding` where null. |
| `delete-account` | **new port** | Deletes the caller's `chat-images` objects through the Storage API first, then the user (cascades do the rest). A storage failure is logged and must not block deletion. Required for Google Play account-deletion policy. |
| `seed-openings` | **drop** | Guest-only. |
| `run-evals` | optional, slice 6 | Golden-canon evaluation; port only if the team wants it. |

SSE contract of `chat` (event names unchanged so client parsing logic carries over):
- `turn_started {turn_id}`; `segment_delta {text}`; `mood {mood}`; `turn_completed {message_id, segments}`; `turn_error {error, detail}`.
- Removed fields: `charged`, `balance`, `free_turn`.

### 5.4 Prompt module (`_shared/chat-prompt.ts`)
- P1. Port wholesale. Remove the story-time ceiling lines that cite `maxEpisode`; **keep** "the story is unfinished, do not invent how it ends" and the "not knowing is a place to play from" wording.
- P2. `TWEET_REGISTER`, `TYPED_NOT_SPOKEN`, `COMMON_EMOJI`, the "ignore the style of earlier messages" instruction and the mood allowlist (`extractMood`, `parseSegments`) are carried over unchanged.
- P3. `__tests__/chat-prompt-test.ts` is ported; its spoiler-cutoff cases are replaced by tests asserting the prompt contains no episode ceiling.

### 5.5 Canon content
- K1. Port `content/hired-by-the-heir/**`, `scripts/ingest-hbth.mjs`, `scripts/publish-canon.mjs`; the generated `canon-hbth.sql` is regenerated, not copied.
- K2. `publish-canon.mjs`: resolve the story via `stories` (not a title `ilike` on `series`), stop emitting `unlock_episode`, and emit `embedding_model` consistent with `gemini-embedding-001` (the source still says `text-embedding-004`, a stale value).
- K3. Runbook order after a (re)publish: apply canon SQL -> run `embed-canon` until `remaining = 0`. Republishing deletes the version's chunks, so embeddings must be regenerated.
- K4. Known note for the builder: the HNSW indexes are not used by the current query shapes (verified with `EXPLAIN`); at 88 chunks this is fine. Do not "fix" it in v1.

## 6. Android client specification

Stack (calls; the builder may substitute equivalents with a reason)
- Kotlin, Jetpack Compose + Material 3 with a custom theme, Navigation Compose, MVVM with `StateFlow`, Hilt (or Koin), Coroutines.
- `supabase-kt` for Auth, PostgREST and Storage; Google sign-in via Credential Manager, exchanged by ID token.
- **Streaming**: call `/functions/v1/chat` directly with OkHttp or Ktor and parse SSE manually. Do not use a client's `functions.invoke`, which buffers the whole response (same reason the Expo app uses `expo/fetch`).
- Coil for images; the system Photo Picker for attachments. Downscale to a 1280 px long edge as JPEG before upload (see `src/data/chat-images.ts` for the exact quality).
- minSdk 26. Dark and light chat themes with a crossfade, from `src/constants/chat-theme.ts`.

Screens and components (sources in `src/app/chat`, `src/app/(tabs)/chats.tsx`, `src/components/<app>/chat/*`)
- Sign-in screen; Chats tab (notes row, conversation list with swipe-to-delete, unread state, empty state); Chat screen (bubbles, narration lines, emoji-only bubble, image bubble, typing indicator, day stamp, seen mark, composer with attachment, theme toggle); note bubble/sheet, "Your note" composer and sheet, note-reply quote.
- A character picker is required because the app no longer has a series page to start a chat from: a simple list of playable characters (`useChatCharacters` equivalent) that opens a chat.
- Account screen with sign-out and delete-account.

Data layer (sources: `src/data/chat.ts`, `chats-home.ts`, `my-note.ts`, `chat-images.ts`; pure logic in `src/lib/chat-rows.ts`, `chat-segments.ts`, `emoji-message.ts`, `note-reactions.ts`)
- Pure parsing and row-building logic is ported to plain Kotlin with the same unit tests (section 8).
- The message cache is a repository holding `StateFlow<List<ChatMessage>>` per session, with optimistic entries (section 7).

Haptics: port the tick-per-word behaviour of `chatHaptics` to Android `HapticFeedback`/`Vibrator`; the builder tunes intensity on a device. The values in `src/lib/haptics.ts` are not authoritative (they were retuned several times).

## 7. Behaviours that must survive the port

These come from bugs already paid for in the source repository (see its `CLAUDE.md`).

- V1. **Turn idempotency**: one client turn id per attempt, reused on retry, so a retry never creates a second turn or a second daily-cap hit. A failed generation marks the turn `failed` and it does not count toward the cap.
- V2. **Optimistic message identity**: a message has a stable `key` separate from its server `id`. The optimistic entry and the confirmed entry share the key; UI lists must key on it, or the row is removed and re-added (entrance animation fires twice). A pending message cannot be acted on (the server id does not exist yet).
- V3. **Thread readiness**: the screen must not send an opening or a note reply until the thread has been fetched **and** no fetch is in flight. Sending earlier puts the optimistic bubble into a cache the first fetch then replaces, and the user's own message reappears late. Android equivalent: gate on "loaded and not refreshing".
- V4. **Thread freshness**: a thread is refetched when opened; a character reply written server-side (a note answer) must appear without restarting the app. Background refetch must not run mid-turn.
- V5. **Turn completion merge**: when `turn_completed` arrives, re-add the user's message if a refetch dropped it, then add the assistant message (`withCompletedTurn`).
- V6. **Chats list**: a conversation with no messages is not listed (`recent_conversations`); a completed turn must invalidate the list, which is the only thing that makes a new conversation appear.
- V7. **Deleting a conversation is a real delete**: messages, turns and that session's `user_memories`; it refuses another account's id by name.
- V8. **Voice**: one shared typing register for chat, notes and note replies; absolute casing rule (lines start lowercase, no terminal full stop); the instruction to ignore the style of earlier messages; the turn instruction for openings asks for a message, not a scene.
- V9. **Notes**: one live note per person (100 chars, expires after 24 h), posting replaces it; a character's note is shown only to someone who has opened a conversation with that character; `post-notes` treats a run as an opportunity, not an instruction (dwell, quiet stretch, 55 % roll, one unrelated post per run, cast shuffled); one answer round per note, claimed before any model call.
- V10. **Private images**: `chat-images` is private; the client has no insert path; the edge function validates that the attachment path is `<user_id>/<session_id>/<file>` for the caller and session.
- V11. **Server-owned truth**: persona, scenario, price (none now) and limits are read server-side; the client sends only session id, message, turn id, optional attachment and note quote.
- V12. **No self-granted privilege**: no table the client can write gives it anything but its own rows; verify by attempting the escalations as an ordinary authenticated user.
- V13. **Keyboard**: the composer must sit above the keyboard (use `imePadding`/`WindowInsets.ime`); verify on a real device, not only on an emulator with a hardware keyboard.

## 8. Acceptance criteria

Backend
- AC1. A fresh Supabase project plus the baseline migration, bootstrap step and canon publish produces a working chat for a signed-in Google user with no reference-app object present (no `series`, `episodes`, `profiles`, `coin_transactions` in the schema).
- AC2. Ported self-checks pass (each line `PASS`): turn lifecycle and idempotency (adapted from `chat-billing-check.sql`: cap and refund behaviour, no coins), `delete-chat-session-check.sql`, `user-notes-check.sql`, `note-length-check.sql`, plus a new privilege-escalation check for V12 and a `proacl` check for both `anon` and `authenticated`.
- AC3. `search_canon` returns facts and dialogue for a question with and without an embedding (keyword fallback), and no function takes an episode ceiling.
- AC4. The daily cap (C12): turn `max_turns_per_day + 1` returns 429 `daily_chat_limit_reached`; a failed turn does not consume one; a `pending` turn older than 5 minutes does not consume one; retrying a failed turn with the same id re-runs it without a second slot; the day boundary is UTC.
- AC5. `post-notes` runs from cron and posts at most one unrelated note per run; `note-responses` answers a note at most once.
- AC6. `delete-account` removes the user, their rows (by cascade) and their `chat-images` objects.

Client
- AC7. Sign in with Google, open a character, send a text message and see a streamed reply, with the mood and segments rendered as in the Expo app.
- AC8. Send an image with and without a caption; an unsafe or oversized image is rejected with a visible error.
- AC9. Kill the network mid-stream: the user sees a retry, and retrying does not duplicate the message nor burn a cap slot.
- AC10. Reopen a conversation after a note answer was written server-side: the reply is there without restarting.
- AC11. Notes: post "Your note", see it replace the previous one, reply to a character note and land in the thread with the quoted note.
- AC12. Swipe-delete a conversation, confirm, and the list updates; sign out and delete the account from the Account screen.
- AC12b. Reporting a reply stores one `message_reports` row owned by the reporter and is not readable by other users.

Tests
- AC13. The pure-logic suites are ported to JUnit and pass: `chat-segments`, `chat-rows`/note-reply, `emoji-message`, `chat-turn-completed` (V5), `note-reactions`, `conversation-time`, `recent-conversations-freshness` (V6), the prompt builder, and the note helpers (`note-pacing`, `note-quality`, `note-triage`, Deno or Kotlin as appropriate).

## 9. Delivery order

1. Backend foundation: project bootstrap, baseline migration, SQL self-checks, canon publish and embeddings. Exit: AC1-AC3.
2. Chat functions: `chat`, `chat-image`, `delete-account`. Exit: AC4, AC6 and a `curl`-level streamed turn.
3. Android skeleton: auth, character list, chat screen with streaming and optimistic messages. Exit: AC7, AC9, AC10.
4. Chats tab: conversation list, unread, delete, themes, images. Exit: AC8, AC12 (without account deletion).
5. Notes: `post-notes` and cron, `note-responses`, the notes UI. Exit: AC5, AC11.
6. Hardening and release: account deletion UI, haptics tuning, evals (optional), Google Play requirements. Exit: AC12 fully, AC13.

Each slice is its own reviewable change. A slice that touches grants, RLS, auth or the cron secret (slices 1, 2, 5) is high risk and gets an independent verification.

## 10. Non-code requirements

- R1. Privacy policy and terms for AI chat: adapt `docs/legal/drafts/privacy-policy-ai-chat.md` and `terms-ai-chat.md`, and the PDFs beside them, to the new app. Both must be reachable before publishing.
- R2. Google Play: Data safety form (chat content, images, account id), in-app and web account-deletion path, and an AI-generated-content disclosure.
- R3. Play's AI-generated content policy expects in-app reporting of AI output; C16 is the minimal answer. A richer moderation system is out of scope.

## 11. Left to the builder / needs from the owner

Needs from the owner before slice 1
- O1. New Supabase project reference and confirmation that its region is acceptable.
- O2. A Gemini API key owned by the new project (separate quota and billing from the reference app).
- O3. Google Cloud OAuth clients (Web client for Supabase, Android client with the app's SHA-1).
- O4. Application id / package name and app name.

Left to the builder
- Dependency injection choice, module layout, exact Compose component structure, animation details, and the image JPEG quality (read from the source).
- Whether `run-evals` is ported.

## 12. Source map

| Concern | Source in this repo |
|---|---|
| Turn pipeline | `supabase/functions/chat/index.ts` |
| Prompt and voice | `supabase/functions/_shared/chat-prompt.ts`, `gemini.ts`, `require-service-role.ts` |
| Notes | `supabase/functions/note-responses/*`, `post-notes/*` |
| Schema | `supabase/migrations/20261119015731` ... `20261122060000` (chat-related only) |
| Retrieval | `20261119020950_chat_canon_retrieval.sql`, `20261119060033_search_canon_by_type.sql` |
| Billing logic being removed | `20261119020252_character_chat_sessions.sql` (`begin_chat_turn`, `fail_chat_turn`) |
| SQL checks | `supabase/tests/chat-billing-check.sql`, `delete-chat-session-check.sql`, `user-notes-check.sql`, `note-length-check.sql` |
| Client data | `src/data/chat.ts`, `chats-home.ts`, `my-note.ts`, `chat-images.ts` |
| Client logic | `src/lib/chat-rows.ts`, `chat-segments.ts`, `emoji-message.ts`, `note-reactions.ts` |
| Client UI | `src/app/chat/[characterId].tsx`, `src/app/(tabs)/chats.tsx`, `src/components/<app>/chat/*`, `src/constants/chat-theme.ts` |
| Canon | `content/hired-by-the-heir/**`, `scripts/ingest-hbth.mjs`, `scripts/publish-canon.mjs` |
