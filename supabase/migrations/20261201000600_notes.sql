-- Notes: characters' notes, the social world behind them, and "Your note".
--
-- Final definitions only (the reference built these over eight migrations).
--
--   character_notes            what a character is thinking; service-role
--                              written, live rows readable (24 h)
--   social_events (+participants)  the incident behind a note; server-only
--                              (RLS on, no policies: it holds what each
--                              character is hiding)
--   user_notes                 one live note per person, 100 chars, 24 h;
--                              writes only through RPCs
--   chat_messages.note_quote   the note a message is about, copied (notes
--                              expire); allowed on either side's message
--
-- A character's note is shown only to a user who has any chat_sessions row
-- with that character (V9 / C11). ensure_chat_session was ported with the
-- session functions. The posting cron is plan 4.

-- --------------------------------------------------------- character notes
create table public.character_notes (
  id uuid primary key default gen_random_uuid(),
  character_id uuid not null references public.characters(id) on delete cascade,
  kind text not null default 'text' check (kind in ('text', 'music')),
  body text,
  song_title text,
  artist text,
  -- The note this one answers, when a character picks up another's thread.
  replies_to uuid references public.character_notes(id) on delete set null,
  posted_at timestamptz not null default now(),
  expires_at timestamptz not null default now() + interval '24 hours',
  created_at timestamptz not null default now(),
  constraint character_notes_shape check (
    (kind = 'text'  and body is not null and length(btrim(body)) > 0)
    or
    (kind = 'music' and song_title is not null and artist is not null)
  ),
  -- A note has to fit its bubble: a hard limit, not a prompt hint.
  constraint character_notes_length check (
    (kind = 'text' and length(body) <= 60)
    or
    (kind = 'music' and length(song_title) <= 34 and length(artist) <= 34)
  )
);

create index character_notes_live_idx
  on public.character_notes (expires_at desc, posted_at desc);
create index character_notes_character_idx
  on public.character_notes (character_id, posted_at desc);

alter table public.character_notes enable row level security;

-- Server-only: RLS on, deliberately no client policy. A direct select would
-- bypass the V9/C11 rule (a note is shown only to someone who has opened a
-- conversation with the character); clients read through
-- live_character_notes(), which is security definer and enforces it.

-- ------------------------------------------------------------ social world
create table public.social_events (
  id uuid primary key default gen_random_uuid(),
  story_id bigint not null references public.stories(id) on delete cascade,
  -- What actually happened, third person; the objective record.
  summary text not null check (length(btrim(summary)) > 0),
  status text not null default 'ongoing' check (status in ('ongoing', 'resolved')),
  tone text not null default 'drama'
    check (tone in ('drama', 'petty', 'romantic', 'awkward', 'mundane', 'funny', 'vulnerable')),
  created_at timestamptz not null default now(),
  resolved_at timestamptz,
  last_referenced_at timestamptz not null default now()
);

create index social_events_live_idx
  on public.social_events (story_id, status, last_referenced_at desc);

create table public.social_event_participants (
  event_id uuid not null references public.social_events(id) on delete cascade,
  character_id uuid not null references public.characters(id) on delete cascade,
  role text not null default 'involved' check (role in ('involved', 'witness', 'unaware')),
  knows text,
  hiding text,
  stance text,
  primary key (event_id, character_id)
);

create index social_event_participants_character_idx
  on public.social_event_participants (character_id);

alter table public.character_notes
  add column event_id uuid references public.social_events(id) on delete set null;

create index character_notes_event_idx
  on public.character_notes (event_id, posted_at desc);

-- RLS on with no policies: server-only (the answer key for every note).
alter table public.social_events enable row level security;
alter table public.social_event_participants enable row level security;

-- ------------------------------------------------------------- user notes
create table public.user_notes (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  body text not null,
  posted_at timestamptz not null default now(),
  expires_at timestamptz not null,
  -- Stamped once, so a retry cannot buy a second round of replies.
  responses_at timestamptz,
  constraint user_notes_length check (char_length(body) between 1 and 100)
);

create index user_notes_live_idx on public.user_notes (user_id, posted_at desc);

alter table public.user_notes enable row level security;

-- Owner-only and read-only: lifetimes are server arithmetic, writes are RPCs.
create policy "user_notes_select_own" on public.user_notes
  for select using (auth.uid() = user_id);

-- ------------------------------------------------------------ note quote
-- The column means "the note this message is about"; role says whose it was.
-- No role restriction (the reference dropped it: replies to a user's note come
-- from the assistant).
alter table public.chat_messages add column note_quote text;

