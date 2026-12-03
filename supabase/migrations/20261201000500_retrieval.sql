-- Retrieval and generation log.
--
-- search_canon: hybrid canon retrieval. Hard constraints (version, approval,
-- chronology, character scope, record type) are applied in SQL BEFORE ranking.
-- There is NO episode gating: a character may use the whole approved canon.
-- Vector and full-text results are fused by reciprocal rank (1/(60+rank)),
-- which needs no calibration between two incomparable score scales. With no
-- embedding it degrades to keyword-only; with no embedding and no usable
-- query it returns zero rows, quietly.
--
-- All three functions are service-role only and pin search_path to ''. The
-- vector type and operators live in schema "extensions" and are qualified.

create function public.search_canon(
  p_query text,
  p_version_id uuid,
  p_character_id uuid default null,
  p_story_time integer default null,
  p_embedding extensions.vector(768) default null,
  p_limit integer default 8,
  p_record_types text[] default null
)
returns table (
  record_id text,
  record_type text,
  content text,
  source_event_id text,
  chronology_order integer,
  score real
)
language plpgsql
security definer
set search_path = ''
stable
as $$
declare
  v_tq tsquery;
  v_use_kw boolean := false;
begin
  -- Parse the query only when it contains a letter or digit, then require at
  -- least one lexeme: an empty tsquery makes "@@" emit a NOTICE and match
  -- nothing, so it is never evaluated.
  if p_query is not null and p_query ~ '[[:alnum:]]' then
    v_tq := pg_catalog.websearch_to_tsquery('english', p_query);
    v_use_kw := pg_catalog.numnode(v_tq) > 0;
  end if;

  if p_embedding is null and not v_use_kw then
    return;
  end if;

  return query
  with eligible as (
    select c.*
      from public.rag_chunks c
     where c.version_id = p_version_id
       and c.approved_at is not null
       and (p_story_time is null
            or c.chronology_order is null
            or c.chronology_order <= p_story_time)
       and (c.character_id is null
            or p_character_id is null
            or c.character_id = p_character_id)
       and (p_record_types is null or c.record_type = any(p_record_types))
  ),
  vec as (
    select e.id,
           row_number() over (order by e.embedding operator(extensions.<=>) p_embedding) as rank
      from eligible e
     where p_embedding is not null and e.embedding is not null
     order by e.embedding operator(extensions.<=>) p_embedding
     limit greatest(p_limit * 4, 40)
  ),
  kw as (
    select e.id,
           row_number() over (order by pg_catalog.ts_rank(e.search_tsv, v_tq) desc) as rank
      from eligible e
     where v_use_kw
       and e.search_tsv operator(pg_catalog.@@) v_tq
     order by pg_catalog.ts_rank(e.search_tsv, v_tq) desc
     limit greatest(p_limit * 4, 40)
  ),
  fused as (
    select coalesce(v.id, k.id) as id,
           (coalesce(1.0 / (60 + v.rank), 0) + coalesce(1.0 / (60 + k.rank), 0))::real as score
      from vec v
      full outer join kw k on k.id = v.id
  )
  select e.record_id, e.record_type, e.content,
         (e.metadata->>'event_id')::text, e.chronology_order, f.score
    from fused f
    join eligible e on e.id = f.id
   order by f.score desc, e.chronology_order nulls last
   limit p_limit;
end;
$$;

revoke all on function public.search_canon(text, uuid, uuid, integer, extensions.vector, integer, text[])
  from public, anon, authenticated;
grant execute on function public.search_canon(text, uuid, uuid, integer, extensions.vector, integer, text[])
  to service_role;

-- A user's own memories, scoped to them and never to anyone else.
create function public.search_user_memories(
  p_user_id uuid,
  p_character_id uuid,
  p_embedding extensions.vector(768) default null,
  p_limit integer default 5
)
returns table (id uuid, content text, memory_kind text, importance real, score real)
language sql
security definer
set search_path = ''
stable
as $$
  select m.id, m.content, m.memory_kind, m.importance,
         -- Relevance, importance and recency together: an important older
         -- memory should still beat a trivial recent one.
         (case when p_embedding is null or m.embedding is null then 0.5
               else 1 - (m.embedding operator(extensions.<=>) p_embedding) end * 0.6
          + m.importance * 0.3
          + (1.0 / (1 + extract(epoch from pg_catalog.now() - m.created_at) / 86400.0)) * 0.1
         )::real as score
    from public.user_memories m
   where m.user_id = p_user_id
     and m.character_id = p_character_id
     and m.deleted_at is null
     and (m.expires_at is null or m.expires_at > pg_catalog.now())
   order by score desc
   limit p_limit;
$$;

revoke all on function public.search_user_memories(uuid, uuid, extensions.vector, integer)
  from public, anon, authenticated;
grant execute on function public.search_user_memories(uuid, uuid, extensions.vector, integer)
  to service_role;

-- ------------------------------------------------------------ generation log
-- Every generation, with what produced it (assembled system prompt, input,
-- output, model, latency). Server-only: RLS on, no policies.

create table public.ai_generations (
  id uuid primary key default gen_random_uuid(),
  /** 'chat' | 'note' | 'note_event' | 'opening' - what was being produced. */
  kind text not null,
  -- The user whose turn produced it. The log holds that user's chat text,
  -- so it goes with the account, the conversation and the turn (R17).
  user_id uuid references auth.users(id) on delete cascade,
  character_id uuid references public.characters(id) on delete set null,
  session_id uuid references public.chat_sessions(id) on delete cascade,
  turn_id uuid references public.chat_turns(id) on delete cascade,
  system_prompt text,
  input text,
  output text,
  model text,
  finish_reason text,
  latency_ms integer,
  rejected_reason text,
  rating smallint check (rating between -1 and 1),
  rating_note text,
  created_at timestamptz not null default now()
);

create index ai_generations_user_idx on public.ai_generations (user_id);
create index ai_generations_session_idx on public.ai_generations (session_id);
create index ai_generations_turn_idx on public.ai_generations (turn_id);
create index ai_generations_kind_idx on public.ai_generations (kind, created_at desc);
create index ai_generations_unrated_idx
  on public.ai_generations (created_at desc) where rating is null;

alter table public.ai_generations enable row level security;
-- No policies: service role only.

-- Logging must never fail a turn, so errors are swallowed.
create function public.log_generation(
  p_kind text,
  p_character_id uuid default null,
  p_session_id uuid default null,
  p_turn_id uuid default null,
  p_system_prompt text default null,
  p_input text default null,
  p_output text default null,
  p_model text default null,
  p_finish_reason text default null,
  p_latency_ms integer default null,
  p_rejected_reason text default null,
  p_user_id uuid default null
)
returns void
language plpgsql
security definer
set search_path = ''
as $$
begin
  insert into public.ai_generations (
    kind, user_id, character_id, session_id, turn_id, system_prompt, input,
    output, model, finish_reason, latency_ms, rejected_reason
  ) values (
    p_kind, p_user_id, p_character_id, p_session_id, p_turn_id, p_system_prompt,
    p_input, p_output, p_model, p_finish_reason, p_latency_ms, p_rejected_reason
  );
exception when others then
  null;
end;
$$;

revoke all on function public.log_generation(
  text, uuid, uuid, uuid, text, text, text, text, text, integer, text, uuid
) from public, anon, authenticated;
grant execute on function public.log_generation(
  text, uuid, uuid, uuid, text, text, text, text, text, integer, text, uuid
) to service_role;
