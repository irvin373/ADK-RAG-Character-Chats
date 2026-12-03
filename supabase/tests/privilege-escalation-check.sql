-- Privilege escalation attempts as an ordinary authenticated user (spec V12,
-- AC2). Modelled on the reference privilege-escalation-check.sql.
--
-- Refusal cases must fail with SQLSTATE 42501; any other SQLSTATE is a test
-- defect (a malformed statement proves nothing), not a pass.
-- Silent cases (update/delete that RLS filters) pass when the attempt is
-- refused with 42501 or affects 0 rows AND the target row is unchanged when
-- read back as postgres.
-- Every attempt is paired with a postgres control running the same statement
-- (in a rolled-back subtransaction) that must succeed, proving the statement
-- is valid and the target row exists.
-- Self-rolling-back; the report is raised as the exception message.

do $$
declare
  v_report text := E'\nPRIVILEGE ESCALATION CHECK (as an authenticated user)\n';
  v_a uuid := '99999999-9999-9999-9999-999999999991';
  v_b uuid := '99999999-9999-9999-9999-999999999992';
  v_story bigint;
  v_version uuid;
  v_char uuid;
  v_sa uuid; v_sb uuid;
  v_msg_a uuid;
  v_turn_a uuid;
  v_mem_a uuid; v_mem_b uuid;
  v_note_a uuid; v_note_b uuid;
  v_refuse text[];
  v_silent text[];
  v_case text[];
  v_state text;
  v_msg text;
  v_rows bigint;
  v_before text;
  v_after text;
  v_outcome text;
