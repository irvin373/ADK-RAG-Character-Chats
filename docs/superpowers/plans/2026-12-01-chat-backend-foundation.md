# Chat Backend Foundation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stand up the independent Supabase backend for the character chat: clean baseline schema, canon content, and the `chat`, `chat-image`, `delete-account` and `embed-canon` edge functions, verified by SQL self-checks and Deno/Node tests.

**Architecture:** A new repository (`<NEW_REPO>`, name from owner item O4) holds the Supabase project: ordered migrations written from scratch (ported from the reference repo with ReelLove coupling removed), SQL self-checks that roll themselves back, edge functions whose testable logic lives in small pure modules, and the canon ingestion scripts. Server logic is Deno; scripts are Node.

**Tech Stack:** Supabase (Postgres 15 + pgvector, Edge Functions on Deno), Gemini API (`gemini-embedding-001`, chat model alias), Node `--test` for scripts, `deno test` for functions, Supabase CLI.

**Spec:** `docs/superpowers/specs/2026-12-01-character-chat-android-migration-design.md` (this plan covers its delivery slices 1 and 2: sections 5.1-5.5, AC1-AC4, AC6). Remaining plans, written after this one lands: (2) Android client skeleton and chat screen, (3) Chats tab, (4) notes functions, cron and UI, (5) hardening and release.

**Reference repo** (read-only source for every "port from"): `/Users/kana/develop/reellove`, `main`. Paths prefixed `ref:` below are relative to it.

## Starting a new session

1. Create the empty repository `<NEW_REPO>` and start the session with it as the working directory.
2. Give the session read access to the reference repo `/Users/kana/develop/reellove` (add it as an additional directory). Nothing in it is modified.
3. Copy this plan and the spec into `<NEW_REPO>/docs/` (`cp` both files; paths above are the originals) and commit them in Task 1.
4. Execute with `superpowers:subagent-driven-development` or `superpowers:executing-plans`. Tasks 1-16 run locally; Task 17 needs the owner's authorization for remote operations.

## Global Constraints

- Embedding dimension 768; model `gemini-embedding-001`; vectors are normalised before storage.
- `CHAT_MODEL` stays an alias, as in `ref:supabase/functions/_shared/gemini.ts`.
- `chat_config` has exactly `max_turns_per_day` (default 100) and `max_input_chars` (default 2000). Day boundary is UTC.
- Daily cap counts turns with status `pending` or `completed` created since the start of the UTC day, excluding the current turn; a `pending` turn older than 5 minutes counts as failed.
- Error code at the cap: HTTP 429 `daily_chat_limit_reached`. No `insufficient_coins` anywhere.
- SSE events, names unchanged: `turn_started {turn_id}`, `segment_delta {text}`, `mood {mood}`, `turn_completed {message_id, segments}`, `turn_error {error, detail}`. No `charged`, `balance`, `free_turn`.
- `chat-images` bucket is private, no client insert policy; limits 6 MB and 4096 px; attachment path is `<user_id>/<session_id>/<file>`.
- Every privileged function: `revoke ... from public`, `from anon` **and** `from authenticated`; verified through `pg_proc.proacl` for both roles. Service-role-only edge functions call `requireServiceRole` as their first line.
- The schema must contain none of: `series`, `episodes`, `profiles`, `coin_transactions`, enum `coin_source`, `episode_unlocks`, `is_vip`, `max_unlocked_episode`, `max_unlocked_episode_for`, `is_admin`, `character_openings`, column `unlock_episode`.
- Canon is written only by the service role; no admin RLS write policies.
- Commit messages are Conventional Commits with no AI attribution trailer.
- Local development needs Docker running (`supabase start`); remote steps (Task 17) need explicit owner authorization for the project, operation and credentials.

## Review Focus

1. A turn request whose message is empty or whitespace and has no attachment must be rejected (`empty_message`); an attachment with no caption is valid; a message of exactly `max_input_chars` is valid and one character more is rejected. (Task 12)
2. An attachment path belonging to another user, another session, with extra segments or containing `..` must be refused with 403 `bad_attachment`. (Task 12)
3. `search_canon` with a null embedding and an empty or punctuation-only query returns zero rows and no error. (Task 6)
4. A mood tag outside the allowlist leaves the previous mood unchanged and never reaches the header. (Task 11)
5. Account deletion still deletes the user when listing or removing storage objects fails. (Task 15)

