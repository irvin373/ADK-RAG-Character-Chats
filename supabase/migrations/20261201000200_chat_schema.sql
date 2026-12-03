-- Chat schema: scenarios, per-user sessions/turns/messages/memory, moods,
-- image review log, and the private chat-images bucket.
--
-- Everything user-owned is readable only by its owner (own-row select RLS) and
-- written only by the service role / security-definer functions (added later).
-- No client insert/update/delete policies exist here except the memory "forget"
-- update. vector lives in schema `extensions`.

-- ---------------------------------------------------------------- scenarios

create table public.chat_scenarios (
  id uuid primary key default gen_random_uuid(),
  version_id uuid not null references public.story_versions(id) on delete cascade,
  character_id uuid not null references public.characters(id) on delete cascade,
  scenario_mode text not null default 'canon_adjacent'
    check (scenario_mode in ('canon_adjacent', 'noncanon', 'timeless')),
  slug text not null,
  title text not null,
  location text,
  player_role text not null default 'visitor',
  entry_event_id text references public.canon_events(id) on delete set null,
  story_time_order integer,
  opening_segments_json jsonb not null default '[]'::jsonb,
  is_canon_event boolean not null default false,
  active boolean not null default false,
  unique (version_id, slug)
);

-- ------------------------------------------------------------------- config

create table public.chat_config (
  id boolean primary key default true check (id),
  -- Hard ceiling per user per day. Bounds the model bill.
  max_turns_per_day integer not null default 100 check (max_turns_per_day >= 0),
  max_input_chars integer not null default 2000 check (max_input_chars > 0),
  updated_at timestamptz not null default now()
);

insert into public.chat_config (id) values (true) on conflict (id) do nothing;

-- -------------------------------------------------------------------- moods

create table public.chat_moods (
  slug text primary key,
  label text not null,
  dot_color text not null default '#34C759',
  sort_order integer not null default 0
);

insert into public.chat_moods (slug, label, dot_color, sort_order) values
  ('curious',    'Feeling curious',    '#34C759', 10),
  ('playful',    'Feeling playful',    '#34C759', 20),
  ('guarded',    'Feeling guarded',    '#FFB020', 30),
  ('warm',       'Feeling warm',       '#34C759', 40),
  ('restless',   'Feeling restless',   '#FFB020', 50),
  ('wounded',    'Feeling wounded',    '#FF6B6B', 60),
  ('cold',       'Feeling cold',       '#8E8E93', 70),
  ('amused',     'Feeling amused',     '#34C759', 80),
  ('conflicted', 'Feeling conflicted', '#FFB020', 90)
on conflict (slug) do nothing;

-- ----------------------------------------------------------------- sessions

