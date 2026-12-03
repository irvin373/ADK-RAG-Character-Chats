-- Account and conversation deletion leave no user data behind (spec AC6,
-- C13, V7; ruling R17).
--
-- Part 1: delete_chat_session removes that session's ai_generations rows.
-- Part 2: deleting the auth.users row as postgres removes every row of that
-- user. The table list is discovered from the catalog (every public table
-- with a foreign key to auth.users), so a future user-data table is covered
-- without editing this file; ai_generations is also checked by content.
--
-- Self-rolling-back: the report is raised as the exception message.
--   supabase db query --local -f supabase/tests/account-cascade-check.sql

do $$
declare
  v_report text := E'\nACCOUNT CASCADE CHECK\n';
  v_user uuid := 'c4c4c4c4-0000-4000-8000-00000000ca5c';
  v_story bigint;
  v_version uuid;
  v_char uuid;
  v_scen uuid;
  v_sess uuid;
  v_sess2 uuid;
  v_turn uuid;
  v_turn2 uuid;
  v_umsg uuid;
  v_amsg uuid;
  v_n integer;
  v_tables integer := 0;
  v_found text[] := '{}';
  r record;
begin
  -- Fixtures (postgres). All of it rolls back.
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_user, '00000000-0000-0000-0000-000000000000', 'authenticated',
          'authenticated', 'cascade@test.invalid')
  on conflict (id) do nothing;
  insert into public.stories (slug, title) values ('__casc_story__', 'Cascade Story')
  returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__casc__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__casc_char__', 'Cascade Character', true) returning id into v_char;
  insert into public.chat_scenarios (version_id, character_id, slug, title, active)
  values (v_version, v_char, '__casc_scen__', 'Cascade Scenario', true) returning id into v_scen;

  -- Session 1: kept until the account is deleted.
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_user, v_char, v_version) returning id into v_sess;
  insert into public.chat_turns (session_id, user_id, client_turn_id, status)
  values (v_sess, v_user, 'casc-1', 'completed') returning id into v_turn;
  insert into public.chat_messages (session_id, turn_id, user_id, role, raw_text)
  values (v_sess, v_turn, v_user, 'user', '__casc_user_text__') returning id into v_umsg;
  insert into public.chat_messages (session_id, turn_id, user_id, role, raw_text)
  values (v_sess, v_turn, v_user, 'assistant', '__casc_reply__') returning id into v_amsg;
  insert into public.user_memories (user_id, character_id, session_id, memory_kind, content)
  values (v_user, v_char, v_sess, 'fact', '__casc_memory__');
  insert into public.relationship_states (user_id, character_id, scenario_id, trust)
  values (v_user, v_char, v_scen, 5);
  insert into public.user_notes (user_id, body, expires_at)
  values (v_user, '__casc_note__', now() + interval '1 day');
  insert into public.message_reports (reporter_id, message_id, session_id, reason)
  values (v_user, v_amsg, v_sess, '__casc_report__');
  insert into public.chat_image_reviews (user_id, session_id, verdict, attachment_path)
  values (v_user, v_sess, 'allowed', v_user || '/' || v_sess || '/a.jpg');
  perform public.log_generation(
    p_kind => 'chat', p_character_id => v_char, p_session_id => v_sess,
    p_turn_id => v_turn, p_input => '__casc_gen_account__', p_output => 'out',
    p_user_id => v_user);
  select count(*) into v_n from public.ai_generations where input = '__casc_gen_account__';
  v_report := v_report || case when v_n = 1
    then E'PASS: fixture generation logged through log_generation\n'
    else format(E'FAIL: %s fixture generations logged\n', v_n) end;

  -- Session 2: deleted through delete_chat_session.
  insert into public.chat_sessions (user_id, character_id, scenario_id, version_id)
  values (v_user, v_char, v_scen, v_version) returning id into v_sess2;
  insert into public.chat_turns (session_id, user_id, client_turn_id, status)
  values (v_sess2, v_user, 'casc-2', 'completed') returning id into v_turn2;
  insert into public.chat_messages (session_id, turn_id, user_id, role, raw_text)
  values (v_sess2, v_turn2, v_user, 'user', '__casc_user_text_2__');
  perform public.log_generation(
    p_kind => 'chat', p_character_id => v_char, p_session_id => v_sess2,
    p_turn_id => v_turn2, p_input => '__casc_gen_session__', p_output => 'out',
    p_user_id => v_user);

  -- Part 1: delete_chat_session as the owner.
  perform set_config('role', 'authenticated', true);
  perform set_config('request.jwt.claims',
    json_build_object('sub', v_user, 'role', 'authenticated')::text, true);
  perform public.delete_chat_session(v_sess2);
  perform set_config('role', 'postgres', true);
  select count(*) into v_n from public.ai_generations
   where session_id = v_sess2 or turn_id = v_turn2 or input = '__casc_gen_session__';
  v_report := v_report || case when v_n = 0
    then E'PASS: delete_chat_session removes that session''s ai_generations rows\n'
    else format(E'FAIL: %s ai_generations rows survive delete_chat_session\n', v_n) end;
  select count(*) into v_n from public.ai_generations where input = '__casc_gen_account__';
  v_report := v_report || case when v_n = 1
    then E'PASS: delete_chat_session leaves other sessions'' generations\n'
    else format(E'FAIL: other session generations = %s\n', v_n) end;

  -- Part 2: delete the account.
  delete from auth.users where id = v_user;

  -- Every public table with a column referencing auth.users holds zero rows
  -- for the deleted user.
  for r in
    select c.conrelid::regclass::text as tbl, a.attname as col
      from pg_constraint c
      join pg_attribute a on a.attrelid = c.conrelid and a.attnum = c.conkey[1]
     where c.contype = 'f'
       and c.confrelid = 'auth.users'::regclass
       and c.connamespace = 'public'::regnamespace
       and array_length(c.conkey, 1) = 1
     order by 1, 2
  loop
    v_tables := v_tables + 1;
    v_found := v_found || r.tbl;
    execute format('select count(*) from %s where %I = $1', r.tbl, r.col)
      into v_n using v_user;
    v_report := v_report || case when v_n = 0
      then format(E'PASS: %s.%s has no rows for the deleted user\n', r.tbl, r.col)
      else format(E'FAIL: %s.%s keeps %s rows for the deleted user\n', r.tbl, r.col, v_n) end;
  end loop;

  -- The discovered set covers every table named by the spec.
  for r in
    select unnest(array[
      'chat_sessions', 'chat_turns', 'chat_messages', 'user_memories',
      'relationship_states', 'user_notes', 'message_reports',
      'chat_image_reviews', 'ai_generations']) as tbl
  loop
    v_report := v_report || case when r.tbl = any (v_found)
      then format(E'PASS: %s references auth.users and is audited\n', r.tbl)
      else format(E'FAIL: %s has no foreign key to auth.users\n', r.tbl) end;
  end loop;

  -- Content check, independent of the user_id column.
  select count(*) into v_n from public.ai_generations
   where session_id = v_sess or turn_id = v_turn or input like '__casc_gen_%';
  v_report := v_report || case when v_n = 0
    then E'PASS: no ai_generations row keeps the deleted user''s text\n'
    else format(E'FAIL: %s ai_generations rows keep the deleted user''s text\n', v_n) end;
  select count(*) into v_n from public.chat_messages where raw_text like '__casc_%';
  v_report := v_report || case when v_n = 0
    then E'PASS: no chat_messages row keeps the deleted user''s text\n'
    else format(E'FAIL: %s chat_messages rows survive\n', v_n) end;

  raise exception '%', v_report;
end $$;
