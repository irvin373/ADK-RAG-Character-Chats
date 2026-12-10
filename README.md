# ADK-RAG-Character-Chats

Standalone Supabase backend (migrations, SQL self-checks, Deno edge functions) for a character-chat app.

## Tests

Requires Docker, the Supabase CLI, Deno and Node. Start the local stack once with `supabase start`.

- `npm run test:sql` runs every `supabase/tests/*-check.sql` against the local database; every report line must start with `PASS`.
- `npm run test:deno` runs `deno test supabase/functions`.
- `npm run test:scripts` runs `node --test scripts`.

## Bootstrap

Run the whole sequence against **staging** first, then repeat it against **production** (spec C14). Each environment has its own Supabase project and its own Gemini key. Placeholders in angle brackets are filled in by the operator; never commit real values.

Prerequisites: Supabase CLI, `psql`, `curl`, the project's database password, and a Gemini API key for that environment. The local development stack (`supabase start`) uses ports 55320-55329 and is not part of this runbook.

1. Link the project and apply migrations.

   ```sh
   supabase link --project-ref <project-ref>
   supabase db push
   ```

2. Set the edge-function secret and deploy the functions.

   ```sh
   supabase secrets set --env-file <path-to-env-file>   # file contains GEMINI_API_KEY=<gemini-api-key>; keeps the key out of shell history
   supabase functions deploy chat chat-image delete-account embed-canon
   ```

3. Apply the canon seed. `supabase db query -f` cannot run it (the file has its own `begin`/`commit`), so use `psql` with the project's database URL:

   ```sh
   export DB_URL='postgresql://postgres:<db-password>@db.<project-ref>.supabase.co:5432/postgres'
   psql "$DB_URL" -v ON_ERROR_STOP=1 -f supabase/seed/canon-fma.sql
   ```

   If the direct database host is IPv6-only and unreachable from your network, use the pooler connection string from the dashboard (Connect) instead.

4. Embed the canon chunks. Call `embed-canon` with the service-role key until the response reports `remaining: 0`:

   ```sh
   curl -sS -X POST "https://<project-ref>.supabase.co/functions/v1/embed-canon" \
     -H "Authorization: Bearer <service-role-key>"
   ```

   The response is `{ embedded, remaining, failures }`. Rows that fail permanently are listed in `failures`; if more than 500 fail permanently, later rows starve behind them, so fix the cause and clear them before continuing.

5. Probe retrieval (AC3). The probe runs `search_canon` twice, once with the query embedding and once with a null embedding (keyword-only), and returns `{ with_embedding, keyword_only, embed_error }`. AC3 passes when both lists have hits:

   ```sh
   curl -sS -G "https://<project-ref>.supabase.co/functions/v1/embed-canon" \
     --data-urlencode "probe=<text>" \
     -H "Authorization: Bearer <service-role-key>"
   ```

6. Run the chat smoke test (see below).

Not part of this runbook: the Vault entries `project_url` and `service_role_key` and the notes cron belong to plan 4. They are created by a documented bootstrap step and are never committed in a migration.

Re-publishing canon (K3) deletes that version's chunks and their embeddings. After every (re)publish, apply the canon SQL again and re-run `embed-canon` until `remaining` is 0.

### Chat smoke test

`scripts/smoke-chat.sh` exercises `/functions/v1/chat` end to end with a throwaway test user. Inputs are environment variables; keys are never printed.

| Variable | Purpose |
| --- | --- |
| `SUPABASE_URL` | Project URL, e.g. `https://<project-ref>.supabase.co` |
| `SUPABASE_ANON_KEY` | Anon key (PostgREST `apikey` header) |
| `SUPABASE_SERVICE_ROLE_KEY` | Service role key; used only to read and change `chat_config` and to count turns |
| `TEST_USER_JWT` | Access token of a test user |
| `SESSION_ID` or `CHARACTER_ID` | An existing session, or a character from which to open one via `start_chat_session` (optional `SCENARIO_ID`) |

```sh
SUPABASE_URL=... SUPABASE_ANON_KEY=... SUPABASE_SERVICE_ROLE_KEY=... \
TEST_USER_JWT=... CHARACTER_ID=<character-uuid> bash scripts/smoke-chat.sh
```

