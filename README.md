# ADK-RAG-Character-Chats

Standalone Supabase backend (migrations, SQL self-checks, Deno edge functions) for a character-chat app.

## Tests

Requires Docker, the Supabase CLI, Deno and Node. Start the local stack once with `supabase start`.

- `npm run test:sql` runs every `supabase/tests/*-check.sql` against the local database; every report line must start with `PASS`.
- `npm run test:deno` runs `deno test supabase/functions`.
- `npm run test:scripts` runs `node --test scripts`.