---

### Task 1: Repository scaffold and SQL check runner

**Files:**
- Create: `<NEW_REPO>/supabase/config.toml`, `.gitignore`, `README.md`, `deno.json`, `package.json`
- Create: `<NEW_REPO>/scripts/run-sql-checks.sh`
- Create: `<NEW_REPO>/supabase/tests/smoke-check.sql`

**Interfaces:**
- Produces: `scripts/run-sql-checks.sh` runs every `supabase/tests/*-check.sql` against the local database with `supabase db query --local -f <file>` and exits non-zero unless every printed line begins `PASS`. `package.json` scripts: `test:sql`, `test:deno` (`deno test supabase/functions`), `test:scripts` (`node --test scripts`).

- [ ] **Step 1:** `git init`, `supabase init`, add the three npm scripts, `.gitignore` for `.env*`, `supabase/.temp`, `node_modules`.
- [ ] **Step 2:** Write `smoke-check.sql` as one self-rolling-back `DO` block that raises a report containing `PASS: database reachable` (same shape as `ref:supabase/tests/chat-billing-check.sql`: `supabase db query` returns only the last statement, so the report is raised as the exception message).
- [ ] **Step 3:** Write `run-sql-checks.sh`; it fails with "no checks found" when the glob is empty and prints each file name before its result.
- [ ] **Step 4:** Run `supabase start && bash scripts/run-sql-checks.sh`. Expected: `PASS: database reachable`, exit 0.
- [ ] **Step 5:** Commit `chore: scaffold supabase project and sql check runner`.

### Task 2: Story and canon schema

**Files:**
- Test: `supabase/tests/schema-check.sql`
- Create: `supabase/migrations/20261201000100_canon_schema.sql`

**Interfaces:**
- Produces tables `stories(id bigint identity pk, slug text unique, title text)`, `story_versions` (FK `stories`), `source_documents`, `source_spans`, `characters` (`story_id`, `unique(story_id, slug)`, `active boolean`, `portrait_asset`), `character_profiles`, `canon_events`, `canon_facts`, `character_knowledge`, `canon_relationships`, `world_lore`, `dialogue_examples`, `rag_chunks`. Extension `vector`.

- [ ] **Step 1:** Write `schema-check.sql` assertions, each emitting a `PASS:` line: every table above exists; `rag_chunks.embedding` is `vector(768)`; `rag_chunks` has no `unlock_episode`; indexes exist (`hnsw` on embedding with `vector_cosine_ops`, `gin` on `search_tsv`, btree on `(version_id, chronology_order)`); RLS enabled on every `public` table; none of the forbidden objects from Global Constraints exists (query `pg_class`, `pg_proc`, `pg_type`/`pg_enum`, `pg_attribute`).
- [ ] **Step 2:** Run `bash scripts/run-sql-checks.sh`. Expected: FAIL (tables missing).
- [ ] **Step 3:** Write the migration by porting `ref:supabase/migrations/20261119015731_character_chat_canon.sql` and the character policy fix `20261119031621_fix_character_select_policies.sql`. Changes: replace every `series`/`series_id bigint` reference with `stories`/`story_id`; drop `rag_chunks.unlock_episode` and any episode column on `canon_facts`/`character_knowledge` used only for gating, and rebuild the prefilter index as `(version_id, chronology_order)`; add `characters.active boolean not null default false`; remove all `is_admin()` policies (public `select` stays on `characters`, `chat_scenarios`-adjacent public tables as in the source; canon tables have no client policy). Fix the stale comment so it names `gemini-embedding-001`.
- [ ] **Step 4:** Re-run the runner. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add story and canon schema`.

### Task 3: Chat tables and private image bucket

**Files:**
- Modify: `supabase/tests/schema-check.sql`
- Create: `supabase/migrations/20261201000200_chat_schema.sql`

**Interfaces:**
- Produces tables `chat_scenarios`, `chat_config` (singleton), `chat_sessions`, `chat_turns`, `chat_messages`, `user_memories`, `relationship_states`, `chat_moods`, `chat_image_reviews`, view `chat_session_view`, bucket `chat-images`.

- [ ] **Step 1:** Extend `schema-check.sql`: tables and view exist; `chat_config` columns are exactly `max_turns_per_day`, `max_input_chars` plus its key column, with defaults 100 and 2000; `chat_turns` has no `charged`/`free_turn` and its status check allows exactly `pending`, `completed`, `failed`; unique index on `chat_turns(session_id, client_turn_id)`; bucket `chat-images` is private with 6 MB limit and image MIME types; no `insert` policy on `storage.objects` for that bucket and an owner `select` policy; `user_memories` has an HNSW partial index `where deleted_at is null`.
- [ ] **Step 2:** Run the runner. Expected: new assertions FAIL.
- [ ] **Step 3:** Port from `ref:...20261119020252_character_chat_sessions.sql` (tables, policies, indexes; **not** its functions), `20261119024345_chat_character_mood.sql`, `20261120031500_chat_image_attachments.sql` (schema and bucket), `20261122022000_one_active_session.sql` (the one-active-session unique index). Skip `character_openings` and the coin enum migration. Own-row RLS exactly as the source.
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add chat tables and private image bucket`.