-- -------------------------------------------------------------- functions
-- The caller's visible character notes: newest live note per active
-- character, only for characters the caller has any chat_sessions row with
-- (any state). security definer because the tone comes from social_events,
-- which is server-only; the auth.uid() filter keeps it caller-scoped, and a
-- caller with no subject matches nothing.
create function public.live_character_notes()
returns table (
  id uuid,
  character_id uuid,
  character_slug text,
  character_name text,
  portrait_asset text,
  kind text,
  body text,
  song_title text,
  artist text,
  posted_at timestamptz,
  tone text
)
language sql
security definer
stable
set search_path = public
as $$
  select *
    from (
      select distinct on (n.character_id)
             n.id, n.character_id, c.slug, c.display_name, c.portrait_asset,
             n.kind, n.body, n.song_title, n.artist, n.posted_at, e.tone
        from public.character_notes n
        join public.characters c on c.id = n.character_id
        left join public.social_events e on e.id = n.event_id
       where n.expires_at > now()
         and c.active
         and exists (
           select 1 from public.chat_sessions s
            where s.character_id = n.character_id
              and s.user_id = auth.uid()
         )
       order by n.character_id, n.posted_at desc
    ) newest
   order by newest.posted_at desc;
$$;

create function public.my_note()
returns table (
  id uuid,
  body text,
  posted_at timestamptz,
  expires_at timestamptz,
  answered boolean
)
language sql
security invoker
stable
set search_path = public
as $$
  select n.id, n.body, n.posted_at, n.expires_at, n.responses_at is not null
    from public.user_notes n
   where n.user_id = auth.uid()
     and n.expires_at > now()
   order by n.posted_at desc
   limit 1;
$$;

create function public.post_my_note(p_body text)
returns uuid
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid uuid := auth.uid();
  v_body text := btrim(p_body);
  v_recent integer;
  v_id uuid;
begin
  if v_uid is null then
    raise exception 'not_authenticated';
  end if;
  if v_body is null or v_body = '' or char_length(v_body) > 100 then
    raise exception 'invalid_note';
  end if;

  -- Each note buys a round of generated replies: ten an hour is far above
  -- anyone writing in earnest and far below a script.
  select count(*) into v_recent
    from public.user_notes
   where user_id = v_uid and posted_at > now() - interval '1 hour';
  if v_recent >= 10 then
    raise exception 'too_many_notes';
  end if;

  -- Replace rather than update: the old note was posted and answered.
  update public.user_notes
     set expires_at = now()
   where user_id = v_uid and expires_at > now();

  insert into public.user_notes (user_id, body, expires_at)
  values (v_uid, v_body, now() + interval '24 hours')
  returning id into v_id;

  return v_id;
end;
$$;

create function public.delete_my_note()
returns void
language sql
security definer
set search_path = public
as $$
  delete from public.user_notes
   where user_id = auth.uid() and expires_at > now();
$$;

-- Service role: claims a note so the answer round happens at most once.
create function public.mark_note_answered(p_note_id uuid)
returns boolean
language plpgsql
security definer
set search_path = public
as $$
declare
  v_claimed boolean;
begin
  update public.user_notes
     set responses_at = now()
   where id = p_note_id and responses_at is null
  returning true into v_claimed;
  return coalesce(v_claimed, false);
end;
$$;

-- Service role: the character's live note and the incident behind it, as the
-- character understands it (includes what they are hiding).
create function public.character_social_context(p_character_id uuid)
returns table (
  note_body text,
  note_kind text,
  note_posted_at timestamptz,
  event_summary text,
  event_tone text,
  what_i_know text,
  what_i_am_hiding text,
  my_stance text,
  my_role text
)
language sql
security definer
stable
set search_path = public
as $$
  select n.body, n.kind, n.posted_at,
         e.summary, e.tone,
         p.knows, p.hiding, p.stance, p.role
    from public.character_notes n
    left join public.social_events e on e.id = n.event_id
    left join public.social_event_participants p
           on p.event_id = e.id and p.character_id = n.character_id
   where n.character_id = p_character_id
     and n.expires_at > now()
   order by n.posted_at desc
   limit 1;
$$;

-- ----------------------------------------------------------------- grants
revoke all on function public.live_character_notes() from public, anon, authenticated;
revoke all on function public.my_note() from public, anon, authenticated;
revoke all on function public.post_my_note(text) from public, anon, authenticated;
revoke all on function public.delete_my_note() from public, anon, authenticated;
revoke all on function public.mark_note_answered(uuid) from public, anon, authenticated;
revoke all on function public.character_social_context(uuid) from public, anon, authenticated;

grant execute on function public.live_character_notes() to authenticated;
grant execute on function public.my_note() to authenticated;
grant execute on function public.post_my_note(text) to authenticated;
grant execute on function public.delete_my_note() to authenticated;
grant execute on function public.mark_note_answered(uuid) to service_role;
grant execute on function public.character_social_context(uuid) to service_role;
