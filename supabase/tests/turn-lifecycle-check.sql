-- Chat turn lifecycle: idempotency, daily cap, failure, isolation. No coins.
--
-- Ported from the reference chat-billing check with every coin assertion
-- removed. Self-rolling-back: the report is raised as the exception message,
-- which aborts the transaction and leaves no rows behind.
--
-- "No row left behind" cannot be observed through the table alone: catching
-- the refused call needs an exception block (a savepoint), whose rollback
-- would hide any row the call inserted. So a temporary trigger bumps a
-- sequence on every chat_turns insert. Sequences are not transactional, so an
-- insert that was later rolled back still shows up, and the assertion fails
-- for an insert-then-delete implementation (the reference shape) as well as
-- for one that leaves the row.
--
--   supabase db query --local -f supabase/tests/turn-lifecycle-check.sql

do $$
declare
  v_report text := E'\nTURN LIFECYCLE CHECK\n';
  v_story bigint;
  v_version uuid;
  v_char uuid;
  v_user uuid := '11111111-1111-1111-1111-111111111111';
  v_other uuid := '22222222-2222-2222-2222-222222222222';
  v_session uuid;
  v_turn_a uuid; v_turn_b uuid; v_turn_c uuid; v_turn_x uuid;
  v_status text; v_err text; v_settled timestamptz; v_settled2 timestamptz;
  v_ok boolean;
  v_n integer;
  v_raised text;
  v_ins_before bigint; v_ins_after bigint;
  v_snap_before text; v_snap_after text;