### Task 4: Turn lifecycle

**Files:**
- Test: `supabase/tests/turn-lifecycle-check.sql`
- Create: `supabase/migrations/20261201000300_turn_lifecycle.sql`

**Interfaces:**
- Produces `begin_chat_turn(p_session_id uuid, p_client_turn_id <same type as source>) returns table (turn_id uuid)`, `security definer`, uses `auth.uid()`; `fail_chat_turn(p_turn_id uuid, p_error_code text)` with the source's return type. Both executable by `authenticated` only.

- [ ] **Step 1:** Port the structure of `ref:supabase/tests/chat-billing-check.sql` and remove all coin assertions. Required `PASS` lines: first turn creates a `pending` row; replaying the same `client_turn_id` returns the same `turn_id` and creates no second row; `max_turns_per_day` set to 3 makes the 4th turn raise `daily_chat_limit_reached` and leave no row behind; `fail_chat_turn` moves `pending` to `failed`, and a second call changes nothing; a failed turn does not count (after failing one of three, a 4th turn is accepted); retrying a `failed` turn with the same id resets it to `pending` without a second slot; a `pending` turn older than 5 minutes (back-dated `created_at`) does not count; another user cannot begin a turn on this session (`session_not_found`); an unauthenticated call raises `not_authenticated`.
- [ ] **Step 2:** Run the runner. Expected: FAIL (functions missing).
- [ ] **Step 3:** Implement both functions following C12 of the spec; the cap counts per user over UTC day; port the locking and error strings from `ref:...20261119020252_character_chat_sessions.sql:251-344` minus all coin logic; `revoke all ... from public, anon` and `from authenticated` then `grant execute ... to authenticated`.
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add idempotent turn lifecycle with daily cap`.

### Task 5: Session and conversation functions

**Files:**
- Test: `supabase/tests/sessions-check.sql`
- Create: `supabase/migrations/20261201000400_sessions.sql`

**Interfaces:**
- Produces `start_chat_session`, `ensure_chat_session(user_id, character_id)` (service role only), `mark_session_read(p_session_id uuid)`, `recent_conversations()`, `delete_chat_session(p_session_id uuid)`, `forget_memory(p_memory_id uuid)`. Signatures and return types as in the reference migrations, with `series` -> `stories` in `recent_conversations`.

- [ ] **Step 1:** Build `sessions-check.sql` from `ref:supabase/tests/delete-chat-session-check.sql` (all its 9 assertions kept) plus: starting a second session for the same character resumes the active one (V-one-active-session); a session with no messages is absent from `recent_conversations`, and appears once a message exists (V6); `ensure_chat_session` is refused for `authenticated`; `forget_memory` soft-deletes only the caller's row.
- [ ] **Step 2:** Run the runner. Expected: FAIL.
- [ ] **Step 3:** Port the function bodies from `ref:...20261119020252_character_chat_sessions.sql`, `20261121040000_chats_tab_and_character_notes.sql` (only `recent_conversations`, `mark_session_read`), `20261122044500_delete_chat_session.sql`, `20261122022000_one_active_session.sql`. `delete_chat_session` deletes messages, turns and that session's `user_memories` and refuses another account's id by name.
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add session and conversation functions`.