It asserts: events arrive in order `turn_started`, one or more `segment_delta`, optional `mood`, `turn_completed`; replaying the same `client_turn_id` creates no second assistant message; and a turn over the daily cap returns HTTP 429 `daily_chat_limit_reached`. The cap counts the user's turns for the current UTC day, so the script counts the turns already used today and sets `chat_config.max_turns_per_day` to that count (not a fixed 2) before sending the over-cap turn. The original value is restored by an exit trap even when an assertion fails. Run it against a test user, not a real one.

**Warning:** `chat_config` is global. While the over-cap step runs, every user in that project is capped. Never run this against production with real traffic. The script refuses to start if the current cap is below 1 (a previous failed restore); fix the cap manually first.

## Notes cron & Vault bootstrap

Deploy the notes edge functions (`post-notes` requires the service-role JWT; `note-responses` requires a signed-in user JWT):

```sh
supabase functions deploy post-notes note-responses
```

Migration `20261203000100_notes_cron.sql` schedules `post-notes-every-2h` (`0 12,14,16,18,20,22,0,2,4 * * *` UTC) via `pg_cron` and `pg_net` using two Supabase Vault secrets (`project_url` and `service_role_key`). Create those Vault entries once per environment (`staging` then `production`) using `psql "$DB_URL"` — never commit real keys:

```sql
select vault.create_secret('https://<project-ref>.supabase.co', 'project_url');
select vault.create_secret('<service-role-key>', 'service_role_key');
```

## Android client (rag-client)

Native Jetpack Compose Android app (`com.meetup.ragclient`) in [`android/`](android/).

### Prerequisites

- JDK 21
- Android SDK (`compileSdk 36`, `minSdk 26`) with `ANDROID_HOME` set (or `sdk.dir` in `android/local.properties`)

### Configuration

Copy [`android/local.properties.example`](android/local.properties.example) to `android/local.properties` (never commit `android/local.properties` or real secrets) and fill in your environment values:

```sh
cp android/local.properties.example android/local.properties
```

| Property | Purpose |
| --- | --- |
| `SUPABASE_URL` | Target Supabase project URL (`https://<project-ref>.supabase.co`) |
| `SUPABASE_ANON_KEY` | Supabase project anon key |
| `GOOGLE_WEB_CLIENT_ID` | Google Cloud OAuth Web client ID used for Credential Manager ID-token sign-in |

If keys are left blank, the app still builds and runs, showing an in-app meetup setup notice on the Sign-In screen.

### Build & test

```sh
cd android && ./gradlew testDebugUnitTest assembleDebug
```

Meetup legal docs for `rag-client` live in [`docs/legal/privacy-policy.md`](docs/legal/privacy-policy.md) and [`docs/legal/terms.md`](docs/legal/terms.md).

## Web client (Next.js)

Standalone Next.js (App Router, TypeScript, Tailwind CSS) client in [`web/`](web/) with full feature parity to the Android client. It talks to Supabase Auth, PostgREST RPCs, and Storage directly, and proxies the Edge Functions (`chat`, `chat-image`, `delete-account`, `note-responses`) through Next.js Route Handlers (`web/src/app/api/*`) so the Supabase backend needs zero CORS changes.

### Configuration

Copy [`web/.env.example`](web/.env.example) to `web/.env.local` (gitignored) and paste `API_URL` and `ANON_KEY` from `supabase status` (or your remote project):

```sh
cp web/.env.example web/.env.local
```

| Variable | Purpose |
| --- | --- |
| `NEXT_PUBLIC_SUPABASE_URL` | Supabase URL (`http://127.0.0.1:55321` locally) |
| `NEXT_PUBLIC_SUPABASE_ANON_KEY` | Supabase anon key |
| `NEXT_PUBLIC_ENABLE_GOOGLE_AUTH` | Set `true` to show the optional Google OAuth button |
| `NEXT_PUBLIC_DEMO_EMAIL` / `NEXT_PUBLIC_DEMO_PASSWORD` | Credentials used by the 1-click **Enter Meetup Demo** button |

### Run & verify

```sh
cd web && pnpm install
pnpm dev          # http://localhost:3000
pnpm test         # Vitest unit & proxy tests
pnpm typecheck    # TypeScript check
pnpm build        # Production build
```
