# Web client

Next.js client for the character chat backend, with the same features as `android/`.

## Setup

1. Start Supabase and the edge functions from the repository root:

   ```bash
   supabase start
   ```

   ```bash
   supabase functions serve --env-file adk-lab/.env
   ```

2. Create `web/.env.local`:

   | Variable | Value |
   | --- | --- |
   | `NEXT_PUBLIC_SUPABASE_URL` | `http://127.0.0.1:55321` for local development |
   | `NEXT_PUBLIC_SUPABASE_ANON_KEY` | The anon key shown by `supabase status` |
   | `NEXT_PUBLIC_ENABLE_GOOGLE_AUTH` | Optional. `true` shows the Google button |

   Never put the `service_role` key or the Gemini API key in `web/`.

3. Run the app from `web/`:

   ```bash
   pnpm install
   ```

   ```bash
   pnpm dev
   ```

The "Enter Meetup Demo" button appears only when the Supabase URL is local.

## Prompt debugging

In development builds each reply has a 🐞 button that shows what the model received. Add `DEBUG_PROMPTS=true` to the edge functions env file and restart `supabase functions serve`. Never enable it on a public deployment: the prompt includes hidden character information and user memories. Earlier messages sent as history are not logged.

## Checks

```bash
pnpm test
```

```bash
pnpm typecheck
```

```bash
pnpm build
```

## How it fits together

- `src/app/api/*`: proxies to the edge functions, which do not allow browser calls (no CORS). Chat replies stream through unbuffered.
- `src/data`: Supabase access and conversation state.
- `src/lib`: pure logic ported from the Android client, with tests.
- `src/components`: UI.