### Task 6: Retrieval and generation log

**Files:**
- Test: `supabase/tests/retrieval-check.sql`
- Create: `supabase/migrations/20261201000500_retrieval.sql`

**Interfaces:**
- Produces `search_canon(p_query text, p_version_id uuid, p_character_id uuid default null, p_story_time integer default null, p_embedding vector(768) default null, p_limit integer default 8, p_record_types text[] default null) returns table (record_id text, record_type text, content text, source_event_id text, chronology_order integer, score real)`; `search_user_memories(p_user_id uuid, p_character_id uuid, p_embedding vector(768) default null, p_limit integer default 5)`; table `ai_generations` and `log_generation(...)` as in `ref:...20261121093000_generation_log.sql`. All three functions service-role only.

- [ ] **Step 1:** Write `retrieval-check.sql` seeding three approved `rag_chunks` (one with an embedding, two without) inside the rolled-back transaction. `PASS` lines: keyword-only search (null embedding) returns the matching chunk; vector search ranks the embedded chunk first; `p_record_types` filters; `p_story_time` excludes chunks whose `chronology_order` is later; an unapproved chunk is never returned; **null embedding with empty query returns zero rows and no error; a punctuation-only query (`'!!!'`) returns zero rows and no error**; `search_user_memories` excludes soft-deleted and expired rows and other users' rows; `anon` and `authenticated` are refused on all three functions.
- [ ] **Step 2:** Run the runner. Expected: FAIL.
- [ ] **Step 3:** Port from `ref:...20261119060033_search_canon_by_type.sql` (final `search_canon`) and `...020950_chat_canon_retrieval.sql` (`search_user_memories`), removing `p_max_episode` and `unlock_episode` from the filter and the result. Keep reciprocal-rank fusion (`1/(60+rank)`), candidate pool `greatest(p_limit*4, 40)`, `security definer`, pinned `search_path`.
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add canon retrieval without episode gating`.

### Task 7: Notes schema and functions

**Files:**
- Test: `supabase/tests/notes-check.sql` (ported), `supabase/tests/note-length-check.sql` (ported)
- Create: `supabase/migrations/20261201000600_notes.sql`

**Interfaces:**
- Produces tables `character_notes`, `user_notes`, `social_events` (`story_id`), `social_event_participants`; functions `live_character_notes()`, `my_note()`, `post_my_note(p_body text)`, `delete_my_note()` (authenticated), `mark_note_answered(p_note_id uuid)` and `character_social_context(p_character_id uuid)` (service role only). Also adds `note_quote` columns to `chat_messages` as in the source.

- [ ] **Step 1:** Copy `ref:supabase/tests/user-notes-check.sql` and `note-length-check.sql`; remove references to removed objects; add one `PASS` line: `live_character_notes()` returns a character's note only for a user who has any `chat_sessions` row with that character.
- [ ] **Step 2:** Run the runner. Expected: FAIL.
- [ ] **Step 3:** Port, in order, `ref:` migrations `20261121040000` (character_notes, live_character_notes), `20261121053000_cap_note_length`, `20261121070000_social_events` (`series_id` -> `story_id`), `20261121110000_note_reply_quote`, `20261121120000_note_tone`, `20261121160000_user_notes`, `20261122011500_note_quote_either_side`, `20261122034500_notes_only_from_people_you_talk_to`. Collapse each function to its **final** definition. Leave the cron migration for plan 4.
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add notes schema and functions`.

### Task 8: Message reports

**Files:**
- Test: `supabase/tests/reports-check.sql`
- Create: `supabase/migrations/20261201000700_message_reports.sql`

**Interfaces:**
- Produces `message_reports(id uuid pk, reporter_id uuid -> auth.users on delete cascade, message_id uuid, session_id uuid, reason text check (char_length between 1 and 500), created_at timestamptz)`.

