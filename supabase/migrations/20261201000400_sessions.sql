-- Session and conversation functions: start/ensure, mark read, recent list,
-- delete, forget. Ported from the reference with series -> stories.
-- Every function pins search_path and schema-qualifies its references.

-- Unread tracking. Null means the thread has never been opened, so every
-- character line in it counts as unread.
alter table public.chat_sessions
  add column if not exists last_read_at timestamptz;

-- ------------------------------------------------------------ start/ensure

-- Opens or resumes the one active session for this user/character/scenario.
-- Deterministic (oldest first) even if the unique index were ever dropped.
create or replace function public.start_chat_session(
  p_character_id uuid,
  p_scenario_id uuid default null
)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_version uuid;
  v_id uuid;
begin
  if v_uid is null then
    raise exception 'not_authenticated';
  end if;

  -- Only a live character, and only one of its own live scenarios: a client
  -- must not open a thread with a retired character or graft another
  -- character's scenario onto this one.
  if not exists (select 1 from public.characters c
                  where c.id = p_character_id and c.active) then
    raise exception 'character_not_found';
  end if;

  if p_scenario_id is not null and not exists (
    select 1 from public.chat_scenarios s
     where s.id = p_scenario_id
       and s.character_id = p_character_id
       and s.active
  ) then
    raise exception 'scenario_not_found';
  end if;

  select sv.id into v_version
    from public.story_versions sv
    join public.characters c on c.story_id = sv.story_id
   where c.id = p_character_id and sv.status = 'approved'
   limit 1;

  if v_version is null then
    raise exception 'no_approved_canon';
  end if;

  select id into v_id from public.chat_sessions
   where user_id = v_uid and character_id = p_character_id
     and coalesce(scenario_id, '00000000-0000-0000-0000-000000000000'::uuid)
       = coalesce(p_scenario_id, '00000000-0000-0000-0000-000000000000'::uuid)
     and state = 'active'
   order by created_at
   limit 1;

  if v_id is not null then
    return v_id;
  end if;

  insert into public.chat_sessions (user_id, character_id, scenario_id, version_id)
  values (v_uid, p_character_id, p_scenario_id, v_version)
  returning id into v_id;

  return v_id;
end;
$$;

-- Service-role twin of start_chat_session: a character answering a note
-- writes into the user's thread without a user JWT.
create or replace function public.ensure_chat_session(
  p_user_id uuid,
  p_character_id uuid
)
returns uuid
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_version uuid;
  v_id uuid;
begin
  select sv.id into v_version
    from public.story_versions sv
    join public.characters c on c.story_id = sv.story_id
   where c.id = p_character_id and sv.status = 'approved'
   limit 1;

  if v_version is null then
    raise exception 'no_approved_canon';
  end if;

  select id into v_id from public.chat_sessions
   where user_id = p_user_id and character_id = p_character_id
     and scenario_id is null and state = 'active'
   order by created_at
   limit 1;

  if v_id is not null then
    return v_id;
  end if;

  insert into public.chat_sessions (user_id, character_id, version_id)
  values (p_user_id, p_character_id, v_version)
  returning id into v_id;

  return v_id;
end;
$$;

-- --------------------------------------------------------------- read state

-- The one write a client needs on chat_sessions, as an RPC rather than an
-- UPDATE policy (a policy would make every column writable).
create or replace function public.mark_session_read(p_session_id uuid)
returns timestamptz
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_at timestamptz := now();
begin
  update public.chat_sessions
     set last_read_at = v_at
   where id = p_session_id
     and user_id = auth.uid();          -- the caller's own session, or nothing
  if not found then
    raise exception 'session_not_found';
  end if;
  return v_at;
end;
$$;

-- -------------------------------------------------------------- recent list

-- One round trip for the whole Chats list. Security definer (the reference
-- was invoker) because `stories` has RLS on with no client policy; the body
-- scopes every row to auth.uid() itself, so a null uid returns nothing.
-- Story title comes from stories (not series). Sessions with no messages are
-- not conversations and are omitted.
create or replace function public.recent_conversations()
returns table (
  session_id uuid,
  character_id uuid,
  character_slug text,
  character_name text,
  portrait_asset text,
  story_title text,
  last_message text,
  last_message_at timestamptz,
  unread_count integer
)
language sql
security definer
stable
set search_path = ''
as $$
  select s.id,
         c.id,
         c.slug,
         c.display_name,
         c.portrait_asset,
         st.title,
         last.raw_text,
         last.created_at,
         coalesce(unread.n, 0)::integer
    from public.chat_sessions s
    join public.characters c on c.id = s.character_id
    left join public.stories st on st.id = c.story_id
    left join lateral (
      select m.raw_text, m.created_at
        from public.chat_messages m
       where m.session_id = s.id
       order by m.created_at desc
       limit 1
    ) last on true
    left join lateral (
      -- Only the character's own lines count.
      select count(*) as n
        from public.chat_messages m
       where m.session_id = s.id
         and m.role = 'assistant'
         and m.created_at > coalesce(s.last_read_at, '-infinity'::timestamptz)
    ) unread on true
   where s.user_id = auth.uid()
     and s.state = 'active'
     and last.created_at is not null      -- an empty thread is not a conversation
   order by last.created_at desc;
$$;

-- ------------------------------------------------------------------- delete

-- A real delete, not an archive: messages, turns and the memories formed in
-- that thread all go. `state` is not used for this ('active'/'archived' means
-- "is this the live thread", not "did the player delete it").
create or replace function public.delete_chat_session(p_session_id uuid)
returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_owner uuid;
begin
  if v_uid is null then
    raise exception 'not_authenticated';
  end if;

  -- Read the owner and compare, so a foreign id is refused by name rather
  -- than silently matching nothing.
  select user_id into v_owner from public.chat_sessions where id = p_session_id;
  if v_owner is null then
    raise exception 'session_not_found';
  end if;
  if v_owner <> v_uid then
    raise exception 'not_your_session';
  end if;

  delete from public.user_memories where session_id = p_session_id;
  delete from public.chat_messages where session_id = p_session_id;
  delete from public.chat_turns where session_id = p_session_id;
  delete from public.chat_sessions where id = p_session_id;
end;
$$;

-- ------------------------------------------------------------------- forget

-- A user erasing their own memory. Soft delete so retrieval drops it at once.
create or replace function public.forget_memory(p_memory_id uuid)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_rows integer;
begin
  if v_uid is null then
    raise exception 'not_authenticated';
  end if;

  update public.user_memories set deleted_at = now()
   where id = p_memory_id and user_id = v_uid and deleted_at is null;
  get diagnostics v_rows = row_count;
  return v_rows > 0;
end;
$$;

-- ------------------------------------------------------------------- grants

revoke all on function public.start_chat_session(uuid, uuid) from public, anon, authenticated;
revoke all on function public.mark_session_read(uuid)        from public, anon, authenticated;
revoke all on function public.recent_conversations()         from public, anon, authenticated;
revoke all on function public.delete_chat_session(uuid)      from public, anon, authenticated;
revoke all on function public.forget_memory(uuid)            from public, anon, authenticated;
revoke all on function public.ensure_chat_session(uuid, uuid) from public, anon, authenticated;

grant execute on function public.start_chat_session(uuid, uuid) to authenticated;
grant execute on function public.mark_session_read(uuid)        to authenticated;
grant execute on function public.recent_conversations()         to authenticated;
grant execute on function public.delete_chat_session(uuid)      to authenticated;
grant execute on function public.forget_memory(uuid)            to authenticated;
grant execute on function public.ensure_chat_session(uuid, uuid) to service_role;