begin
  -- Fixtures (as the session user, before switching role). All of it rolls back.
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_user, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'turn-a@test.invalid'),
         (v_other, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'turn-b@test.invalid')
  on conflict (id) do nothing;

  insert into public.stories (slug, title) values ('__test_story__', 'Test Story')
  returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__test__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__test_char__', 'Test Character', true) returning id into v_char;
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_user, v_char, v_version) returning id into v_session;

  update public.chat_config set max_turns_per_day = 100;

  -- Insert-attempt counter (see header).
  create sequence public.__t4_turn_inserts;
  create function public.__t4_count_insert() returns trigger
    language plpgsql as
    'begin perform nextval(''public.__t4_turn_inserts''); return new; end';
  create trigger __t4_count_insert before insert on public.chat_turns
    for each row execute function public.__t4_count_insert();
  perform nextval('public.__t4_turn_inserts');

  -- Act as the user for every client RPC below; they read auth.uid().
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_user, 'role', 'authenticated')::text, true);
  perform set_config('role', 'authenticated', true);

  -- 01: the first turn creates a pending row.
  select t.turn_id into v_turn_a from public.begin_chat_turn(v_session, 'turn-A') t;
  select status into v_status from public.chat_turns where id = v_turn_a;
  v_report := v_report || case when v_turn_a is not null and v_status = 'pending'
    then E'PASS: first turn creates a pending row\n'
    else format(E'FAIL: first turn %s status %s\n', v_turn_a, v_status) end;

  -- 02: replaying the same client_turn_id returns the same turn, no second row.
  select t.turn_id into v_turn_x from public.begin_chat_turn(v_session, 'turn-A') t;
  select count(*) into v_n from public.chat_turns where session_id = v_session;
  v_report := v_report || case when v_turn_x = v_turn_a and v_n = 1
    then E'PASS: replayed client_turn_id returns the same turn_id, no second row\n'
    else format(E'FAIL: replay returned %s, %s rows\n', v_turn_x, v_n) end;

  -- fail_chat_turn is service-role only; the edge function calls it as such.
  perform set_config('role', 'service_role', true);

  -- 03: fail_chat_turn moves pending -> failed.
  v_ok := public.fail_chat_turn(v_turn_a, 'provider_timeout');
  select status, error_code, settled_at into v_status, v_err, v_settled
    from public.chat_turns where id = v_turn_a;
  v_report := v_report || case when v_ok and v_status = 'failed' and v_err = 'provider_timeout'
    then E'PASS: fail_chat_turn (service role) moves pending to failed\n'
    else format(E'FAIL: fail returned %s, status %s, error %s\n', v_ok, v_status, v_err) end;

  -- 04: a second fail changes nothing (one-way, idempotent).
  v_ok := public.fail_chat_turn(v_turn_a, 'again');
  select status, error_code, settled_at into v_status, v_err, v_settled2
    from public.chat_turns where id = v_turn_a;
  v_report := v_report || case when not v_ok and v_status = 'failed'
      and v_err = 'provider_timeout' and v_settled2 = v_settled
    then E'PASS: second fail_chat_turn changes nothing\n'
    else format(E'FAIL: second fail returned %s, status %s, error %s\n', v_ok, v_status, v_err) end;

  -- 05: an unknown turn id is a no-op.
  v_ok := public.fail_chat_turn(gen_random_uuid(), 'x');
  v_report := v_report || case when not v_ok
    then E'PASS: fail_chat_turn on an unknown turn returns false\n'
    else E'FAIL: fail_chat_turn on an unknown turn returned true\n' end;

  perform set_config('role', 'authenticated', true);

  -- 06: retrying a failed turn with the same id resets it to pending, no new slot.
  select t.turn_id into v_turn_x from public.begin_chat_turn(v_session, 'turn-A') t;
  select status, error_code into v_status, v_err from public.chat_turns where id = v_turn_a;
  select count(*) into v_n from public.chat_turns where session_id = v_session;
  v_report := v_report || case when v_turn_x = v_turn_a and v_status = 'pending'
      and v_err is null and v_n = 1
    then E'PASS: retrying a failed turn resets it to pending without a second row\n'
    else format(E'FAIL: retry returned %s, status %s, error %s, %s rows\n', v_turn_x, v_status, v_err, v_n) end;

  -- 07: error_code is bounded to 200 characters.
  perform set_config('role', 'service_role', true);
  perform public.fail_chat_turn(v_turn_a, repeat('e', 500));
  select length(error_code) into v_n from public.chat_turns where id = v_turn_a;
  v_report := v_report || case when v_n = 200
    then E'PASS: fail_chat_turn truncates error_code to 200 characters\n'
    else format(E'FAIL: error_code length %s\n', v_n) end;
  perform set_config('role', 'authenticated', true);
  perform public.begin_chat_turn(v_session, 'turn-A');  -- back to pending

  -- 08: cap of 3. A (pending), B, C fill it; D is refused and leaves no row.
  perform set_config('role', 'none', true);
  update public.chat_config set max_turns_per_day = 3;
  perform set_config('role', 'authenticated', true);

  select t.turn_id into v_turn_b from public.begin_chat_turn(v_session, 'turn-B') t;
  select t.turn_id into v_turn_c from public.begin_chat_turn(v_session, 'turn-C') t;

  v_ins_before := currval('public.__t4_turn_inserts');
  select string_agg(id || ':' || status || ':' || created_at, ',' order by id)
    into v_snap_before from public.chat_turns where session_id = v_session;
  v_raised := null;
  begin
    perform public.begin_chat_turn(v_session, 'turn-D');
  exception when others then
    v_raised := sqlerrm;
  end;
  v_ins_after := currval('public.__t4_turn_inserts');
  select string_agg(id || ':' || status || ':' || created_at, ',' order by id)
    into v_snap_after from public.chat_turns where session_id = v_session;
  select count(*) into v_n from public.chat_turns
   where session_id = v_session and client_turn_id = 'turn-D';

  v_report := v_report || case when v_raised = 'daily_chat_limit_reached'
    then E'PASS: the 4th turn past a cap of 3 raises daily_chat_limit_reached\n'
    else format(E'FAIL: 4th turn past the cap raised %s\n', coalesce(v_raised, 'nothing')) end;
  v_report := v_report || case when v_ins_after = v_ins_before and v_n = 0
      and v_snap_after = v_snap_before
    then E'PASS: the refused turn was never inserted and left the session''s turns unchanged\n'
    else format(E'FAIL: refused turn: %s insert attempts, %s rows, turns changed: %s\n',
                v_ins_after - v_ins_before, v_n, v_snap_after is distinct from v_snap_before) end;

  -- 09: a failed turn does not count: fail C, then D is accepted.
  perform set_config('role', 'service_role', true);
  perform public.fail_chat_turn(v_turn_c, 'provider_error');
  perform set_config('role', 'authenticated', true);
  begin
    perform public.begin_chat_turn(v_session, 'turn-D');
    v_report := v_report || E'PASS: after failing one of three, a 4th turn is accepted\n';
  exception when others then
    v_report := v_report || format(E'FAIL: failed turn still counted: %s\n', sqlerrm);
  end;

  -- 10: retrying a failed turn while at the cap is refused, adds no row and
  -- leaves the turn failed.
  v_ins_before := currval('public.__t4_turn_inserts');
  v_raised := null;
  begin
    perform public.begin_chat_turn(v_session, 'turn-C');
  exception when others then
    v_raised := sqlerrm;
  end;
  v_ins_after := currval('public.__t4_turn_inserts');
  select count(*) into v_n from public.chat_turns
   where session_id = v_session and client_turn_id = 'turn-C';
  select status into v_status from public.chat_turns where id = v_turn_c;
  v_report := v_report || case when v_raised = 'daily_chat_limit_reached'
      and v_n = 1 and v_ins_after = v_ins_before and v_status = 'failed'
    then E'PASS: retrying a failed turn at the cap is refused, no second row, turn stays failed\n'
    else format(E'FAIL: retry at cap raised %s, %s rows, status %s\n',
                coalesce(v_raised, 'nothing'), v_n, v_status) end;

  -- 11: a pending turn older than 5 minutes does not count (A, B, D pending).
  perform set_config('role', 'none', true);
  update public.chat_turns set created_at = now() - interval '6 minutes' where id = v_turn_b;
  perform set_config('role', 'authenticated', true);
  begin
    perform public.begin_chat_turn(v_session, 'turn-E');
    v_report := v_report || E'PASS: a pending turn older than 5 minutes does not count\n';
  exception when others then
    v_report := v_report || format(E'FAIL: stale pending turn still counted: %s\n', sqlerrm);
  end;

  -- 12: a completed turn replays unchanged even at the cap (A, D, E counted).
  perform set_config('role', 'none', true);
  update public.chat_turns set status = 'completed', settled_at = now() where id = v_turn_a;
  perform set_config('role', 'authenticated', true);
  begin
    select t.turn_id into v_turn_x from public.begin_chat_turn(v_session, 'turn-A') t;
    select status into v_status from public.chat_turns where id = v_turn_a;
    v_report := v_report || case when v_turn_x = v_turn_a and v_status = 'completed'
      then E'PASS: replaying a completed turn returns it unchanged\n'
      else format(E'FAIL: completed replay returned %s, status %s\n', v_turn_x, v_status) end;
  exception when others then
    v_report := v_report || format(E'FAIL: completed replay raised %s\n', sqlerrm);
  end;

  -- 13: the day boundary is UTC whatever the session time zone. E becomes a
  -- completed turn one hour before UTC midnight; under UTC+14 a boundary taken
  -- in local time would count it and refuse F (A, D, E = 3).
  perform set_config('timezone', 'Pacific/Kiritimati', true);
  perform set_config('role', 'none', true);
  update public.chat_turns
     set status = 'completed',
         created_at = (date_trunc('day', now() at time zone 'utc') at time zone 'utc') - interval '1 hour'
   where session_id = v_session and client_turn_id = 'turn-E';
  perform set_config('role', 'authenticated', true);
  begin
    perform public.begin_chat_turn(v_session, 'turn-F');
    v_report := v_report || E'PASS: turns from before the UTC day start do not count (session tz UTC+14)\n';
  exception when others then
    v_report := v_report || format(E'FAIL: yesterday''s turn still counted: %s\n', sqlerrm);
  end;
  perform set_config('timezone', 'UTC', true);

  -- 14: a missing chat_config row fails closed (cap 0).
  perform set_config('role', 'none', true);
  delete from public.chat_config;
  perform set_config('role', 'authenticated', true);
  v_raised := null;
  begin
    perform public.begin_chat_turn(v_session, 'turn-G');
  exception when others then
    v_raised := sqlerrm;
  end;
  v_report := v_report || case when v_raised = 'daily_chat_limit_reached'
    then E'PASS: a missing chat_config row fails closed (daily_chat_limit_reached)\n'
    else format(E'FAIL: missing config raised %s\n', coalesce(v_raised, 'nothing')) end;

  -- 15: another user cannot begin a turn on this session.
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_other, 'role', 'authenticated')::text, true);
  begin
    perform public.begin_chat_turn(v_session, 'turn-X');
    v_report := v_report || E'FAIL: another user began a turn on this session\n';
  exception when others then
    v_report := v_report || case when sqlerrm = 'session_not_found'
      then E'PASS: another user cannot begin a turn on this session (session_not_found)\n'
      else format(E'FAIL: unexpected error %s\n', sqlerrm) end;
  end;

  -- 16: an authenticated client cannot call fail_chat_turn (42501).
  begin
    perform public.fail_chat_turn(v_turn_b, 'x');
    v_report := v_report || E'FAIL: authenticated called fail_chat_turn\n';
  exception when others then
    v_report := v_report || case when sqlstate = '42501'
      then E'PASS: fail_chat_turn as authenticated raises 42501\n'
      else format(E'FAIL: unexpected error %s %s\n', sqlstate, sqlerrm) end;
  end;

  -- 17: unauthenticated (auth.uid() is null) raises not_authenticated.
  perform set_config('request.jwt.claims', '', true);
  begin
    perform public.begin_chat_turn(v_session, 'turn-Y');
    v_report := v_report || E'FAIL: begin_chat_turn ran without a user\n';
  exception when others then
    v_report := v_report || case when sqlerrm = 'not_authenticated'
      then E'PASS: unauthenticated begin_chat_turn raises not_authenticated\n'
      else format(E'FAIL: unexpected error %s\n', sqlerrm) end;
  end;

  -- 18-19: grants, read from proacl.
  perform set_config('role', 'none', true);
  v_report := v_report || case
    when has_function_privilege('authenticated', 'public.begin_chat_turn(uuid, text)', 'execute')
     and not has_function_privilege('anon', 'public.begin_chat_turn(uuid, text)', 'execute')
     and not exists (
       select 1 from pg_proc p, aclexplode(coalesce(p.proacl, acldefault('f', p.proowner))) a
        where p.oid = 'public.begin_chat_turn(uuid, text)'::regprocedure
          and a.grantee = 0 and a.privilege_type = 'EXECUTE')
    then E'PASS: begin_chat_turn executable by authenticated only (not anon/public)\n'
    else E'FAIL: begin_chat_turn grants are wrong\n' end;
  v_report := v_report || case
    when has_function_privilege('service_role', 'public.fail_chat_turn(uuid, text)', 'execute')
     and not exists (
       select 1 from pg_proc p, aclexplode(coalesce(p.proacl, acldefault('f', p.proowner))) a
        where p.oid = 'public.fail_chat_turn(uuid, text)'::regprocedure
          and a.privilege_type = 'EXECUTE'
          and a.grantee in (0, 'anon'::regrole, 'authenticated'::regrole))
     and not has_function_privilege('anon', 'public.fail_chat_turn(uuid, text)', 'execute')
     and not has_function_privilege('authenticated', 'public.fail_chat_turn(uuid, text)', 'execute')
    then E'PASS: fail_chat_turn proacl has no EXECUTE for anon, authenticated or public; service_role may\n'
    else E'FAIL: fail_chat_turn grants are wrong\n' end;

  raise exception '%', v_report;
exception when others then
  -- Anything unexpected (e.g. a missing function) still produces a FAIL line.
  if sqlerrm like E'%\nTURN LIFECYCLE CHECK\n%' then
    raise;
  end if;
  raise exception E'%\nFAIL: check aborted: %\n', v_report, sqlerrm;
end;
$$;