- [ ] **Step 1:** Write `reports-check.sql`: a user can insert a report with `reporter_id = auth.uid()` for a message in their own session; cannot insert one for another user's session; cannot read another user's report; the reporter can read their own; an overlong reason is refused.
- [ ] **Step 2:** Run the runner. Expected: FAIL.
- [ ] **Step 3:** Create the table with RLS: insert policy requires `reporter_id = auth.uid()` and ownership of the session; select policy owner-only; no update or delete policy.
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `feat(db): add message reports`.

### Task 9: Privilege audit and escalation check

**Files:**
- Test: `supabase/tests/privileges-check.sql`, `supabase/tests/privilege-escalation-check.sql`
- Modify: migrations from Tasks 4-8 only if an assertion exposes a missing revoke

**Interfaces:**
- Consumes: every function created in Tasks 4-8.

- [ ] **Step 1:** `privileges-check.sql`: for every function in `public`, read `pg_proc.proacl` and assert `anon` has no `EXECUTE`, and `authenticated` has `EXECUTE` **only** on: `start_chat_session`, `mark_session_read`, `recent_conversations`, `delete_chat_session`, `forget_memory`, `begin_chat_turn`, `fail_chat_turn`, `live_character_notes`, `my_note`, `post_my_note`, `delete_my_note`. Service-role-only: `ensure_chat_session`, `search_canon`, `search_user_memories`, `character_social_context`, `log_generation`, `mark_note_answered`. Fail naming any function outside both lists.
- [ ] **Step 2:** `privilege-escalation-check.sql`, modelled on `ref:supabase/tests/privilege-escalation-check.sql`: as an ordinary authenticated user, attempt direct inserts into `chat_messages`, `chat_turns`, `user_memories`, `characters`, `rag_chunks`, `user_notes`, `chat_config` updates, and calls to each service-only function; every attempt must fail with `42501`, and each is paired with a control that succeeds as `postgres`. Anything raising another SQLSTATE (for example `22P02`, `42883`) is reported as a test defect, not a pass.
- [ ] **Step 3:** Run the runner. Fix any real gap by adding the missing `revoke` to the owning migration (not a new migration; this project has not shipped).
- [ ] **Step 4:** Re-run. Expected: all `PASS`.
- [ ] **Step 5:** Commit `test(db): audit function privileges and escalation paths`.

### Task 10: Canon content and publish scripts

**Files:**
- Create: `content/hired-by-the-heir/production-v1/**` (copy from the reference repo), `scripts/ingest-hbth.mjs`, `scripts/publish-canon.mjs`, `scripts/__tests__/ingest-hbth.test.mjs`, `scripts/__tests__/publish-canon.test.mjs`
- Create (generated): `supabase/seed/canon-hbth.sql`

**Interfaces:**
- Produces `ingest-hbth.mjs` exports `readParagraphs`, `classify`, `segment`, `verify`, `eventId`, `buildEvent` (unchanged). `publish-canon.mjs [--approve] [--out canon.sql]` emits idempotent upsert SQL.

- [ ] **Step 1:** Port `ref:__tests__/ingest-hbth-test.ts` to `node --test`: segmenting the sample yields 4 episodes and 14 scenes. Write `publish-canon.test.mjs` asserting the generated SQL: resolves the story with `insert into public.stories ... on conflict (slug) do update`; contains no `unlock_episode`; sets `embedding_model` to `gemini-embedding-001`; marks `active = true` for exactly `vikar` and `agon`; deletes the version's chunks before reinserting; contains no `series`.
- [ ] **Step 2:** Run `node --test scripts`. Expected: FAIL.
- [ ] **Step 3:** Copy the two scripts from `ref:scripts/`; change per the tests: story lookup/upsert on `stories` instead of the `series` title `ilike`, drop the `unlock_episode` column from the chunk insert, set the embedding model constant, set `characters.active`. Copy `ref:content/hired-by-the-heir/production-v1` untouched.
- [ ] **Step 4:** Run `node --test scripts`, then `node scripts/publish-canon.mjs --approve --out supabase/seed/canon-hbth.sql` and add it to `[db.seed] sql_paths` in `config.toml`. Run `supabase db reset` and the SQL runner. Expected: tests pass; `select count(*) from rag_chunks` is 88 with 0 embeddings.
- [ ] **Step 5:** Commit `feat(canon): port story content and publish scripts`.

