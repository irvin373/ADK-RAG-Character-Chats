-- Session and conversation functions: start/ensure, mark read, recent list,
-- delete (ported from the reference delete-chat-session check, all nine
-- assertions kept), forget_memory.
--
-- Self-rolling-back: the report is raised as the exception message.
--   supabase db query --local -f supabase/tests/sessions-check.sql

do $$
declare
  v_report text := E'\nSESSIONS CHECK\n';
  v_story bigint;
  v_version uuid;
  v_char uuid;
  v_char2 uuid;
  v_user uuid := '33333333-3333-3333-3333-333333333333';
  v_other uuid := '44444444-4444-4444-4444-444444444444';
  v_s1 uuid; v_s2 uuid; v_s3 uuid; v_ens uuid; v_oth_s uuid;
  v_scen_other uuid; v_scen_off uuid; v_scen_on uuid;
  v_n integer; v_n2 integer;
  v_t timestamptz;
  v_err text; v_state text;
  v_mem_own uuid; v_mem_other uuid;
  v_ok boolean;
  v_title text; v_unread integer; v_last text;
begin
  -- Fixtures (postgres). All of it rolls back.
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_user, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'sess-a@test.invalid'),
         (v_other, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'sess-b@test.invalid')
  on conflict (id) do nothing;
  insert into public.stories (slug, title) values ('__sess_story__', 'Sess Story')
  returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__sess__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__sess_char__', 'Sess Character', true) returning id into v_char;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__sess_char2__', 'Sess Character 2', true) returning id into v_char2;

  -- 01: anon cannot start a session (refused by privilege).
  perform set_config('role', 'anon', true);
  begin
    perform public.start_chat_session(v_char);
    v_report := v_report || E'FAIL: anon started a session\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS: anon is refused start_chat_session (42501)\n';
  end;

  -- 02: authenticated with no subject is refused by name.
  perform set_config('role', 'authenticated', true);
  perform set_config('request.jwt.claims', '{}', true);
  begin
    perform public.start_chat_session(v_char);
    v_report := v_report || E'FAIL: unauthenticated start succeeded\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'not_authenticated'
      then E'PASS: start_chat_session without a subject raises not_authenticated\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;

  -- Act as v_user.
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_user, 'role', 'authenticated')::text, true);

  -- 03/04: a session is created, a second start resumes the same one.
  v_s1 := public.start_chat_session(v_char);
  v_s2 := public.start_chat_session(v_char);
  select count(*) into v_n from public.chat_sessions
   where user_id = v_user and character_id = v_char;
  v_report := v_report || case when v_s1 is not null and v_s1 = v_s2 and v_n = 1
    then E'PASS: second start resumes the active session, one row\n'
    else format(E'FAIL: s1=%s s2=%s rows=%s\n', v_s1, v_s2, v_n) end;

  -- 05: a different character gets a different session.
  v_s3 := public.start_chat_session(v_char2);
  v_report := v_report || case when v_s3 is not null and v_s3 <> v_s1
    then E'PASS: another character gets its own session\n'
    else E'FAIL: another character reused the session\n' end;

  -- 06: a character with no approved canon is refused.
  perform set_config('role', 'postgres', true);
  update public.story_versions set status = 'archived' where id = v_version;
  perform set_config('role', 'authenticated', true);
  begin
    perform public.start_chat_session(v_char);
    v_report := v_report || E'FAIL: started a session with no approved canon\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'no_approved_canon'
      then E'PASS: no approved canon raises no_approved_canon\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  perform set_config('role', 'postgres', true);
  update public.story_versions set status = 'approved' where id = v_version;
  perform set_config('role', 'authenticated', true);

  -- 06b: a scenario belonging to another character is refused.
  perform set_config('role', 'postgres', true);
  insert into public.chat_scenarios (version_id, character_id, slug, title, active)
  values (v_version, v_char2, '__sess_scen_other__', 'Other Scenario', true)
  returning id into v_scen_other;
  insert into public.chat_scenarios (version_id, character_id, slug, title, active)
  values (v_version, v_char, '__sess_scen_off__', 'Inactive Scenario', false)
  returning id into v_scen_off;
  insert into public.chat_scenarios (version_id, character_id, slug, title, active)
  values (v_version, v_char, '__sess_scen_on__', 'Live Scenario', true)
  returning id into v_scen_on;
  perform set_config('role', 'authenticated', true);
  begin
    perform public.start_chat_session(v_char, v_scen_other);
    v_report := v_report || E'FAIL: started a session with another character''s scenario\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'scenario_not_found'
      then E'PASS: a mismatched scenario raises scenario_not_found\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  begin
    perform public.start_chat_session(v_char, v_scen_off);
    v_report := v_report || E'FAIL: started a session with an inactive scenario\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'scenario_not_found'
      then E'PASS: an inactive scenario raises scenario_not_found\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  v_ens := public.start_chat_session(v_char, v_scen_on);
  select scenario_id into v_ens from public.chat_sessions where id = v_ens;
  v_report := v_report || case when v_ens = v_scen_on
    then E'PASS: the character''s own active scenario starts a session\n'
    else format(E'FAIL: own scenario session has scenario %s\n', v_ens) end;

  -- 06c: an inactive character is refused.
  perform set_config('role', 'postgres', true);
  update public.characters set active = false where id = v_char2;
  perform set_config('role', 'authenticated', true);
  begin
    perform public.start_chat_session(v_char2);
    v_report := v_report || E'FAIL: started a session with an inactive character\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'character_not_found'
      then E'PASS: an inactive character raises character_not_found\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  begin
    perform public.start_chat_session(gen_random_uuid());
    v_report := v_report || E'FAIL: started a session with an unknown character\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'character_not_found'
      then E'PASS: an unknown character raises character_not_found\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  perform set_config('role', 'postgres', true);
  update public.characters set active = true where id = v_char2;
  perform set_config('role', 'authenticated', true);

  -- 07: ensure_chat_session is refused for authenticated and anon.
  begin
    perform public.ensure_chat_session(v_user, v_char);
    v_report := v_report || E'FAIL: authenticated ran ensure_chat_session\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS: authenticated is refused ensure_chat_session (42501)\n';
  end;
  perform set_config('role', 'anon', true);
  begin
    perform public.ensure_chat_session(v_user, v_char);
    v_report := v_report || E'FAIL: anon ran ensure_chat_session\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS: anon is refused ensure_chat_session (42501)\n';
  end;

  -- 08: service role resumes the same active session (null scenario).
  perform set_config('role', 'service_role', true);
  v_ens := public.ensure_chat_session(v_user, v_char);
  v_report := v_report || case when v_ens = v_s1
    then E'PASS: ensure_chat_session resumes the active session for service role\n'
    else format(E'FAIL: ensure returned %s, expected %s\n', v_ens, v_s1) end;
  perform set_config('role', 'authenticated', true);

  -- 09: V6 - no messages, not listed.
  select count(*) into v_n from public.recent_conversations();
  v_report := v_report || case when v_n = 0
    then E'PASS: sessions with no messages are absent from recent_conversations\n'
    else format(E'FAIL: %s empty conversations listed\n', v_n) end;

  -- Messages: one user, two assistant (fixtures as postgres).
  perform set_config('role', 'postgres', true);
  insert into public.chat_messages (session_id, user_id, role, raw_text, created_at)
  values (v_s1, v_user, 'user', 'hello', now() - interval '3 minutes'),
         (v_s1, v_user, 'assistant', 'hi there', now() - interval '2 minutes'),
         (v_s1, v_user, 'assistant', 'last line', now() - interval '1 minute');
  perform set_config('role', 'authenticated', true);

  -- 10: V6 - once a message exists it appears, once, with story title,
  --     last message and unread count of assistant lines only.
  select count(*), max(story_title), max(last_message), max(unread_count)
    into v_n, v_title, v_last, v_unread from public.recent_conversations();
  v_report := v_report || case
    when v_n = 1 and v_title = 'Sess Story' and v_last = 'last line' and v_unread = 2
    then E'PASS: conversation with messages is listed once with story title, last line, unread 2\n'
    else format(E'FAIL: n=%s title=%s last=%s unread=%s\n', v_n, v_title, v_last, v_unread) end;

  -- 11: another user sees none of it.
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_other, 'role', 'authenticated')::text, true);
  select count(*) into v_n from public.recent_conversations();
  v_report := v_report || case when v_n = 0
    then E'PASS: another account sees no conversations of mine\n'
    else format(E'FAIL: other account sees %s conversations\n', v_n) end;

  -- 12: mark_session_read on someone else's session is refused by name and
  --     leaves last_read_at alone.
  begin
    perform public.mark_session_read(v_s1);
    v_report := v_report || E'FAIL: marked another account''s session read\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'session_not_found'
      then E'PASS: mark_session_read on another account''s session is refused\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_user, 'role', 'authenticated')::text, true);

  -- 13: mark_session_read stamps the session and clears unread.
  v_t := public.mark_session_read(v_s1);
  select count(*) filter (where unread_count = 0) into v_n from public.recent_conversations();
  select count(*) into v_n2 from public.chat_sessions where id = v_s1 and last_read_at = v_t;
  v_report := v_report || case when v_t is not null and v_n = 1 and v_n2 = 1
    then E'PASS: mark_session_read stamps last_read_at and clears unread\n'
    else format(E'FAIL: t=%s zero-unread=%s stamped=%s\n', v_t, v_n, v_n2) end;

  -- 14: a later assistant message is unread again.
  perform set_config('role', 'postgres', true);
  insert into public.chat_messages (session_id, user_id, role, raw_text, created_at)
  values (v_s1, v_user, 'assistant', 'new one', now() + interval '1 minute');
  perform set_config('role', 'authenticated', true);
  select max(unread_count) into v_unread from public.recent_conversations();
  v_report := v_report || case when v_unread = 1
    then E'PASS: a newer assistant message counts as unread again\n'
    else format(E'FAIL: unread=%s\n', v_unread) end;

  -- 15: forget_memory soft-deletes only the caller's row.
  perform set_config('role', 'postgres', true);
  insert into public.user_memories (user_id, character_id, session_id, memory_kind, content)
  values (v_user, v_char, v_s1, 'fact', 'mine') returning id into v_mem_own;
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_other, v_char, v_version) returning id into v_oth_s;
  insert into public.user_memories (user_id, character_id, session_id, memory_kind, content)
  values (v_other, v_char, v_oth_s, 'fact', 'theirs') returning id into v_mem_other;
  perform set_config('role', 'authenticated', true);

  v_ok := public.forget_memory(v_mem_other);
  perform set_config('role', 'postgres', true);
  select count(*) into v_n from public.user_memories where id = v_mem_other and deleted_at is null;
  perform set_config('role', 'authenticated', true);
  v_report := v_report || case when v_ok = false and v_n = 1
    then E'PASS: forget_memory on another account''s row returns false and changes nothing\n'
    else format(E'FAIL: ok=%s untouched=%s\n', v_ok, v_n) end;

  v_ok := public.forget_memory(v_mem_own);
  perform set_config('role', 'postgres', true);
  select count(*) into v_n from public.user_memories where id = v_mem_own and deleted_at is not null;
  perform set_config('role', 'authenticated', true);
  v_report := v_report || case when v_ok and v_n = 1
    then E'PASS: forget_memory soft-deletes the caller''s own row\n'
    else format(E'FAIL: ok=%s soft-deleted=%s\n', v_ok, v_n) end;

  v_ok := public.forget_memory(v_mem_own);
  v_report := v_report || case when v_ok = false
    then E'PASS: forgetting an already-forgotten memory returns false\n'
    else E'FAIL: second forget returned true\n' end;

  -- ===== delete_chat_session: the nine reference assertions =====
  -- fixtures for the delete: a memory and a turn on v_s1 (memory v_mem_own
  -- already lives there).
  perform set_config('role', 'postgres', true);
  insert into public.chat_turns (session_id, user_id, client_turn_id)
  values (v_s1, v_user, 'del-turn');
  perform set_config('role', 'authenticated', true);

  -- D1: messages exist before the delete.
  select count(*) into v_n from public.chat_messages where session_id = v_s1;
  v_report := v_report || case when v_n > 0
    then E'PASS: the session under test has messages to lose\n'
    else E'FAIL: nothing in the session, so the delete proves nothing\n' end;

  -- D2: someone else's session is refused by name.
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_other, 'role', 'authenticated')::text, true);
  begin
    perform public.delete_chat_session(v_s1);
    v_report := v_report || E'FAIL: another account deleted this session\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'not_your_session'
      then E'PASS: another account is refused by name (not_your_session)\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_user, 'role', 'authenticated')::text, true);

  -- D3: the refused call left the session alone.
  select count(*) into v_n from public.chat_sessions where id = v_s1;
  v_report := v_report || case when v_n = 1
    then E'PASS: the refused call left the session alone\n'
    else E'FAIL: the session is gone after a refused call\n' end;

  -- D4: nonexistent session is an error.
  begin
    perform public.delete_chat_session('00000000-0000-0000-0000-000000000000'::uuid);
    v_report := v_report || E'FAIL: deleting a nonexistent session succeeded\n';
  exception when others then
    get stacked diagnostics v_err = message_text;
    v_report := v_report || case when v_err = 'session_not_found'
      then E'PASS: a nonexistent session is refused (session_not_found)\n'
      else format(E'FAIL: wrong error %s\n', v_err) end;
  end;

  -- D5-D8: the owner's delete takes the thread and everything on it.
  perform public.delete_chat_session(v_s1);
  select count(*) into v_n from public.chat_sessions where id = v_s1;
  v_report := v_report || case when v_n = 0
    then E'PASS: the session is gone\n' else E'FAIL: the session survived\n' end;
  select count(*) into v_n from public.chat_messages where session_id = v_s1;
  v_report := v_report || case when v_n = 0
    then E'PASS: its messages are gone\n' else format(E'FAIL: %s messages left behind\n', v_n) end;
  perform set_config('role', 'postgres', true);
  select count(*) into v_n from public.user_memories where session_id = v_s1;
  v_report := v_report || case when v_n = 0
    then E'PASS: what the character remembered from it is gone\n'
    else format(E'FAIL: %s memories left behind\n', v_n) end;
  select count(*) into v_n from public.chat_turns where session_id = v_s1;
  v_report := v_report || case when v_n = 0
    then E'PASS: its turns are gone\n' else format(E'FAIL: %s turns left behind\n', v_n) end;

  -- Other account's memory and other session survive.
  select count(*) into v_n from public.user_memories where id = v_mem_other;
  v_report := v_report || case when v_n = 1
    then E'PASS: another account''s memory was not touched\n'
    else E'FAIL: another account''s memory was deleted\n' end;

  -- D9: state is not involved; every session is still a legal state.
  select string_agg(distinct state, ',') into v_state from public.chat_sessions;
  v_report := v_report || case when v_state is null or v_state ~ '^(active|archived)(,(active|archived))*$'
    then E'PASS: every session state is still a legal one\n'
    else format(E'FAIL: found state(s): %s\n', v_state) end;

  raise exception '%', v_report;
end $$;