create table public.chat_sessions (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  character_id uuid not null references public.characters(id) on delete cascade,
  scenario_id uuid references public.chat_scenarios(id) on delete set null,
  version_id uuid not null references public.story_versions(id) on delete cascade,
  title text,
  state text not null default 'active' check (state in ('active', 'archived')),
  mood text not null default 'curious' references public.chat_moods(slug),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create index chat_sessions_user_idx
  on public.chat_sessions (user_id, character_id, updated_at desc);

-- At most one active session per user, character and scenario.
create unique index chat_sessions_one_active_idx
  on public.chat_sessions (
    user_id,
    character_id,
    coalesce(scenario_id, '00000000-0000-0000-0000-000000000000'::uuid)
  )
  where state = 'active';

-- -------------------------------------------------------------------- turns

create table public.chat_turns (
  id uuid primary key default gen_random_uuid(),
  session_id uuid not null references public.chat_sessions(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  client_turn_id text not null,
  status text not null default 'pending'
    check (status in ('pending', 'completed', 'failed')),
  provider_request_id text,
  error_code text,
  created_at timestamptz not null default now(),
  settled_at timestamptz
);

create unique index chat_turns_idempotency
  on public.chat_turns (session_id, client_turn_id);
create index chat_turns_user_day_idx on public.chat_turns (user_id, created_at desc);

-- ----------------------------------------------------------------- messages

create table public.chat_messages (
  id uuid primary key default gen_random_uuid(),
  session_id uuid not null references public.chat_sessions(id) on delete cascade,
  turn_id uuid references public.chat_turns(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  role text not null check (role in ('user', 'assistant')),
  segments_json jsonb not null default '[]'::jsonb,
  raw_text text not null default '',
  status text not null default 'complete'
    check (status in ('streaming', 'complete', 'failed')),
  attachment_path text,
  attachment_width integer,
  attachment_height integer,
  created_at timestamptz not null default now(),
  constraint chat_messages_attachment_shape check (
    attachment_path is null
    or (attachment_width > 0 and attachment_height > 0)
  ),
  constraint chat_messages_attachment_user_only check (
    attachment_path is null or role = 'user'
  )
);

create index chat_messages_session_idx on public.chat_messages (session_id, created_at);
-- At most one user and one assistant message per turn, so a replayed or
-- concurrent attempt cannot store either twice. Full (not partial) so the
-- chat function can upsert on it; rows with a null turn_id stay distinct.
create unique index chat_messages_turn_role_key on public.chat_messages (turn_id, role);

-- ----------------------------------------------------------------- memories

create table public.user_memories (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  character_id uuid not null references public.characters(id) on delete cascade,
  session_id uuid references public.chat_sessions(id) on delete set null,
  memory_kind text not null
    check (memory_kind in ('fact', 'preference', 'agreement', 'shared_event')),
  content text not null,
  embedding extensions.vector(768),
  confidence real not null default 0.5 check (confidence between 0 and 1),
  importance real not null default 0.5 check (importance between 0 and 1),
  source_message_ids uuid[] not null default '{}',
  created_at timestamptz not null default now(),
  last_recalled_at timestamptz,
  expires_at timestamptz,
  deleted_at timestamptz
);

create index user_memories_live_idx
  on public.user_memories (user_id, character_id) where deleted_at is null;
create index user_memories_embedding_idx
  on public.user_memories using hnsw (embedding extensions.vector_cosine_ops)
  where deleted_at is null;

-- ------------------------------------------------------------ relationships

create table public.relationship_states (
  user_id uuid not null references auth.users(id) on delete cascade,
  character_id uuid not null references public.characters(id) on delete cascade,
  scenario_id uuid references public.chat_scenarios(id) on delete cascade,
  trust integer not null default 0 check (trust between -100 and 100),
  affection integer not null default 0 check (affection between -100 and 100),
  flags_json jsonb not null default '{}'::jsonb,
  updated_at timestamptz not null default now(),
  scenario_key uuid generated always as
    (coalesce(scenario_id, '00000000-0000-0000-0000-000000000000'::uuid)) stored,
  primary key (user_id, character_id, scenario_key)
);

-- ------------------------------------------------------------ image reviews

-- What the moderation pass decided for every image offered, refusals included.
-- Server-only: RLS on with no policies.
create table public.chat_image_reviews (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  session_id uuid references public.chat_sessions(id) on delete set null,
  verdict text not null check (verdict in ('allowed', 'refused', 'error')),
  reason text,
  attachment_path text,
  created_at timestamptz not null default now()
);

create index chat_image_reviews_user_idx
  on public.chat_image_reviews (user_id, created_at desc);

-- --------------------------------------------------------------------- view

create view public.chat_session_view
with (security_invoker = on) as
  select s.id,
         s.user_id,
         s.character_id,
         s.scenario_id,
         s.version_id,
         s.state,
         s.updated_at,
         s.mood,
         m.label as mood_label,
         m.dot_color as mood_dot
    from public.chat_sessions s
    join public.chat_moods m on m.slug = s.mood;

-- ---------------------------------------------------------------------- RLS

alter table public.chat_scenarios      enable row level security;
alter table public.chat_config         enable row level security;
alter table public.chat_moods          enable row level security;
alter table public.chat_sessions       enable row level security;
alter table public.chat_turns          enable row level security;
alter table public.chat_messages       enable row level security;
alter table public.user_memories       enable row level security;
alter table public.relationship_states enable row level security;
alter table public.chat_image_reviews  enable row level security;

create policy "scenarios are public" on public.chat_scenarios
  for select using (active);
create policy "chat config is readable" on public.chat_config
  for select using (true);
create policy "moods are public" on public.chat_moods
  for select using (true);

create policy "own sessions" on public.chat_sessions
  for select using (auth.uid() = user_id);
create policy "own messages" on public.chat_messages
  for select using (auth.uid() = user_id);
create policy "own turns" on public.chat_turns
  for select using (auth.uid() = user_id);
create policy "own relationship state" on public.relationship_states
  for select using (auth.uid() = user_id);
create policy "own memories" on public.user_memories
  for select using (auth.uid() = user_id and deleted_at is null);
-- No client update policy: forgetting goes through forget_memory() (security
-- definer, sets deleted_at only). A row-level update policy would let the
-- owner rewrite content, embedding, importance or undo a forget.

-- ------------------------------------------------------------------- bucket

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values (
  'chat-images',
  'chat-images',
  false,
  6291456,  -- 6 MB
  array['image/jpeg', 'image/png', 'image/webp']
)
on conflict (id) do update
  set public = false,
      file_size_limit = excluded.file_size_limit,
      allowed_mime_types = excluded.allowed_mime_types;

-- Owners read their own images (first path segment is the user id). There is
-- deliberately no insert/update/delete policy: uploads go through the service
-- role after moderation.
create policy "owners read their own chat images"
  on storage.objects for select
  to authenticated
  using (
    bucket_id = 'chat-images'
    and (storage.foldername(name))[1] = auth.uid()::text
  );
