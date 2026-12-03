# Feature: chat-backend-foundation
Objective: execute plan `docs/superpowers/plans/2026-12-01-chat-backend-foundation.md` (spec slices 1-2). Branch `feat/chat-backend-foundation`.
Delivery: work-unit commits per plan task (ask-on-risk for PR slicing). Runners: `bash scripts/run-sql-checks.sh`, `deno test supabase/functions`, `node --test scripts`.

## Specs
- S1: Every task in the plan (Tasks 1-17), with its listed tests and expected results. The plan file is the authoritative spec text; rulings R1-R18 (Log L3) resolve plan conflicts.
- S2: Global Constraints and Review Focus 1-5 of the plan, verbatim there.

## Tasks
| ID | Plan task | Route | Status | Commit |
|---|---|---|---|---|
| T1-T16 | Tasks 1-16 | delegated (subagent-driven-development, user-requested) | done | 0bc1acb..0d4116b |
| T17 | Task 17 | delegated; steps 1,2,5 done; steps 3-4 (remote) pending owner authorization | partial | 36adbf4..e51ffc3 |
| FR | Final review fix wave | delegated | done | 7628f38..006da46 |

## Log
- L1 (2026-12-03): "you have @2026-12-01-chat-backend-foundation.md and @2026-12-01-character-chat-android-migration-design.md follow instructions in mode orchestrator use Auto mode"
- L2 (2026-12-03): Tasks 1-17 (local) done via subagent-driven-development; final whole-branch review clean after one fix wave. Suites: SQL 323 PASS, deno 59/59, node 19/19. Remote staging run (Task 17 steps 3-4) awaits owner authorization (O1 project ref, O2 Gemini key).
- L3 Rulings (from SDD ledger):
- R1: Install `vector` (and any extension) in schema `extensions` (`create extension if not exists vector with schema extensions`); reference type as `extensions.vector(768)` or ensure pinned search_path includes `extensions`. T9 audit excludes extension-member functions (pg_depend deptype 'e'). — avoids public-schema function flood breaking proacl audit — cost if wrong: one migration line.
- R2: T4 "unauthenticated" assertion runs as a role that may execute (postgres / authenticated with empty jwt claims so auth.uid() is null) and expects `not_authenticated`; anon is separately refused with 42501 in T9. — grant makes the literal test impossible — cost: none.
- R3: Column/parameter types (ids, client_turn_id) follow the reference migrations; plan signatures are indicative. — plan says "same type as source" — cost: signature rename.
- R4: message_reports follows spec C16: insert policy owner-only; NO client select policy (service-role read). reports-check asserts the reporter cannot read other users' reports AND has no client read path; "reporter can read their own" is replaced by "reporter's select returns 0 rows (service-role read only)". — spec is binding over plan — cost if wrong: add one select policy.
- R5: T9 audit covers functions in `public` excluding trigger functions (prorettype = trigger) and extension members; trigger functions still must not be executable by anon/authenticated (revoke), asserted separately. — cost: small.
- R6: T17 steps 1, 2, 5 run locally; steps 3-4 (remote) are NOT executed without explicit owner authorization (project ref, Gemini key). Session stops there and reports.
- R7: Commits are Conventional Commits with no Co-Authored-By/AI trailer (user CLAUDE.md overrides harness attribution).
- R8: `.superpowers/` and `odd/`? -> `.superpowers/` added to .gitignore in T1; `odd/tasks/` doc is tracked.
- R9 (T4 review): `fail_chat_turn` is SERVICE-ROLE ONLY (revoked from public, anon, authenticated; granted to service_role), returns boolean, no auth.uid() check. Reason: without coins a client-callable fail lets users bypass the daily cap. Affects T9 lists (move fail_chat_turn to service-only) and T13 (call it with admin client). Cost if wrong: one grant.
Task 9: complete (commits ce87407..78bcb1b, review clean). Ruling R10 (implementer, accepted): dropped user_memories "forget own memories" update policy; forgetting only via forget_memory() (definer). Parked minors (candidate for final-review fix wave): escalation check lacks impersonation sanity line (A can see own turn/memory); extension members in public fully excluded (assert 0 exist); trigger branch skips search_path check; notes functions pin search_path=public not ''. Also suggested: revoke default table write grants on server-only tables (defence in depth).
Task 11: complete (commits 206c892..e2309d8, review clean). Ruling R11: brief's `[mood:happy]` not in reference allowlist; allowlist kept (P2); tests use an allowed mood. Carry: requireServiceRole test needs --allow-env (T16 adds it; package test:deno may add --allow-env). deno.lock untracked — R12: commit deno.lock (reproducible deps) in T13.
- R13 (T13 review): unique index chat_messages(turn_id, role) in 20261201000200_chat_schema.sql; chat function upserts user message (ignoreDuplicates), treats 23505 on assistant insert as lost race; completion-update error -> fail turn. Cost if wrong: a server-side note answer can't share turn_id with another assistant msg (they use null turn_id).
Task 14: complete (commits 8650ba5..86d6f89, review clean). Ruling R14: missing width/height -> 400 bad_dimensions (matches reference). CLIENT NOTE (plan 2): base64 must be NO_WRAP (strict regex rejects whitespace). Parked minors: review-row insert errors ignored (source); no magic-byte check; no padded-base64 test.
- R17: ai_generations gets `user_id uuid references auth.users on delete cascade` + session_id/turn_id `on delete cascade`; log_generation gains p_user_id. Cost if wrong: generation logs lost when a conversation is deleted (intended by V7).
- R18: recent_conversations keeps listing sessions with deactivated characters (users keep their history) — leave. Cost: product may prefer hiding.
- R15 (T17): smoke script's trap restores the cap value read at start (not hard-coded 100); refuses to run if the starting cap is < 1.
- R16 (T17 review): embed-canon `?probe=` runs search_canon twice and returns `with_embedding` and `keyword_only`; AC3 passes when both have hits.
- Owner follow-ups: copied canon boundaries_json mentions "episodes the player has not unlocked" (not sent to the model today; clean before rendering); conversation deletion leaves image objects in storage (removed only on account deletion); plan 4 note functions must pass p_user_id to log_generation; Android client must send chat-image base64 NO_WRAP.
