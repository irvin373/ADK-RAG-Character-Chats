-- Notes: "Your note" (user_notes), character notes visibility, social events
-- lockdown, note_quote, grants. Ported from the reference user-notes-check
-- (all assertions kept except the removed-object ones; see task-7-report.md)
-- plus the V9/C11 visibility rule and privilege audits.
-- Self-rolling-back: the report is raised as the exception message.

do $$
declare
  v_report text := E'\nNOTES CHECK\n';
  v_uid uuid := '77777777-7777-7777-7777-777777777771';
  v_other uuid := '77777777-7777-7777-7777-777777777772';
  v_nochat uuid := '77777777-7777-7777-7777-777777777773';
  v_story bigint;
  v_version uuid;
  v_c1 uuid; v_c2 uuid; v_c3 uuid;
  v_ev uuid;
  v_sess uuid; v_sess2 uuid;
  v_id uuid; v_other_note uuid;
  v_count integer;
  v_claimed boolean;
  v_raised text;
  v_tone text;
  v_acl text;
  v_msg uuid;
begin
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_uid, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'n-a@test.invalid'),
         (v_other, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'n-b@test.invalid'),
         (v_nochat, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'n-c@test.invalid');
  insert into public.stories (slug, title) values ('__notes_story__', 'Notes Story')
  returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__notes__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__n_c1__', 'Talked To', true) returning id into v_c1;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__n_c2__', 'Never Talked To', true) returning id into v_c2;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__n_c3__', 'Inactive', false) returning id into v_c3;

  insert into public.social_events (story_id, summary, tone)
  values (v_story, 'secret incident summary', 'petty') returning id into v_ev;
  insert into public.social_event_participants (event_id, character_id, role, knows, hiding, stance)
  values (v_ev, v_c1, 'involved', 'k', 'hidden thing', 's');

  insert into public.character_notes (character_id, kind, body, event_id)
  values (v_c1, 'text', 'note from c1', v_ev);
  insert into public.character_notes (character_id, kind, body)
  values (v_c2, 'text', 'note from c2');
  insert into public.character_notes (character_id, kind, body)
  values (v_c3, 'text', 'note from inactive');
  -- an expired note for c1 must not shadow or add
  insert into public.character_notes (character_id, kind, body, expires_at)
  values (v_c1, 'text', 'expired c1 note', now() - interval '1 hour');

  insert into public.chat_sessions (user_id, character_id, version_id)
  values (v_uid, v_c1, v_version) returning id into v_sess;
  -- a second (archived) session for the same character must not duplicate the note
  insert into public.chat_sessions (user_id, character_id, version_id, state)
  values (v_uid, v_c1, v_version, 'archived') returning id into v_sess2;

  insert into public.user_notes (user_id, body, expires_at)
  values (v_other, 'other person note', now() + interval '1 hour')
  returning id into v_other_note;

  perform set_config('request.jwt.claims', json_build_object('sub', v_uid::text)::text, true);
  perform set_config('role', 'authenticated', true);

  -- 1. Posting a note returns one, and my_note finds it.
  v_id := public.post_my_note('rewatching ep 3 again');
  select count(*) into v_count from public.my_note();
  v_report := v_report || case when v_count = 1
    then E'PASS post_my_note stores a note my_note can read\n'
    else E'FAIL my_note returned ' || v_count || E' rows\n' end;

  -- 2. Posting again replaces it rather than adding a second live one.
  perform public.post_my_note('ok but why is he like that');
  select count(*) into v_count
    from public.user_notes where user_id = v_uid and expires_at > now();
  v_report := v_report || case when v_count = 1
    then E'PASS a second note replaces the first, never stacks\n'
    else E'FAIL ' || v_count || E' live notes after posting twice\n' end;
  select count(*) into v_count from public.my_note() where body = 'ok but why is he like that';
  v_report := v_report || case when v_count = 1
    then E'PASS my_note returns the replacement body\n'
    else E'FAIL my_note did not return the replacement\n' end;

  -- 3. The cap is enforced server-side.
  begin
    perform public.post_my_note(repeat('x', 101));
    v_report := v_report || E'FAIL a 101-character note was accepted\n';
  exception when others then
    v_report := v_report || E'PASS a note over 100 characters is refused\n';
  end;
  begin
    perform public.post_my_note(repeat('x', 100));
    v_report := v_report || E'PASS exactly 100 characters accepted\n';
  exception when others then
    v_report := v_report || E'FAIL a 100-character note was refused\n';
  end;
  begin
    perform public.post_my_note('   ');
    v_report := v_report || E'FAIL a blank note was accepted\n';
  exception when others then
    v_report := v_report || E'PASS a blank note is refused\n';
  end;

  -- 4. One round of replies per note: claiming is service-role only.
  select id into v_id from public.user_notes
   where user_id = v_uid and expires_at > now() limit 1;
  begin
    perform public.mark_note_answered(v_id);
    v_report := v_report || E'FAIL authenticated could call mark_note_answered\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS mark_note_answered is refused to authenticated (42501)\n';
  end;
  perform set_config('role', 'service_role', true);
  v_claimed := public.mark_note_answered(v_id);
  v_report := v_report || case when v_claimed
    then E'PASS mark_note_answered claims an unanswered note\n'
    else E'FAIL the first claim was refused\n' end;
  v_claimed := public.mark_note_answered(v_id);
  v_report := v_report || case when not v_claimed
    then E'PASS a second claim on the same note is refused\n'
    else E'FAIL one note could be answered twice\n' end;
  perform set_config('role', 'authenticated', true);
  select count(*) into v_count from public.my_note() where answered;
  v_report := v_report || case when v_count = 1
    then E'PASS my_note reports the note as answered\n'
    else E'FAIL my_note does not show answered\n' end;

  -- 5. Another account's note exists (fixture) but is invisible.
  select count(*) into v_count from public.user_notes where user_id = v_other;
  v_report := v_report || case when v_count = 0
    then E'PASS another account''s notes are not readable\n'
    else E'FAIL saw ' || v_count || E' of another account''s notes\n' end;
  begin
    update public.user_notes set body = 'hacked' where id = v_other_note;
    get diagnostics v_count = row_count;
    v_report := v_report || case when v_count = 0
      then E'PASS a client cannot update another account''s note\n'
      else E'FAIL a client updated another account''s note\n' end;
  exception when insufficient_privilege then
    v_report := v_report || E'PASS a client cannot update another account''s note\n';
  end;

  -- 6. ensure_chat_session (takes a user id) stays closed to clients.
  begin
    perform public.ensure_chat_session(v_other, v_c1);
    v_report := v_report || E'FAIL authenticated could call ensure_chat_session\n';
  exception
    when insufficient_privilege then
      v_report := v_report || E'PASS ensure_chat_session is refused to authenticated\n';
    when others then
      get stacked diagnostics v_raised = returned_sqlstate;
      v_report := v_report || E'FAIL ensure_chat_session failed with ' || v_raised || E' rather than 42501\n';
  end;

  -- 7. note_quote: column exists; either side's message may carry it.
  perform set_config('role', 'postgres', true);
  if exists (select 1 from pg_constraint
              where conrelid = 'public.chat_messages'::regclass
                and conname = 'chat_messages_note_quote_user_only') then
    v_report := v_report || E'FAIL note_quote is still restricted to user messages\n';
  else
    v_report := v_report || E'PASS no user-only constraint on note_quote\n';
  end if;
  begin
    insert into public.chat_messages (session_id, user_id, role, raw_text, note_quote)
    values (v_sess, v_uid, 'assistant', 'replying to your note', 'ok but why is he like that')
    returning id into v_msg;
    insert into public.chat_messages (session_id, user_id, role, raw_text, note_quote)
    values (v_sess, v_uid, 'user', 'replying to theirs', 'note from c1');
    select count(*) into v_count from public.chat_messages
     where session_id = v_sess and note_quote is not null;
    v_report := v_report || case when v_count = 2
      then E'PASS user and assistant messages both store a note quote\n'
      else E'FAIL note quotes not stored on both sides\n' end;
  exception when others then
    v_report := v_report || format(E'FAIL inserting a quoted message failed (%s)\n', sqlerrm);
  end;
  perform set_config('role', 'authenticated', true);

  -- 8. live_character_notes: only characters the caller has a session with.
  select count(*) into v_count from public.live_character_notes();
  v_report := v_report || case when v_count = 1
    then E'PASS a player who has chatted sees only those characters'' notes (one row despite two sessions)\n'
    else E'FAIL player with sessions saw ' || v_count || E' notes, expected 1\n' end;
  select count(*) into v_count from public.live_character_notes()
   where character_id = v_c1 and body = 'note from c1';
  v_report := v_report || case when v_count = 1
    then E'PASS the note shown is the character''s live note (expired one ignored)\n'
    else E'FAIL wrong note returned for the talked-to character\n' end;
  select count(*) into v_count from public.live_character_notes()
   where character_id in (v_c2, v_c3);
  v_report := v_report || case when v_count = 0
    then E'PASS a character never talked to (or inactive) shows no note\n'
    else E'FAIL saw a note of a character never talked to\n' end;
  select tone into v_tone from public.live_character_notes() where character_id = v_c1;
  v_report := v_report || case when v_tone = 'petty'
    then E'PASS live_character_notes exposes the incident tone\n'
    else E'FAIL tone was ' || coalesce(v_tone, 'null') || E', expected petty\n' end;

  -- Direct table reads must not bypass the visibility rule, even for a user
  -- who does have a session with the character.
  select count(*) into v_count from public.character_notes;
  v_report := v_report || case when v_count = 0
    then E'PASS authenticated direct select on character_notes returns 0 rows (user with a session)\n'
    else E'FAIL authenticated read ' || v_count || E' character_notes rows directly\n' end;

  perform set_config('request.jwt.claims', json_build_object('sub', v_nochat::text)::text, true);
  select count(*) into v_count from public.character_notes;
  v_report := v_report || case when v_count = 0
    then E'PASS authenticated direct select on character_notes returns 0 rows (user with no session)\n'
    else E'FAIL user with no session read ' || v_count || E' character_notes rows directly\n' end;
  select count(*) into v_count from public.live_character_notes();
  v_report := v_report || case when v_count = 0
    then E'PASS a player with no conversations sees no character notes\n'
    else E'FAIL a player with no sessions saw ' || v_count || E' note(s)\n' end;

  perform set_config('request.jwt.claims', '{}', true);
  select count(*) into v_count from public.live_character_notes();
  v_report := v_report || case when v_count = 0
    then E'PASS no subject means no character notes\n'
    else E'FAIL no-subject caller saw ' || v_count || E' note(s)\n' end;

  perform set_config('role', 'anon', true);
  begin
    select count(*) into v_count from public.character_notes;
    v_report := v_report || case when v_count = 0
      then E'PASS anon direct select on character_notes returns 0 rows\n'
      else E'FAIL anon read ' || v_count || E' character_notes rows\n' end;
  exception when insufficient_privilege then
    v_report := v_report || E'PASS anon direct select on character_notes is refused (42501)\n';
  end;
  begin
    perform * from public.live_character_notes();
    v_report := v_report || E'FAIL anon could call live_character_notes\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS anon is refused live_character_notes (42501)\n';
  end;

  -- 9. Server-only tables and functions.
  perform set_config('role', 'authenticated', true);
  perform set_config('request.jwt.claims', json_build_object('sub', v_uid::text)::text, true);
  select count(*) into v_count from public.social_events;
  v_report := v_report || case when v_count = 0
    then E'PASS social_events is invisible to clients\n'
    else E'FAIL client read social_events\n' end;
  select count(*) into v_count from public.social_event_participants;
  v_report := v_report || case when v_count = 0
    then E'PASS social_event_participants (what each is hiding) is invisible to clients\n'
    else E'FAIL client read social_event_participants\n' end;
  begin
    insert into public.character_notes (character_id, kind, body) values (v_c1, 'text', 'forged');
    v_report := v_report || E'FAIL client inserted a character note\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS client cannot write character_notes (42501)\n';
  end;
  begin
    insert into public.user_notes (user_id, body, expires_at)
    values (v_uid, 'direct', now() + interval '1 hour');
    v_report := v_report || E'FAIL client inserted into user_notes directly\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS client cannot write user_notes directly (42501)\n';
  end;
  begin
    perform * from public.character_social_context(v_c1);
    v_report := v_report || E'FAIL authenticated could call character_social_context\n';
  exception when insufficient_privilege then
    v_report := v_report || E'PASS character_social_context is refused to authenticated\n';
  end;
  perform set_config('role', 'service_role', true);
  select count(*) into v_count from public.character_social_context(v_c1)
   where what_i_am_hiding = 'hidden thing' and event_summary = 'secret incident summary';
  v_report := v_report || case when v_count = 1
    then E'PASS service_role reads the character''s social context\n'
    else E'FAIL service_role social context wrong\n' end;
  perform set_config('role', 'authenticated', true);

  -- 10. Deleting clears the note.
  perform public.delete_my_note();
  select count(*) into v_count from public.my_note();
  v_report := v_report || case when v_count = 0
    then E'PASS delete_my_note leaves no live note\n'
    else E'FAIL a note survived deletion\n' end;

  -- 11. Privilege audit through pg_proc.proacl (grantee 0 = PUBLIC).
  perform set_config('role', 'postgres', true);
  for v_raised in
    select unnest(array['public.live_character_notes()', 'public.my_note()',
                        'public.post_my_note(text)', 'public.delete_my_note()'])
  loop
    select string_agg(coalesce(nullif(a.grantee, 0)::regrole::text, 'PUBLIC'), ',' order by a.grantee)
      into v_acl
      from pg_proc p, aclexplode(p.proacl) a
     where p.oid = v_raised::regprocedure;
    v_report := v_report || case
      when v_acl like '%authenticated%' and v_acl not like '%PUBLIC%'
           and v_acl not like '%anon%'
        then format(E'PASS %s is callable by authenticated, not anon or PUBLIC (%s)\n', v_raised, v_acl)
      else format(E'FAIL %s acl is %s\n', v_raised, coalesce(v_acl, 'NULL')) end;
  end loop;
  for v_raised in
    select unnest(array['public.mark_note_answered(uuid)', 'public.character_social_context(uuid)'])
  loop
    select string_agg(coalesce(nullif(a.grantee, 0)::regrole::text, 'PUBLIC'), ',' order by a.grantee)
      into v_acl
      from pg_proc p, aclexplode(p.proacl) a
     where p.oid = v_raised::regprocedure;
    v_report := v_report || case
      when v_acl like '%service_role%' and v_acl not like '%PUBLIC%'
           and v_acl not like '%anon%' and v_acl not like '%authenticated%'
        then format(E'PASS %s is service_role only (%s)\n', v_raised, v_acl)
      else format(E'FAIL %s acl is %s\n', v_raised, coalesce(v_acl, 'NULL')) end;
  end loop;
  select string_agg(p.proname, ',') into v_acl
    from pg_proc p
   where p.pronamespace = 'public'::regnamespace
     and p.proname in ('live_character_notes','my_note','post_my_note','delete_my_note',
                       'mark_note_answered','character_social_context')
     and p.prosecdef is not true
     and p.proname in ('post_my_note','delete_my_note','mark_note_answered','character_social_context');
  v_report := v_report || case when v_acl is null
    then E'PASS the write/privileged note functions are security definer\n'
    else E'FAIL not security definer: ' || v_acl || E'\n' end;
  select string_agg(p.proname, ',') into v_acl
    from pg_proc p
   where p.pronamespace = 'public'::regnamespace
     and p.proname in ('live_character_notes','my_note','post_my_note','delete_my_note',
                       'mark_note_answered','character_social_context')
     and not exists (select 1 from unnest(coalesce(p.proconfig, '{}')) c where c like 'search_path=%');
  v_report := v_report || case when v_acl is null
    then E'PASS every note function pins search_path\n'
    else E'FAIL search_path not pinned: ' || v_acl || E'\n' end;
  raise exception '%', v_report;
exception when others then
  if sqlerrm like E'%NOTES CHECK%' then raise; end if;
  raise exception E'%\nFAIL: unexpected error: %', v_report, sqlerrm;
end $$;
