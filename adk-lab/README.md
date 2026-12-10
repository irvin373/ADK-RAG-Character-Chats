# ADK lab

Learning sandbox for Google ADK. It does not touch the app or the database.

## Step 1: minimal agent

Requires Node 22.18 or newer.

1. `npm install`
2. `cp .env.example .env` and set `GEMINI_API_KEY`.
3. `npm run chat` (exit with Ctrl+D).

Concepts:

- `agent.ts`: `LlmAgent` (model and instruction).
- `main.ts`: `InMemoryRunner`, session, and the event stream.

Try this: tell Edward your name, then ask for it in the next message. The session keeps it.
Restart the process and ask again.

## Step 2: RAG as a `beforeModelCallback`

Requires the local Supabase stack with the canon published (approved) and embedded.

1. Add `SUPABASE_SERVICE_ROLE_KEY=<value from supabase status>` to `.env`.
2. `node --env-file=.env main.ts`

`rag.ts` calls `search_canon` before every model call and appends the results to the system
instruction. Version, character and story time come from the database. Pick another scenario
with `SCENARIO_SLUG`.

If the database has no scenario, set the story time yourself. It is the `chronology_order` of
the last event the character knows (7 is `FMA_E03_S01`): `STORY_TIME=7 node --env-file=.env main.ts`.

Compare: ask about a story event, then repeat with `RAG=off node --env-file=.env main.ts`.

Tests: `node --test`.

## Step 3: the same RAG as a `FunctionTool`

`STORY_TIME=7 RAG=tool node --env-file=.env main.ts`

The model now decides whether to call `search_canon` and writes the query itself. It can only
choose the query: version, character and story time stay in code.

Send the same messages in both modes and compare:

| Message | Callback (`[rag]`) | Tool (`[tool]`) |
|---|---|---|
| `hi` | searches anyway | may not search |
| `What did you learn about the Stone?` | searches your exact words | may rewrite the query |
| `and why then?` | searches those three words | can add context from the conversation |

The right column is what to expect, not a guarantee: the model decides each time.

## Web chat

`STORY_TIME=7 node --env-file=.env web.ts`, then open http://127.0.0.1:8787.

The selector switches between the three modes (each switch starts a new conversation) and the
retrieval lines appear above each reply. React loads from a CDN, so there is no build step.
Local use only: the server has no authentication.
