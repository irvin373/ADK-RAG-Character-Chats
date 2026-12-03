-- Schema check (Task 2): story and canon schema.
-- Self-rolling-back: the report is raised as the exception message.
do $$
declare
  v_report text := E'\nSCHEMA CHECK\n';
  v_t text;
  v_ok boolean;
  v_txt text;
  v_n integer;
begin
  -- every canon table exists in public
  foreach v_t in array array[
    'stories','story_versions','source_documents','source_spans','characters',
    'character_profiles','canon_events','canon_facts','character_knowledge',
    'canon_relationships','world_lore','dialogue_examples','rag_chunks']
  loop
    select exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                   where n.nspname = 'public' and c.relname = v_t and c.relkind = 'r')
      into v_ok;
    v_report := v_report || case when v_ok then 'PASS: table ' || v_t || E' exists\n'
                                 else 'FAIL: table ' || v_t || E' missing\n' end;
  end loop;

  -- embedding type
  select format_type(a.atttypid, a.atttypmod) into v_txt
    from pg_attribute a
   where a.attrelid = to_regclass('public.rag_chunks') and a.attname = 'embedding' and not a.attisdropped;
  v_report := v_report || case when v_txt in ('vector(768)', 'extensions.vector(768)')
    then E'PASS: rag_chunks.embedding is vector(768)\n'
    else 'FAIL: rag_chunks.embedding type is ' || coalesce(v_txt, 'NULL') || E'\n' end;

  -- vector extension lives in schema extensions
  select exists (select 1 from pg_extension e join pg_namespace n on n.oid = e.extnamespace
                  where e.extname = 'vector' and n.nspname = 'extensions') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: vector extension installed in schema extensions\n'
    else E'FAIL: vector extension not in schema extensions\n' end;

  -- stories shape
  select exists (select 1 from pg_constraint where conrelid = to_regclass('public.stories')
                  and contype = 'u' and pg_get_constraintdef(oid) like '%(slug)%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: stories.slug is unique\n'
    else E'FAIL: stories.slug not unique\n' end;
  select exists (select 1 from pg_attribute where attrelid = to_regclass('public.stories')
                  and attname = 'id' and attidentity <> '' and atttypid = 'int8'::regtype) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: stories.id is bigint identity\n'
    else E'FAIL: stories.id is not bigint identity\n' end;

  -- story_versions / characters FK to stories via story_id
  foreach v_t in array array['story_versions','characters'] loop
    select exists (select 1 from pg_constraint
                    where conrelid = to_regclass('public.' || v_t) and contype = 'f'
                      and confrelid = to_regclass('public.stories')
                      and pg_get_constraintdef(oid) like 'FOREIGN KEY (story_id)%') into v_ok;
    v_report := v_report || case when v_ok then 'PASS: ' || v_t || E'.story_id references stories\n'
      else 'FAIL: ' || v_t || E'.story_id FK to stories missing\n' end;
  end loop;
  select exists (select 1 from pg_constraint where conrelid = to_regclass('public.characters')
                  and contype = 'u' and pg_get_constraintdef(oid) = 'UNIQUE (story_id, slug)') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: characters unique (story_id, slug)\n'
    else E'FAIL: characters unique (story_id, slug) missing\n' end;
  select exists (select 1 from pg_attribute where attrelid = to_regclass('public.characters')
                  and attname = 'active' and atttypid = 'boolean'::regtype and attnotnull) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: characters.active boolean not null\n'
    else E'FAIL: characters.active missing or nullable\n' end;
  select exists (select 1 from pg_attribute where attrelid = to_regclass('public.characters')
                  and attname = 'portrait_asset') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: characters.portrait_asset exists\n'
    else E'FAIL: characters.portrait_asset missing\n' end;

  -- indexes
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'rag_chunks'
                  and indexdef ilike '%using hnsw%' and indexdef like '%(embedding%vector_cosine_ops)%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: hnsw index on embedding with vector_cosine_ops\n'
    else E'FAIL: hnsw vector_cosine_ops index on rag_chunks.embedding missing\n' end;
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'rag_chunks'
                  and indexdef ilike '%using gin%' and indexdef like '%(search_tsv)%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: gin index on search_tsv\n'
    else E'FAIL: gin index on rag_chunks.search_tsv missing\n' end;
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'rag_chunks'
                  and indexdef ilike '%using btree%' and indexdef like '%(version_id, chronology_order)%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: btree index on rag_chunks (version_id, chronology_order)\n'
    else E'FAIL: btree index (version_id, chronology_order) missing\n' end;

  -- RLS on every public table
  select count(*) into v_n from pg_class c join pg_namespace n on n.oid = c.relnamespace
   where n.nspname = 'public' and c.relkind in ('r','p') and not c.relrowsecurity;
  v_report := v_report || case when v_n = 0 then E'PASS: RLS enabled on every public table\n'
    else 'FAIL: ' || v_n || E' public table(s) without RLS\n' end;

  -- canon tables: no client-facing write policy, no admin policies; only characters readable
  select count(*) into v_n from pg_policies
   where schemaname = 'public' and tablename in (
     'stories','story_versions','source_documents','source_spans','character_profiles','canon_events',
     'canon_facts','character_knowledge','canon_relationships','world_lore','dialogue_examples','rag_chunks');
  v_report := v_report || case when v_n = 0 then E'PASS: canon tables have no client policy\n'
    else 'FAIL: ' || v_n || E' unexpected policy(ies) on canon tables\n' end;
  select exists (select 1 from pg_policies where schemaname = 'public' and tablename = 'characters'
                  and cmd = 'SELECT' and qual = 'true') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: characters has unconditional public select policy\n'
    else E'FAIL: characters public select policy missing\n' end;
  select count(*) into v_n from pg_policies where schemaname = 'public' and tablename = 'characters'
     and cmd <> 'SELECT';
  v_report := v_report || case when v_n = 0 then E'PASS: characters has no client write policy\n'
    else E'FAIL: characters has write policy\n' end;

  -- forbidden objects
  select string_agg(c.relname, ',') into v_txt from pg_class c join pg_namespace n on n.oid = c.relnamespace
   where n.nspname = 'public' and c.relname in (
     'series','episodes','profiles','coin_transactions','episode_unlocks','character_openings');
  v_report := v_report || case when v_txt is null then E'PASS: no forbidden relations in public\n'
    else 'FAIL: forbidden relation(s): ' || v_txt || E'\n' end;
  select string_agg(p.proname, ',') into v_txt from pg_proc p join pg_namespace n on n.oid = p.pronamespace
   where n.nspname = 'public' and p.proname in ('is_admin','max_unlocked_episode_for');
  v_report := v_report || case when v_txt is null then E'PASS: no forbidden functions in public\n'
    else 'FAIL: forbidden function(s): ' || v_txt || E'\n' end;
  select exists (select 1 from pg_type where typname = 'coin_source') into v_ok;
  v_report := v_report || case when not v_ok then E'PASS: enum coin_source does not exist\n'
    else E'FAIL: enum coin_source exists\n' end;
  select string_agg(c.relname || '.' || a.attname, ',') into v_txt
    from pg_attribute a join pg_class c on c.oid = a.attrelid join pg_namespace n on n.oid = c.relnamespace
   where n.nspname = 'public' and a.attnum > 0 and not a.attisdropped
     and a.attname in ('unlock_episode','is_vip','max_unlocked_episode');
  v_report := v_report || case when v_txt is null then E'PASS: no unlock_episode/is_vip/max_unlocked_episode column\n'
    else 'FAIL: forbidden column(s): ' || v_txt || E'\n' end;
  select exists (select 1 from pg_attribute where attrelid = to_regclass('public.rag_chunks')
                  and attname = 'unlock_episode') into v_ok;
  v_report := v_report || case when not v_ok then E'PASS: rag_chunks has no unlock_episode\n'
    else E'FAIL: rag_chunks.unlock_episode exists\n' end;

  raise exception '%', v_report;
end;
$$;