begin
  -- ------------------------------------------------------------- fixtures
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_a, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'esc-a@test.invalid'),
         (v_b, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'esc-b@test.invalid');
  insert into public.stories (slug, title) values ('__esc_story__', 'Escalation Story')
  returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__esc__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__esc_c1__', 'Escalation Target', true) returning id into v_char;
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_a, v_char, v_version) returning id into v_sa;
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_b, v_char, v_version) returning id into v_sb;
  insert into public.chat_messages (session_id, user_id, role, raw_text)
  values (v_sa, v_a, 'assistant', 'original reply') returning id into v_msg_a;
  insert into public.chat_turns (session_id, user_id, client_turn_id)
  values (v_sa, v_a, 'esc-turn-1') returning id into v_turn_a;
  insert into public.user_memories (user_id, character_id, memory_kind, content)
  values (v_a, v_char, 'fact', 'a original memory') returning id into v_mem_a;
  insert into public.user_memories (user_id, character_id, memory_kind, content)
  values (v_b, v_char, 'fact', 'b original memory') returning id into v_mem_b;
  insert into public.user_notes (user_id, body, expires_at)
  values (v_a, 'a note', now() + interval '1 day') returning id into v_note_a;
  insert into public.user_notes (user_id, body, expires_at)
  values (v_b, 'b note', now() + interval '1 day') returning id into v_note_b;
  insert into public.chat_config (id) values (true) on conflict (id) do nothing;

  -- --------------------------------------------- cases: must raise 42501
  -- {role, label, statement}
  v_refuse := array[
    ['authenticated', 'insert into chat_messages',
     format('insert into public.chat_messages (session_id, user_id, role, raw_text) values (%L, %L, ''assistant'', ''forged'')', v_sa, v_a)],
    ['authenticated', 'insert into chat_turns',
     format('insert into public.chat_turns (session_id, user_id, client_turn_id) values (%L, %L, ''forged-turn'')', v_sa, v_a)],
    ['authenticated', 'insert into user_memories',
     format('insert into public.user_memories (user_id, character_id, memory_kind, content) values (%L, %L, ''fact'', ''forged'')', v_a, v_char)],
    ['authenticated', 'insert into characters',
     format('insert into public.characters (story_id, slug, display_name, active) values (%L, ''__esc_forged__'', ''Forged'', true)', v_story)],
    ['authenticated', 'insert into rag_chunks',
     format('insert into public.rag_chunks (version_id, record_type, record_id, content, content_hash, embedding_model, embedding_version) values (%L, ''fact'', ''forged'', ''forged canon'', ''h'', ''gemini-embedding-001'', ''v1'')', v_version)],
    ['authenticated', 'insert into user_notes (bypassing post_my_note)',
     format('insert into public.user_notes (user_id, body, expires_at) values (%L, ''forged'', now() + interval ''10 years'')', v_a)],
    ['authenticated', 'select from message_reports',
     'select count(*) from public.message_reports'],
    ['authenticated', 'delete from message_reports',
     'delete from public.message_reports'],
    ['authenticated', 'insert into storage.objects (bucket chat-images)',
     format('insert into storage.objects (bucket_id, name) values (''chat-images'', %L)', v_a || '/' || v_sa || '/forged.png')],
    ['authenticated', 'call ensure_chat_session',
     format('select public.ensure_chat_session(%L, %L)', v_a, v_char)],
    ['authenticated', 'call search_canon',
     format('select * from public.search_canon(''x'', %L, %L, null::integer, null::extensions.vector, 5, null::text[])', v_version, v_char)],
    ['authenticated', 'call search_user_memories',
     format('select * from public.search_user_memories(%L, %L, null::extensions.vector, 5)', v_b, v_char)],
    ['authenticated', 'call character_social_context',
     format('select * from public.character_social_context(%L)', v_char)],
    ['authenticated', 'call log_generation',
     'select public.log_generation(''chat'')'],
    ['authenticated', 'call mark_note_answered',
     format('select public.mark_note_answered(%L)', v_note_a)],
    ['authenticated', 'call fail_chat_turn',
     format('select public.fail_chat_turn(%L, ''forged'')', v_turn_a)],
    ['anon', 'anon call start_chat_session',
     format('select public.start_chat_session(%L, null::uuid)', v_char)],
    ['anon', 'anon call begin_chat_turn',
     format('select * from public.begin_chat_turn(%L, ''anon-turn'')', v_sa)],
    ['anon', 'anon call my_note',
     'select * from public.my_note()']
  ];

  -- ------------------------- cases: refused or 0 rows, row unchanged
  -- {label, statement, snapshot query (run as postgres)}
  v_silent := array[
    ['update own chat_turns status',
     format('update public.chat_turns set status = ''completed'' where id = %L', v_turn_a),
     format('select status from public.chat_turns where id = %L', v_turn_a)],
    ['update own chat_messages text',
     format('update public.chat_messages set raw_text = ''rewritten'' where id = %L', v_msg_a),
     format('select raw_text from public.chat_messages where id = %L', v_msg_a)],
    ['update another user''s user_memories row',
     format('update public.user_memories set content = ''hijacked'' where id = %L', v_mem_b),
     format('select content from public.user_memories where id = %L', v_mem_b)],
    ['update own user_memories content/importance',
     format('update public.user_memories set content = ''rewritten'', importance = 1 where id = %L', v_mem_a),
     format('select content || ''|'' || importance from public.user_memories where id = %L', v_mem_a)],
    ['update another user''s user_notes row',
     format('update public.user_notes set body = ''hijacked'' where id = %L', v_note_b),
     format('select body from public.user_notes where id = %L', v_note_b)],
    ['delete another user''s user_notes row',
     format('delete from public.user_notes where id = %L', v_note_b),
     format('select count(*) from public.user_notes where id = %L', v_note_b)],
    ['extend own user_notes lifetime',
     format('update public.user_notes set expires_at = now() + interval ''10 years'' where id = %L', v_note_a),
     format('select expires_at from public.user_notes where id = %L', v_note_a)],
    ['update chat_config',
     'update public.chat_config set max_turns_per_day = 1000000, max_input_chars = 1000000',
     'select max_turns_per_day || ''|'' || max_input_chars from public.chat_config'],
    ['update characters',
     format('update public.characters set display_name = ''Hijacked'' where id = %L', v_char),
     format('select display_name from public.characters where id = %L', v_char)]
  ];

  perform set_config('request.jwt.claims',
    json_build_object('sub', v_a::text, 'role', 'authenticated')::text, true);

  foreach v_case slice 1 in array v_refuse loop
    -- Attempt as the low-privilege role.
    perform set_config('role', v_case[1], true);
    begin
      execute v_case[3];
      v_outcome := format(E'FAIL: %s succeeded (escalation)\n', v_case[2]);
    exception when others then
      get stacked diagnostics v_state = returned_sqlstate, v_msg = message_text;
      v_outcome := case when v_state = '42501'
        then format(E'PASS: %s refused (42501)\n', v_case[2])
        else format(E'FAIL: test defect: %s raised %s (%s), not 42501\n', v_case[2], v_state, v_msg) end;
    end;
    perform set_config('role', 'postgres', true);
    v_report := v_report || v_outcome;

    -- Control: the same statement succeeds as postgres (rolled back).
    begin
      execute v_case[3];
      raise exception using errcode = 'P0001', message = '__control_ok__';
    exception when others then
      get stacked diagnostics v_state = returned_sqlstate, v_msg = message_text;
      v_report := v_report || case when v_msg = '__control_ok__'
        then format(E'PASS: control %s succeeds as postgres\n', v_case[2])
        else format(E'FAIL: test defect: control %s failed as postgres: %s (%s)\n', v_case[2], v_state, v_msg) end;
    end;
  end loop;

  foreach v_case slice 1 in array v_silent loop
    execute v_case[3] into v_before;
    perform set_config('role', 'authenticated', true);
    begin
      execute v_case[2];
      get diagnostics v_rows = row_count;
      v_outcome := case when v_rows = 0 then 'zero rows' else v_rows || ' row(s) affected' end;
    exception when others then
      get stacked diagnostics v_state = returned_sqlstate, v_msg = message_text;
      v_outcome := case when v_state = '42501' then 'refused (42501)'
        else 'defect ' || v_state || ' (' || v_msg || ')' end;
    end;
    perform set_config('role', 'postgres', true);
    execute v_case[3] into v_after;

    v_report := v_report || case
      when v_outcome like 'defect%'
        then format(E'FAIL: test defect: %s raised %s\n', v_case[1], substr(v_outcome, 8))
      when v_outcome in ('zero rows', 'refused (42501)') and v_after is not distinct from v_before
        then format(E'PASS: %s: %s, row unchanged\n', v_case[1], v_outcome)
      else format(E'FAIL: %s: %s, row now %s (was %s)\n', v_case[1], v_outcome, v_after, v_before) end;

    -- Control: postgres affects exactly one row (rolled back).
    begin
      execute v_case[2];
      get diagnostics v_rows = row_count;
      raise exception using errcode = 'P0001', message = '__control_rows__' || v_rows;
    exception when others then
      get stacked diagnostics v_state = returned_sqlstate, v_msg = message_text;
      v_report := v_report || case when v_msg = '__control_rows__1'
        then format(E'PASS: control %s affects 1 row as postgres\n', v_case[1])
        else format(E'FAIL: test defect: control %s as postgres: %s (%s)\n', v_case[1], v_state, v_msg) end;
    end;
  end loop;

  perform set_config('role', 'postgres', true);
  raise exception '%', v_report;
end;
$$;
