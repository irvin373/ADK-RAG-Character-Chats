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
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'chat_messages'
                  and indexdef ilike 'create unique index%' and indexdef like '%(turn_id, role)%'
                  and indexdef not ilike '% where %') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat_messages has a full unique index on (turn_id, role)\n'
    else E'FAIL: full unique index chat_messages (turn_id, role) missing\n' end;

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
                  and cmd = 'SELECT' and qual = 'active') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: characters has public select policy on active\n'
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

  -- ===== Task 3: chat tables and private image bucket =====
  foreach v_t in array array[
    'chat_scenarios','chat_config','chat_sessions','chat_turns','chat_messages',
    'user_memories','relationship_states','chat_moods','chat_image_reviews']
  loop
    select exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                   where n.nspname = 'public' and c.relname = v_t and c.relkind = 'r') into v_ok;
    v_report := v_report || case when v_ok then 'PASS: table ' || v_t || E' exists\n'
                                 else 'FAIL: table ' || v_t || E' missing\n' end;
  end loop;
  select exists (select 1 from pg_class c join pg_namespace n on n.oid = c.relnamespace
                  where n.nspname = 'public' and c.relname = 'chat_session_view' and c.relkind = 'v') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: view chat_session_view exists\n'
    else E'FAIL: view chat_session_view missing\n' end;

  -- chat_config: exactly id + two limits (+ updated_at)
  select string_agg(a.attname, ',' order by a.attname) into v_txt
    from pg_attribute a where a.attrelid = to_regclass('public.chat_config')
     and a.attnum > 0 and not a.attisdropped;
  v_report := v_report || case when v_txt = 'id,max_input_chars,max_turns_per_day,updated_at'
    then E'PASS: chat_config columns are id, max_input_chars, max_turns_per_day, updated_at\n'
    else 'FAIL: chat_config columns are ' || coalesce(v_txt, 'NULL') || E'\n' end;
  select pg_get_expr(d.adbin, d.adrelid) into v_txt from pg_attrdef d
   where d.adrelid = to_regclass('public.chat_config')
     and d.adnum = (select attnum from pg_attribute where attrelid = d.adrelid and attname = 'max_turns_per_day');
  v_report := v_report || case when v_txt = '100' then E'PASS: max_turns_per_day defaults to 100\n'
    else 'FAIL: max_turns_per_day default is ' || coalesce(v_txt, 'NULL') || E'\n' end;
  select pg_get_expr(d.adbin, d.adrelid) into v_txt from pg_attrdef d
   where d.adrelid = to_regclass('public.chat_config')
     and d.adnum = (select attnum from pg_attribute where attrelid = d.adrelid and attname = 'max_input_chars');
  v_report := v_report || case when v_txt = '2000' then E'PASS: max_input_chars defaults to 2000\n'
    else 'FAIL: max_input_chars default is ' || coalesce(v_txt, 'NULL') || E'\n' end;
  execute 'select count(*) from public.chat_config' into v_n;
  v_report := v_report || case when v_n = 1 then E'PASS: chat_config singleton row present\n'
    else 'FAIL: chat_config has ' || v_n || E' rows\n' end;
  select exists (select 1 from pg_policies where schemaname = 'public' and tablename = 'chat_config'
                  and cmd = 'SELECT' and qual = 'true') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat_config has public select policy\n'
    else E'FAIL: chat_config public select policy missing\n' end;

  -- chat_turns
  select string_agg(a.attname, ',') into v_txt from pg_attribute a
   where a.attrelid = to_regclass('public.chat_turns') and a.attnum > 0 and not a.attisdropped
     and a.attname in ('charged','free_turn');
  v_report := v_report || case when v_txt is null then E'PASS: chat_turns has no charged/free_turn\n'
    else 'FAIL: chat_turns has ' || v_txt || E'\n' end;
  select pg_get_constraintdef(oid) into v_txt from pg_constraint
   where conrelid = to_regclass('public.chat_turns') and contype = 'c' and pg_get_constraintdef(oid) like '%status%';
  v_report := v_report || case when v_txt like '%pending%' and v_txt like '%completed%' and v_txt like '%failed%'
       and v_txt not like '%refunded%' and (length(v_txt) - length(replace(v_txt, '::text', ''))) / 6 = 3
    then E'PASS: chat_turns status allows exactly pending/completed/failed\n'
    else 'FAIL: chat_turns status check is ' || coalesce(v_txt, 'NULL') || E'\n' end;
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'chat_turns'
                  and indexdef like 'CREATE UNIQUE INDEX%' and indexdef like '%(session_id, client_turn_id)%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: unique index on chat_turns (session_id, client_turn_id)\n'
    else E'FAIL: unique index on chat_turns (session_id, client_turn_id) missing\n' end;

  -- sessions / messages / mood
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'chat_sessions'
                  and indexdef like 'CREATE UNIQUE INDEX%' and indexdef like '%WHERE (state = ''active''%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: one-active-session partial unique index\n'
    else E'FAIL: one-active-session unique index missing\n' end;
  select count(*) into v_n from pg_attribute a
   where a.attrelid = to_regclass('public.chat_messages') and a.attnum > 0 and not a.attisdropped
     and a.attname in ('attachment_path','attachment_width','attachment_height');
  v_report := v_report || case when v_n = 3 then E'PASS: chat_messages has attachment columns\n'
    else E'FAIL: chat_messages attachment columns missing\n' end;
  select exists (select 1 from pg_attribute where attrelid = to_regclass('public.chat_sessions')
                  and attname = 'mood' and attnotnull) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat_sessions.mood not null\n'
    else E'FAIL: chat_sessions.mood missing\n' end;
  execute 'select count(*) from public.chat_moods' into v_n;
  v_report := v_report || case when v_n = 9 then E'PASS: nine moods seeded\n'
    else 'FAIL: chat_moods has ' || v_n || E' rows\n' end;
  select exists (select 1 from pg_constraint where conrelid = to_regclass('public.chat_sessions')
                  and contype = 'f' and confrelid = to_regclass('public.story_versions')) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat_sessions.version_id references story_versions\n'
    else E'FAIL: chat_sessions version FK missing\n' end;
  select exists (select 1 from pg_policies where schemaname = 'public' and tablename = 'chat_scenarios'
                  and cmd = 'SELECT' and qual = 'active') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat_scenarios public select on active\n'
    else E'FAIL: chat_scenarios select policy missing\n' end;
  select count(*) into v_n from pg_policies where schemaname = 'public'
     and tablename in ('chat_scenarios','chat_sessions','chat_turns','chat_messages','relationship_states','chat_moods')
     and cmd not in ('SELECT');
  v_report := v_report || case when v_n = 0 then E'PASS: chat tables have no client write policy\n'
    else 'FAIL: ' || v_n || E' chat write policy(ies)\n' end;
  select count(*) into v_n from pg_policies where schemaname = 'public' and tablename = 'chat_image_reviews';
  v_report := v_report || case when v_n = 0 then E'PASS: chat_image_reviews has no client policy\n'
    else E'FAIL: chat_image_reviews has a client policy\n' end;
  select count(*) into v_n from pg_policies where schemaname = 'public' and tablename in
    ('chat_sessions','chat_turns','chat_messages','relationship_states','user_memories')
     and cmd = 'SELECT' and qual like '%auth.uid() = user_id%';
  v_report := v_report || case when v_n = 5 then E'PASS: own-row select policies on five user tables\n'
    else 'FAIL: own-row select policies count ' || v_n || E'\n' end;
  select exists (select 1 from pg_policies where schemaname = 'public' and tablename = 'user_memories'
                  and cmd in ('UPDATE', 'ALL')) into v_ok;
  v_report := v_report || case when not v_ok
    then E'PASS: user_memories has no client update policy (forget_memory RPC only)\n'
    else E'FAIL: user_memories has a client update policy\n' end;

  -- user_memories embedding
  select format_type(a.atttypid, a.atttypmod) into v_txt from pg_attribute a
   where a.attrelid = to_regclass('public.user_memories') and a.attname = 'embedding' and not a.attisdropped;
  v_report := v_report || case when v_txt in ('vector(768)', 'extensions.vector(768)')
    then E'PASS: user_memories.embedding is vector(768)\n'
    else 'FAIL: user_memories.embedding type is ' || coalesce(v_txt, 'NULL') || E'\n' end;
  select exists (select 1 from pg_indexes where schemaname = 'public' and tablename = 'user_memories'
                  and indexdef ilike '%using hnsw%' and indexdef like '%vector_cosine_ops%'
                  and indexdef like '%WHERE (deleted_at IS NULL)%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: user_memories partial hnsw index where deleted_at is null\n'
    else E'FAIL: user_memories partial hnsw index missing\n' end;

  -- bucket
  select exists (select 1 from storage.buckets where id = 'chat-images' and public = false) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: bucket chat-images exists and is private\n'
    else E'FAIL: bucket chat-images missing or public\n' end;
  select exists (select 1 from storage.buckets where id = 'chat-images' and file_size_limit = 6291456) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat-images file_size_limit is 6 MB\n'
    else E'FAIL: chat-images file_size_limit wrong\n' end;
  select exists (select 1 from storage.buckets where id = 'chat-images'
                  and allowed_mime_types @> array['image/jpeg','image/png','image/webp']
                  and cardinality(allowed_mime_types) = 3) into v_ok;
  v_report := v_report || case when v_ok then E'PASS: chat-images allows jpeg/png/webp only\n'
    else E'FAIL: chat-images mime types wrong\n' end;
  select count(*) into v_n from pg_policies where schemaname = 'storage' and tablename = 'objects'
     and (qual like '%chat-images%' or with_check like '%chat-images%') and cmd <> 'SELECT';
  v_report := v_report || case when v_n = 0 then E'PASS: no insert/update/delete policy on chat-images\n'
    else 'FAIL: ' || v_n || E' non-select chat-images policy(ies)\n' end;
  select exists (select 1 from pg_policies where schemaname = 'storage' and tablename = 'objects'
                  and cmd = 'SELECT' and roles = '{authenticated}' and qual like '%chat-images%'
                  and qual like '%foldername%' and qual like '%auth.uid()%') into v_ok;
  v_report := v_report || case when v_ok then E'PASS: owner select policy on chat-images by first path segment\n'
    else E'FAIL: chat-images owner select policy missing\n' end;
  select exists (select 1 from pg_trigger t where t.tgrelid = 'auth.users'::regclass
                  and t.tgname = 'on_auth_user_deleted_chat_images') into v_ok;
  v_report := v_report || case when not v_ok then E'PASS: no delete_own_chat_images trigger\n'
    else E'FAIL: delete_own_chat_images trigger exists\n' end;

  raise exception '%', v_report;
end;
$$;
