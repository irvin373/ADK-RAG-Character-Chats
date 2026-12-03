-- Retrieval: search_canon (no episode gating), search_user_memories,
-- ai_generations + log_generation.
--
-- Self-rolling-back: the report is raised as the exception message.
--   supabase db query --local -f supabase/tests/retrieval-check.sql

do $$
declare
  v_report text := E'\nRETRIEVAL CHECK\n';
  v_story bigint;
  v_version uuid;
  v_char uuid;
  v_user uuid := '55555555-5555-5555-5555-555555555555';
  v_other uuid := '66666666-6666-6666-6666-666666666666';
  v_e0 real[]; v_e1 real[]; v_q real[];
  v_ids text[]; v_n integer; v_err text; v_ok boolean;
  v_rows record;
  v_mem_ok uuid; v_mem_del uuid; v_mem_exp uuid; v_mem_oth uuid;
  v_acl text;
  v_fn text;
begin
  insert into auth.users (id, instance_id, aud, role, email)
  values (v_user, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'ret-a@test.invalid'),
         (v_other, '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'ret-b@test.invalid')
  on conflict (id) do nothing;
  insert into public.stories (slug, title) values ('__ret_story__', 'Ret Story') returning id into v_story;
  insert into public.story_versions (story_id, version_label, status)
  values (v_story, '__ret__', 'approved') returning id into v_version;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__ret_char__', 'Ret Character', true) returning id into v_char;

  -- Deterministic unit embeddings: one-hot components.
  v_e0 := array_fill(0::real, array[768]); v_e0[1] := 1;
  v_e1 := array_fill(0::real, array[768]); v_e1[2] := 1;
  v_q  := array_fill(0::real, array[768]); v_q[1] := 0.9; v_q[2] := 0.1;  -- near e0

  -- A: embedded, fact, early.  B: embedded (far), lore.  C: keyword only,
  -- dialogue, late (chronology 50).  D: keyword, NOT approved.
  insert into public.rag_chunks (version_id, record_type, record_id, content, content_hash,
      embedding_model, embedding_version, embedding, chronology_order, approved_at)
  values
   (v_version, 'fact', 'A', 'The lighthouse keeper guards a silver key.', 'ha', 'm', 'v1', v_e0::extensions.vector, 10, now()),
   (v_version, 'lore', 'B', 'Tides rise twice daily at the harbour.', 'hb', 'm', 'v1', v_e1::extensions.vector, 20, now()),
   (v_version, 'dialogue', 'C', 'Remember the crimson lantern festival.', 'hc', 'm', 'v1', null, 50, now()),
   (v_version, 'fact', 'D', 'The crimson lantern is secretly cursed.', 'hd', 'm', 'v1', null, 5, null);

  -- 01: keyword-only search returns the matching chunk.
  select array_agg(record_id) into v_ids
    from public.search_canon('silver key', v_version);
  v_report := v_report || case when v_ids = array['A']
    then E'PASS: keyword-only search (null embedding) returns the matching chunk\n'
    else format(E'FAIL: keyword-only returned %s\n', v_ids) end;

  -- 02: vector ranks the nearest embedded chunk first.
  select array_agg(record_id order by score desc, record_id) into v_ids
    from public.search_canon(null, v_version, null, null, v_q::extensions.vector);
  v_report := v_report || case when v_ids = array['A','B']
    then E'PASS: vector search ranks the nearest embedded chunk first\n'
    else format(E'FAIL: vector order was %s\n', v_ids) end;

  -- 03: record type filter.
  select array_agg(record_id) into v_ids
    from public.search_canon(null, v_version, null, null, v_q::extensions.vector, 8, array['lore']);
  v_report := v_report || case when v_ids = array['B']
    then E'PASS: p_record_types filters the result\n'
    else format(E'FAIL: record type filter returned %s\n', v_ids) end;

  -- 04: story time excludes later chronology.
  select array_agg(record_id) into v_ids from public.search_canon('crimson lantern', v_version);
  select count(*) into v_n from public.search_canon('crimson lantern', v_version, null, 20);
  v_report := v_report || case when v_ids = array['C'] and v_n = 0
    then E'PASS: p_story_time excludes chunks with a later chronology_order\n'
    else format(E'FAIL: without time %s, with time 20 -> %s rows\n', v_ids, v_n) end;

  -- 05: unapproved never returned (D matches keyword and is early).
  select count(*) into v_n from public.search_canon('cursed', v_version);
  v_report := v_report || case when v_n = 0
    then E'PASS: an unapproved chunk is never returned\n'
    else format(E'FAIL: unapproved chunk returned (%s rows)\n', v_n) end;

  -- 06: no episode gating: result has no unlock_episode column and late canon is reachable.
  select count(*) into v_n from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'public' and p.proname = 'search_canon'
     and (p.proargnames @> array['p_max_episode'] or p.proargnames @> array['unlock_episode']);
  v_report := v_report || case when v_n = 0
    then E'PASS: search_canon has no episode parameter or column\n'
    else E'FAIL: search_canon still exposes episode gating\n' end;

  -- 07/08: empty and punctuation-only queries with null embedding: zero rows, no error.
  foreach v_fn in array array['', '!!!', '   ', '"" -', 'the'] loop
    begin
      select count(*) into v_n from public.search_canon(v_fn, v_version);
      v_report := v_report || case when v_n = 0
        then format(E'PASS: query %L with null embedding returns zero rows and no error\n', v_fn)
        else format(E'FAIL: query %L returned %s rows\n', v_fn, v_n) end;
    exception when others then
      get stacked diagnostics v_err = message_text;
      v_report := v_report || format(E'FAIL: query %L raised %s\n', v_fn, v_err);
    end;
  end loop;
  begin
    select count(*) into v_n from public.search_canon(null, v_version);
    v_report := v_report || case when v_n = 0
      then E'PASS: null query and null embedding returns zero rows\n'
      else E'FAIL: null/null returned rows\n' end;
  exception when others then
    v_report := v_report || E'FAIL: null/null raised\n';
  end;

  -- search_user_memories fixtures.
  insert into public.user_memories (user_id, character_id, memory_kind, content, embedding, importance)
  values (v_user, v_char, 'fact', 'live', v_e0::extensions.vector, 0.5) returning id into v_mem_ok;
  insert into public.user_memories (user_id, character_id, memory_kind, content, importance, deleted_at)
  values (v_user, v_char, 'fact', 'deleted', 0.9, now()) returning id into v_mem_del;
  insert into public.user_memories (user_id, character_id, memory_kind, content, importance, expires_at)
  values (v_user, v_char, 'fact', 'expired', 0.9, now() - interval '1 hour') returning id into v_mem_exp;
  insert into public.user_memories (user_id, character_id, memory_kind, content, importance)
  values (v_other, v_char, 'fact', 'someone elses', 0.9) returning id into v_mem_oth;

  select array_agg(id) into v_ids from (select id::text from public.search_user_memories(v_user, v_char, v_q::extensions.vector)) s;
  v_report := v_report || case when v_ids = array[v_mem_ok::text]
    then E'PASS: search_user_memories excludes soft-deleted, expired and other users'' rows\n'
    else format(E'FAIL: memories returned %s\n', v_ids) end;

  -- ai_generations + log_generation.
  perform public.log_generation('chat', v_char, null, null, 'sys', 'in', 'out', 'm', 'stop', 12, null, v_user);
  select count(*) into v_n from public.ai_generations
   where kind = 'chat' and system_prompt = 'sys' and latency_ms = 12 and user_id = v_user;
  v_report := v_report || case when v_n = 1
    then E'PASS: log_generation writes a row with the caller''s user_id\n' else format(E'FAIL: %s rows logged\n', v_n) end;
  -- logging never fails the caller (bad FK is swallowed).
  begin
    perform public.log_generation('chat', gen_random_uuid());
    v_report := v_report || E'PASS: log_generation swallows a failing insert\n';
  exception when others then
    v_report := v_report || E'FAIL: log_generation raised\n';
  end;
  select relrowsecurity into v_ok from pg_class where oid = 'public.ai_generations'::regclass;
  select count(*) into v_n from pg_policies where tablename = 'ai_generations';
  v_report := v_report || case when v_ok and v_n = 0
    then E'PASS: ai_generations has RLS enabled and no client policies\n'
    else E'FAIL: ai_generations RLS/policies wrong\n' end;

  -- Privileges: anon and authenticated refused on all three; service_role granted.
  foreach v_fn in array array['search_canon', 'search_user_memories', 'log_generation'] loop
    select string_agg(coalesce(p.proacl::text, 'NULL'), '|') into v_acl
      from pg_proc p join pg_namespace n on n.oid = p.pronamespace
     where n.nspname = 'public' and p.proname = v_fn;
    v_report := v_report || case
      when has_function_privilege('anon', (select p.oid from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' and p.proname = v_fn), 'execute')
        or has_function_privilege('authenticated', (select p.oid from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' and p.proname = v_fn), 'execute')
        or not has_function_privilege('service_role', (select p.oid from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = 'public' and p.proname = v_fn), 'execute')
      then format(E'FAIL: %s acl %s\n', v_fn, v_acl)
      else format(E'PASS: %s is service_role only (anon and authenticated refused)\n', v_fn) end;
  end loop;

  -- Runtime refusal as anon and authenticated.
  foreach v_fn in array array['anon', 'authenticated'] loop
    perform set_config('role', v_fn, true);
    begin
      perform * from public.search_canon('silver', v_version);
      v_report := v_report || format(E'FAIL: %s ran search_canon\n', v_fn);
    exception when insufficient_privilege then
      v_report := v_report || format(E'PASS: %s is refused search_canon (42501)\n', v_fn);
    end;
    begin
      perform * from public.search_user_memories(v_user, v_char);
      v_report := v_report || format(E'FAIL: %s ran search_user_memories\n', v_fn);
    exception when insufficient_privilege then
      v_report := v_report || format(E'PASS: %s is refused search_user_memories (42501)\n', v_fn);
    end;
    begin
      perform public.log_generation('chat');
      v_report := v_report || format(E'FAIL: %s ran log_generation\n', v_fn);
    exception when insufficient_privilege then
      v_report := v_report || format(E'PASS: %s is refused log_generation (42501)\n', v_fn);
    end;
    perform set_config('role', 'postgres', true);
  end loop;

  raise exception '%', v_report;
end $$;