### Task 11: Shared function modules and prompt

**Files:**
- Create: `supabase/functions/_shared/gemini.ts`, `require-service-role.ts`, `chat-prompt.ts`
- Test: `supabase/functions/_shared/chat-prompt_test.ts`

**Interfaces:**
- Produces `buildSystemPrompt(input: PromptInput): string` where `PromptInput` has **no** `maxEpisode` or `totalEpisodes`; `extractMood(text: string): { text: string; mood: string | null }`; `parseSegments(text: string): Segment[]`; `renderPostingStyle`, `TWEET_REGISTER`, `TYPED_NOT_SPOKEN`, `COMMON_EMOJI`; `embedOne(text, taskType?)`, `embedBatch`, `generateStream`, `lastFinishReason`, `CHAT_MODEL`, `EMBEDDING_MODEL`, `EMBEDDING_DIMENSION = 768`; `requireServiceRole(req: Request): Response | null`.

- [ ] **Step 1:** Port `ref:__tests__/chat-prompt-test.ts` to `deno test`. Drop its spoiler-cutoff cases. Required assertions: the prompt contains `TWEET_REGISTER` and the line starting `IGNORE THE STYLE OF THE MESSAGES ABOVE`; contains `The story is unfinished`; does **not** contain `must not reveal` or any `episode ${n}` ceiling sentence; `extractMood("hi [mood:happy]")` returns mood `happy` and cleaned text; **an unknown mood tag returns `mood: null`**; `parseSegments` splits action and dialogue lines as in `ref:__tests__/chat-segments-test.ts` (port those cases too).
- [ ] **Step 2:** Run `deno test supabase/functions/_shared`. Expected: FAIL.
- [ ] **Step 3:** Copy the three files from `ref:supabase/functions/_shared/`; in `chat-prompt.ts` remove the `storyTime` block lines that cite the episode ceiling, keep the two "not knowing" and "unfinished story" lines, and remove the two fields from `PromptInput`. `gemini.ts` and `require-service-role.ts` copy unchanged.
- [ ] **Step 4:** Run `deno test supabase/functions/_shared`. Expected: PASS.
- [ ] **Step 5:** Commit `feat(functions): port shared prompt and gemini modules`.

### Task 12: Chat request validation and SSE helpers

**Files:**
- Create: `supabase/functions/chat/validate.ts`, `supabase/functions/chat/sse.ts`
- Test: `supabase/functions/chat/validate_test.ts`

**Interfaces:**
- Produces `validateTurnRequest(body: unknown, ctx: { userId: string; maxInputChars: number }): { ok: true; value: TurnRequest } | { ok: false; status: number; error: string }` where `TurnRequest = { session_id: string; message: string; client_turn_id: string; opening: boolean; note_quote: string; attachment_path: string | null; attachment_width: number | null; attachment_height: number | null }`; `sse(event: string, data: unknown): string`.

