-- Turn lifecycle (spec C12): idempotent begin with a per-user daily cap, and a
-- one-way failure. Ported from the reference begin_chat_turn/fail_chat_turn
-- with all coin logic removed.
--
-- Cap: turns with status `completed`, or `pending` created within the last
-- 5 minutes, created since the start of the UTC day, excluding the current
-- turn. A pending turn older than 5 minutes counts as failed: it is not
-- counted and is reset on retry.

create or replace function public.begin_chat_turn(
  p_session_id uuid,
  p_client_turn_id text
)
returns table (turn_id uuid)
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_uid uuid := auth.uid();
  v_turn public.chat_turns;
  v_max integer;
  v_used integer;
  v_day_start timestamptz := date_trunc('day', now() at time zone 'utc') at time zone 'utc';
begin
  if v_uid is null then
    raise exception 'not_authenticated';
  end if;

  if not exists (
    select 1 from public.chat_sessions
     where id = p_session_id and user_id = v_uid and state = 'active'
  ) then
    raise exception 'session_not_found';
  end if;

  -- Serialise every begin for this user, so two concurrent calls cannot both
  -- pass the cap and a concurrent retry cannot race the reset.
  perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext(v_uid::text));

  select * into v_turn
    from public.chat_turns t
   where t.session_id = p_session_id and t.client_turn_id = p_client_turn_id;

  -- Replay of a live turn (completed, or pending and not yet stale): hand it back.
  if found and (
    v_turn.status = 'completed'
    or (v_turn.status = 'pending' and v_turn.created_at > now() - interval '5 minutes')
  ) then
    return query select v_turn.id;
    return;
  end if;

  -- Fail closed: a missing config row means a cap of 0, not no cap.
  select c.max_turns_per_day into v_max from public.chat_config c where c.id;
  v_max := coalesce(v_max, 0);

  select count(*) into v_used
    from public.chat_turns t
   where t.user_id = v_uid
     and t.created_at >= v_day_start
     and (
       t.status = 'completed'
       or (t.status = 'pending' and t.created_at > now() - interval '5 minutes')
     )
     and (v_turn.id is null or t.id <> v_turn.id);

  -- At the cap a new turn is never inserted and a retry is left as it was.
  if v_used >= v_max then
    raise exception 'daily_chat_limit_reached';
  end if;

  if v_turn.id is not null then
    -- Retry of a failed or stale turn: re-run it in place, counted from now.
    update public.chat_turns
       set status = 'pending',
           error_code = null,
           settled_at = null,
           provider_request_id = null,
           created_at = now()
     where id = v_turn.id;
    return query select v_turn.id;
    return;
  end if;

  insert into public.chat_turns (session_id, user_id, client_turn_id)
  values (p_session_id, v_uid, p_client_turn_id)
  returning id into v_turn.id;

  return query select v_turn.id;
end;
$$;

-- Marks a turn whose reply never arrived as failed. One-way and idempotent:
-- only a pending turn moves; returns whether it did. Service role only (the
-- chat edge function calls it with its admin client): a client able to fail
-- its own pending turns could free cap slots at will.
create or replace function public.fail_chat_turn(p_turn_id uuid, p_error_code text)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_rows integer;
begin
  update public.chat_turns
     set status = 'failed',
         error_code = left(p_error_code, 200),
         settled_at = now()
   where id = p_turn_id and status = 'pending';
  get diagnostics v_rows = row_count;
  return v_rows > 0;
end;
$$;

-- begin_chat_turn: clients (reads auth.uid()). fail_chat_turn: service role.
revoke all on function public.begin_chat_turn(uuid, text) from public, anon, authenticated;
revoke all on function public.fail_chat_turn(uuid, text) from public, anon, authenticated;
grant execute on function public.begin_chat_turn(uuid, text) to authenticated;
grant execute on function public.fail_chat_turn(uuid, text) to service_role;
