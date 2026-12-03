-- Message reports (spec C16): insert-only for the owner of the session, no
-- client read path (service-role read). Self-rolling-back; the report is
-- raised as the exception message.

do $$
declare
  v_report text := E'\nREPORTS CHECK\n';
  v_a uuid := '88888888-8888-8888-8888-888888888881';
  v_b uuid := '88888888-8888-8888-8888-888888888882';
  v_story bigint;
  v_version uuid;
  v_char uuid;
  v_sa uuid; v_sb uuid;
  v_ma uuid; v_mb uuid;
  v_count integer;
  v_state text;
  v_total integer;
begin
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_a, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'r-a@test.invalid'),
         (v_b, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'r-b@test.invalid');
  insert into public.stories (slug, title) values ('__reports_story__', 'Reports Story')
  returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__reports__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__r_c1__', 'Reporter Target', true) returning id into v_char;
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_a, v_char, v_version) returning id into v_sa;
  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_b, v_char, v_version) returning id into v_sb;
  insert into public.chat_messages (session_id, user_id, role, raw_text)
  values (v_sa, v_a, 'assistant', 'reply a') returning id into v_ma;
  insert into public.chat_messages (session_id, user_id, role, raw_text)
  values (v_sb, v_b, 'assistant', 'reply b') returning id into v_mb;

  perform set_config('request.jwt.claims', json_build_object('sub', v_a::text)::text, true);
  perform set_config('role', 'authenticated', true);

  -- 1. Own report for a message in own session is accepted (plain insert,
  --    no RETURNING: there is no select policy).
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_ma, v_sa, 'it said something wrong');
    v_report := v_report || E'PASS owner can report a message in their own session\n';
  exception when others then
    v_report := v_report || E'FAIL own report refused: ' || sqlerrm || E'\n';
  end;

  -- 2. Another user's session/message is refused.
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_mb, v_sb, 'not mine');
    v_report := v_report || E'FAIL report on another user''s session accepted\n';
  exception when others then
    get stacked diagnostics v_state = returned_sqlstate;
    v_report := v_report || case when v_state = '42501'
      then E'PASS report on another user''s session refused (42501)\n'
      else E'FAIL wrong sqlstate ' || v_state || E' for foreign session\n' end;
  end;

  -- 3. Own session but a message from a different session is refused.
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_mb, v_sa, 'arbitrary message id');
    v_report := v_report || E'FAIL message outside the session accepted\n';
  exception when others then
    get stacked diagnostics v_state = returned_sqlstate;
    v_report := v_report || case when v_state = '42501'
      then E'PASS message not in that session refused (42501)\n'
      else E'FAIL wrong sqlstate ' || v_state || E' for foreign message\n' end;
  end;

  -- 4. reporter_id must be the caller.
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_b, v_ma, v_sa, 'spoofed reporter');
    v_report := v_report || E'FAIL spoofed reporter_id accepted\n';
  exception when others then
    get stacked diagnostics v_state = returned_sqlstate;
    v_report := v_report || case when v_state = '42501'
      then E'PASS reporter_id other than the caller refused (42501)\n'
      else E'FAIL wrong sqlstate ' || v_state || E' for spoofed reporter\n' end;
  end;

  -- 5. Reason bounds: 500 ok, 501 and empty refused.
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_ma, v_sa, repeat('x', 500));
    v_report := v_report || E'PASS a 500-character reason is accepted\n';
  exception when others then
    v_report := v_report || E'FAIL a 500-character reason was refused: ' || sqlerrm || E'\n';
  end;
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_ma, v_sa, repeat('x', 501));
    v_report := v_report || E'FAIL a 501-character reason was accepted\n';
  exception when others then
    get stacked diagnostics v_state = returned_sqlstate;
    v_report := v_report || case when v_state = '23514'
      then E'PASS a 501-character reason is refused (23514)\n'
      else E'FAIL wrong sqlstate ' || v_state || E' for overlong reason\n' end;
  end;
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_ma, v_sa, '');
    v_report := v_report || E'FAIL an empty reason was accepted\n';
  exception when others then
    get stacked diagnostics v_state = returned_sqlstate;
    v_report := v_report || case when v_state = '23514'
      then E'PASS an empty reason is refused (23514)\n'
      else E'FAIL wrong sqlstate ' || v_state || E' for empty reason\n' end;
  end;

  -- 6. No client read path: the reporter gets 0 rows (or is denied outright).
  begin
    select count(*) into v_count from public.message_reports;
    v_report := v_report || case when v_count = 0
      then E'PASS reporter select returns 0 rows\n'
      else E'FAIL reporter select returned ' || v_count || E' rows\n' end;
  exception when insufficient_privilege then
    v_report := v_report || E'PASS reporter select returns 0 rows (denied outright)\n';
  end;

  -- 7. No update or delete path for the reporter.
  begin
    update public.message_reports set reason = 'edited' where reporter_id = v_a;
    get diagnostics v_count = row_count;
    v_report := v_report || case when v_count = 0
      then E'PASS reporter update touches 0 rows\n'
      else E'FAIL reporter updated ' || v_count || E' rows\n' end;
  exception when insufficient_privilege then
    v_report := v_report || E'PASS reporter update denied\n';
  end;
  begin
    delete from public.message_reports where reporter_id = v_a;
    get diagnostics v_count = row_count;
    v_report := v_report || case when v_count = 0
      then E'PASS reporter delete touches 0 rows\n'
      else E'FAIL reporter deleted ' || v_count || E' rows\n' end;
  exception when insufficient_privilege then
    v_report := v_report || E'PASS reporter delete denied\n';
  end;

  -- 8. Another user cannot read it either.
  perform set_config('request.jwt.claims', json_build_object('sub', v_b::text)::text, true);
  begin
    select count(*) into v_count from public.message_reports;
    v_report := v_report || case when v_count = 0
      then E'PASS other user select returns 0 rows\n'
      else E'FAIL other user saw ' || v_count || E' rows\n' end;
  exception when insufficient_privilege then
    v_report := v_report || E'PASS other user select returns 0 rows (denied outright)\n';
  end;

  -- 9. Anon cannot insert.
  perform set_config('role', 'anon', true);
  perform set_config('request.jwt.claims', '', true);
  begin
    insert into public.message_reports (reporter_id, message_id, session_id, reason)
    values (v_a, v_ma, v_sa, 'anon report');
    v_report := v_report || E'FAIL anon insert accepted\n';
  exception when others then
    get stacked diagnostics v_state = returned_sqlstate;
    v_report := v_report || case when v_state = '42501'
      then E'PASS anon insert refused (42501)\n'
      else E'FAIL wrong sqlstate ' || v_state || E' for anon insert\n' end;
  end;

  -- 10. The accepted rows really exist (so the 0-row reads above are not vacuous)
  --     and nothing refused leaked in.
  perform set_config('role', 'postgres', true);
  select count(*) into v_total from public.message_reports where reporter_id = v_a;
  v_report := v_report || case when v_total = 2
    then E'PASS exactly the two accepted reports are stored\n'
    else E'FAIL ' || v_total || E' reports stored, expected 2\n' end;
  select count(*) into v_total from public.message_reports where reporter_id = v_b;
  v_report := v_report || case when v_total = 0
    then E'PASS no report stored for the spoofed reporter\n'
    else E'FAIL spoofed reporter has ' || v_total || E' rows\n' end;

  -- 11. Cascade: deleting the message removes its reports.
  delete from public.chat_messages where id = v_ma;
  select count(*) into v_total from public.message_reports where message_id = v_ma;
  v_report := v_report || case when v_total = 0
    then E'PASS deleting the message cascades to its reports\n'
    else E'FAIL reports survived message deletion\n' end;

  raise exception '%', v_report;
exception when others then
  if sqlerrm like E'%REPORTS CHECK%' then raise; end if;
  raise exception E'%\nFAIL: unexpected error: %', v_report, sqlerrm;
end $$;