- [ ] **Step 1:** Write tests. Errors: missing `session_id` or `client_turn_id` -> 400 `bad_request`; non-string `message` without `opening` -> 400 `bad_request`; empty/whitespace message with no attachment and not an opening -> 400 `empty_message`; message of length `maxInputChars` is ok, `maxInputChars + 1` -> 400 `message_too_long`; attachment-only (empty message) is ok; `note_quote` is trimmed and cut to 300 characters; attachment path `otherUser/<session>/a.jpg` -> 403 `bad_attachment`; `<userId>/otherSession/a.jpg` -> 403; `<userId>/<session>/../x.jpg` and a path with a fourth segment -> 403; `opening: true` with empty message is ok. `sse("mood", {mood:"x"})` equals `"event: mood\ndata: {\"mood\":\"x\"}\n\n"`.
- [ ] **Step 2:** Run `deno test supabase/functions/chat`. Expected: FAIL.
- [ ] **Step 3:** Implement both modules from the validation block in `ref:supabase/functions/chat/index.ts:82-118` plus the `..`/segment-count rule above.
- [ ] **Step 4:** Run the tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(functions): add chat request validation`.

### Task 13: `chat` edge function

**Files:**
- Create: `supabase/functions/chat/index.ts`
- Modify: `supabase/config.toml` (`[functions.chat] verify_jwt = true`)

**Interfaces:**
- Consumes: Task 12 `validateTurnRequest`, `sse`; Task 11 modules; RPCs from Tasks 4-6.
- Produces: POST `/functions/v1/chat` streaming the SSE contract in Global Constraints.

- [ ] **Step 1:** Port `ref:supabase/functions/chat/index.ts` using the two validation modules for request handling. Changes: no `max_unlocked_episode_for`, no `episodes` count, no billing fields; `begin_chat_turn` errors containing `daily_chat_limit` map to 429 `daily_chat_limit_reached`, any other to 429 `turn_failed`; `turn_started` carries only `{turn_id}`; `turn_completed` carries `{message_id, segments}`; `fail` calls `fail_chat_turn`. Read the character's `story_id` instead of `series_id`. Keep: history of 16, evidence 8, voice 5, memories 5, persisted user message before streaming, awaited `log_generation`, `empty_completion` treated as failure, mood validated by `extractMood` before the header.
- [ ] **Step 2:** Run `deno check supabase/functions/chat/index.ts` and `deno test supabase/functions`. Expected: no type errors, all tests PASS. (End-to-end verification is Task 17.)
- [ ] **Step 3:** Commit `feat(functions): add streaming chat turn`.

### Task 14: `chat-image` edge function

**Files:**
- Create: `supabase/functions/chat-image/validate.ts`, `index.ts`
- Test: `supabase/functions/chat-image/validate_test.ts`
- Modify: `supabase/config.toml`

**Interfaces:**
- Produces `validateImageUpload(body: unknown): { ok: true; value: { sessionId: string; mime: string; data: string; width: number; height: number } } | { ok: false; status: number; error: string }`.

- [ ] **Step 1:** Tests: missing fields -> 400 `bad_request`; `image/gif` -> 415 `unsupported_type`; width or height 0, negative or non-integer -> 400 `bad_dimensions`; 4097 on either edge -> 413 `image_too_large`; decoded size over 6 MB -> 413; a valid JPEG case passes.
- [ ] **Step 2:** Run `deno test supabase/functions/chat-image`. Expected: FAIL.
- [ ] **Step 3:** Port `ref:supabase/functions/chat-image/index.ts`; move validation into `validate.ts`; use `chat_sessions` ownership check, Gemini classification and `chat_image_reviews` unchanged; set `verify_jwt = true`.
- [ ] **Step 4:** Run tests and `deno check`. Expected: PASS.
- [ ] **Step 5:** Commit `feat(functions): add chat image upload with classification`.

### Task 15: `delete-account` edge function

**Files:**
- Create: `supabase/functions/delete-account/deleteAccount.ts`, `index.ts`
- Test: `supabase/functions/delete-account/deleteAccount_test.ts`
- Modify: `supabase/config.toml`

**Interfaces:**
- Produces `deleteAccount(deps: { listImagePaths(userId: string): Promise<string[]>; removeImages(paths: string[]): Promise<void>; deleteUser(userId: string): Promise<void>; log(message: string): void }, userId: string): Promise<void>`.

- [ ] **Step 1:** Tests with fake deps recording call order: images are removed before the user is deleted; with no images `removeImages` is not called; **if `listImagePaths` throws, or `removeImages` throws, the error is logged and `deleteUser` is still called**; if `deleteUser` throws the error propagates.
- [ ] **Step 2:** Run `deno test supabase/functions/delete-account`. Expected: FAIL.
- [ ] **Step 3:** Implement `deleteAccount`; `index.ts` reads the caller from the JWT, builds real deps (Storage API list/remove under `<userId>/`, `auth.admin.deleteUser`), `verify_jwt = true`. Reference: `ref:supabase/functions/delete-account/index.ts` (only its `chat-images` part is needed).
- [ ] **Step 4:** Run tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(functions): add account deletion`.

### Task 16: `embed-canon` edge function

**Files:**
- Create: `supabase/functions/embed-canon/embed.ts`, `index.ts`
- Test: `supabase/functions/embed-canon/embed_test.ts`
- Modify: `supabase/config.toml`

**Interfaces:**
- Produces `embedPending(deps: { fetchPending(limit: number): Promise<{ id: string; content: string }[]>; embed(texts: string[]): Promise<number[][]>; save(id: string, vector: number[]): Promise<void>; countRemaining(): Promise<number> }, opts: { maxRows: number; batchSize: number }): Promise<{ embedded: number; remaining: number; failures: string[] }>`.

- [ ] **Step 1:** Tests: embeds every pending row in batches of `batchSize`; a batch whose `embed` throws is skipped, recorded in `failures`, and later batches still run; a `save` failure is recorded and not counted as embedded; `remaining` comes from `countRemaining`; `fetchPending` is called with `maxRows`.
- [ ] **Step 2:** Run `deno test supabase/functions/embed-canon`. Expected: FAIL.
- [ ] **Step 3:** Implement `embedPending`; `index.ts` calls `requireServiceRole` first, wires real deps (`rag_chunks` where `embedding is null and approved_at is not null`, `embedBatch`, update with `embedding_model = EMBEDDING_MODEL`), `MAX_ROWS_PER_RUN = 500`, and keeps the `?probe=` self-test path of `ref:supabase/functions/embed-canon/index.ts`. `verify_jwt = true`.
- [ ] **Step 4:** Run tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(functions): add canon embedding job`.

### Task 17: Staging bootstrap and end-to-end verification

**Files:**
- Create: `README.md` runbook section "Bootstrap", `scripts/smoke-chat.sh`

**Interfaces:**
- Consumes: everything above. Needs owner items O1 (project ref), O2 (Gemini key), O3 (OAuth clients, not needed for this smoke test), O4 (repo name). **Every remote step below needs explicit owner authorization for the destination, operation and credential before it runs.**

- [ ] **Step 1:** Write the runbook: `supabase link --project-ref <staging>`, `supabase db push`, `supabase secrets set GEMINI_API_KEY=...`, `supabase functions deploy chat chat-image delete-account embed-canon`, apply `supabase/seed/canon-hbth.sql`, call `embed-canon` until `remaining` is 0. Vault secrets for the notes cron are **not** created here (plan 4).
- [ ] **Step 2:** Write `smoke-chat.sh` (inputs: project URL, anon key, a test user's JWT from env): posts a turn to `/functions/v1/chat` with `curl -N`, asserts the events arrive in order `turn_started`, one or more `segment_delta`, optionally `mood`, `turn_completed`; replays the same `client_turn_id` and asserts it creates no second assistant message; sets `chat_config.max_turns_per_day` to 2 through the service role, sends a third turn and asserts HTTP 429 with `daily_chat_limit_reached`, then restores 100.
- [ ] **Step 3 (needs authorization):** Run the runbook against staging, then `scripts/smoke-chat.sh`. Expected: events in order, replay creates no duplicate, third turn is 429.
- [ ] **Step 4 (needs authorization):** Verify AC3 on staging: `embed-canon?probe=...` returns hits with and without an embedding.
- [ ] **Step 5:** Commit `docs: add bootstrap runbook and chat smoke test`.

---

## Self-review notes

- Spec coverage: 5.1 -> Tasks 1, 17 (vault secrets deferred to plan 4, stated); 5.2 -> Tasks 2-9; 5.3 -> Tasks 13-16 (`post-notes`, `note-responses`, cron deferred to plan 4; `seed-openings` dropped); 5.4 -> Task 11; 5.5 -> Task 10; AC1-AC4 and AC6 covered by Tasks 2-17; AC5 (notes cron), AC7-AC13 belong to later plans.
- Type consistency: `validateTurnRequest`, `sse`, `deleteAccount`, `embedPending` signatures are defined once and referenced by name; `search_canon` signature matches its use in `chat/index.ts`.
