-- Story canon: approved story content, provenance, and retrieval index.
--
-- Canon is editorially approved content, not user data. It is written only by
-- the service role (ingestion scripts); clients cannot read or write canon
-- tables at all. Only `characters` is public-read (active rows), so the
-- picker works for guests. User-owned chat data lives in a separate migration.
--
-- Truth is not a character's assertion. canon_facts.truth_status records whether
-- a claim is objectively true; fact_kind records what sort of claim it is. An
-- in-story claim is stored as an attributed_statement with truth_status 'false',
-- plus the objective fact that the speaker made it.

create schema if not exists extensions;
create extension if not exists vector with schema extensions;

-- Embedding dimension is pinned here because ingestion and query must agree
-- forever - changing it means re-embedding everything. 768 = Gemini
-- gemini-embedding-001 (output dimensionality 768, vectors normalised before storage).

-- --------------------------------------------------------------------- story

create table public.stories (
  id bigint generated always as identity primary key,
  slug text not null unique,
  title text not null,
  created_at timestamptz not null default now()
);

-- ---------------------------------------------------------------- provenance

create table public.story_versions (
  id uuid primary key default gen_random_uuid(),
  story_id bigint not null references public.stories(id) on delete cascade,
  version_label text not null,
  status text not null default 'draft' check (status in ('draft', 'approved', 'archived')),
  source_document_hash text,
  published_at timestamptz,
  created_at timestamptz not null default now(),
  unique (story_id, version_label)
);

-- At most one approved version per story: the active production canon.
create unique index story_versions_one_approved
  on public.story_versions (story_id) where status = 'approved';

create table public.source_documents (
  id uuid primary key default gen_random_uuid(),
  version_id uuid not null references public.story_versions(id) on delete cascade,
  filename text not null,
  sha256 text not null,
  source_type text not null check (source_type in ('docx', 'pdf', 'manual')),
  uploaded_at timestamptz not null default now(),
  unique (version_id, sha256)
);

-- A span is the exact paragraph range a claim came from, so every canon
-- assertion can be traced back to the script rather than trusted.
create table public.source_spans (
  id uuid primary key default gen_random_uuid(),
  document_id uuid not null references public.source_documents(id) on delete cascade,
  episode integer not null,
  scene integer not null,
  paragraph_start integer not null,
  paragraph_end integer not null,
  text_hash text not null,
  created_at timestamptz not null default now(),
  check (paragraph_end >= paragraph_start)
);

create index source_spans_document_idx on public.source_spans (document_id, episode, scene);

-- ---------------------------------------------------------------- characters

create table public.characters (
  id uuid primary key default gen_random_uuid(),
  story_id bigint not null references public.stories(id) on delete cascade,
  slug text not null,
  display_name text not null,
  portrait_asset text,
  active boolean not null default false,
  created_at timestamptz not null default now(),
  unique (story_id, slug)
);

-- Persona is loaded directly by id, never by vector search - a character's
-- voice must not drift with retrieval results.
create table public.character_profiles (
  character_id uuid not null references public.characters(id) on delete cascade,
  version_id uuid not null references public.story_versions(id) on delete cascade,
  identity_json jsonb not null default '{}'::jsonb,
  persona_json jsonb not null default '{}'::jsonb,
  speech_style_json jsonb not null default '{}'::jsonb,
  motivations_json jsonb not null default '{}'::jsonb,
  boundaries_json jsonb not null default '{}'::jsonb,
  approved_at timestamptz,
  primary key (character_id, version_id)
);

-- --------------------------------------------------------------------- canon

create table public.canon_events (
  id text primary key,                         -- E01_S01 ... stable, not a display title
  version_id uuid not null references public.story_versions(id) on delete cascade,
  episode integer not null,
  scene integer not null,
  title text not null,
  summary text not null,
  location text,
  participants text[] not null default '{}',
  chronology_order integer not null,
  source_span_id uuid references public.source_spans(id) on delete set null,
  approval_status text not null default 'draft'
    check (approval_status in ('draft', 'approved', 'rejected')),
  created_at timestamptz not null default now(),
  unique (version_id, episode, scene)
);

create index canon_events_version_order_idx
  on public.canon_events (version_id, chronology_order);

create table public.canon_facts (
  id text primary key,
  event_id text not null references public.canon_events(id) on delete cascade,
  subject_id text not null,
  predicate text not null,
  object_json jsonb not null default '{}'::jsonb,
  -- What sort of claim this is. An assertion by a character is not a fact.
  fact_kind text not null
    check (fact_kind in ('objective_fact', 'attributed_statement', 'belief', 'emotion', 'inference')),
  -- Whether it is actually true, independent of who said it.
  truth_status text not null default 'unverified'
    check (truth_status in ('true', 'false', 'unresolved', 'unverified')),
  attributed_to text,
  evidence_span_id uuid references public.source_spans(id) on delete set null,
  review_status text not null default 'pending_editor_review'
    check (review_status in ('pending_editor_review', 'approved', 'rejected')),
  approved_at timestamptz
);

create index canon_facts_event_idx on public.canon_facts (event_id);

-- What a character knows and when they learned it. Prevents a character
-- answering with information from a scene they have not reached.
create table public.character_knowledge (
  id uuid primary key default gen_random_uuid(),
  character_id uuid not null references public.characters(id) on delete cascade,
  fact_id text not null references public.canon_facts(id) on delete cascade,
  acquired_at_event_id text references public.canon_events(id) on delete set null,
  knowledge_kind text not null
    check (knowledge_kind in ('knows', 'believes', 'suspects', 'does_not_know')),
  valid_from_order integer,
  valid_until_order integer,
  evidence_span_id uuid references public.source_spans(id) on delete set null,
  unique (character_id, fact_id)
);

create index character_knowledge_lookup_idx
  on public.character_knowledge (character_id, valid_from_order);

create table public.canon_relationships (
  id uuid primary key default gen_random_uuid(),
  version_id uuid not null references public.story_versions(id) on delete cascade,
  subject_character_id uuid not null references public.characters(id) on delete cascade,
  object_character_id uuid not null references public.characters(id) on delete cascade,
  relation_type text not null,
  status text not null default 'active',
  start_event_id text references public.canon_events(id) on delete set null,
  end_event_id text references public.canon_events(id) on delete set null,
  description text,
  evidence_span_id uuid references public.source_spans(id) on delete set null
);

create table public.world_lore (
  id uuid primary key default gen_random_uuid(),
  version_id uuid not null references public.story_versions(id) on delete cascade,
  topic text not null,
  content text not null,
  source_span_id uuid references public.source_spans(id) on delete set null,
  approved_at timestamptz,
  unique (version_id, topic)
);

create table public.dialogue_examples (
  id uuid primary key default gen_random_uuid(),
  version_id uuid not null references public.story_versions(id) on delete cascade,
  character_id uuid not null references public.characters(id) on delete cascade,
  event_id text references public.canon_events(id) on delete set null,
  quote_text text not null,
  context text,
  intent_tags text[] not null default '{}',
  evidence_span_id uuid references public.source_spans(id) on delete set null,
  approved_at timestamptz
);

create index dialogue_examples_character_idx
  on public.dialogue_examples (version_id, character_id);

-- ----------------------------------------------------------------- retrieval

-- One row per retrievable unit. Deliberately short, meaningful units (a scene
-- summary, one fact, one perspective) rather than fixed-size blind chunks.
create table public.rag_chunks (
  id uuid primary key default gen_random_uuid(),
  version_id uuid not null references public.story_versions(id) on delete cascade,
  record_type text not null
    check (record_type in ('event_summary', 'fact', 'perspective', 'lore', 'dialogue')),
  record_id text not null,
  character_id uuid references public.characters(id) on delete cascade,
  content text not null,
  content_hash text not null,
  embedding_model text not null,
  embedding_version text not null,
  embedding extensions.vector(768),
  -- Generated so it can never drift from content.
  search_tsv tsvector generated always as (to_tsvector('english', content)) stored,
  -- Carried so retrieval can filter by scenario story time before ranking.
  chronology_order integer,
  metadata jsonb not null default '{}'::jsonb,
  approved_at timestamptz,
  unique (version_id, record_type, record_id, embedding_version)
);

create index rag_chunks_embedding_idx
  on public.rag_chunks using hnsw (embedding extensions.vector_cosine_ops);
create index rag_chunks_tsv_idx on public.rag_chunks using gin (search_tsv);
create index rag_chunks_prefilter_idx
  on public.rag_chunks (version_id, chronology_order);

-- ----------------------------------------------------------------------- RLS
-- Every table has RLS enabled. Canon tables get no policy on purpose: canon
-- text, facts, knowledge and embeddings are prompt material, and exposing them
-- would let a client reconstruct the retrieval corpus. Edge functions read them
-- with the service role (which bypasses RLS), and ingestion writes the same way.

alter table public.stories enable row level security;
alter table public.story_versions enable row level security;
alter table public.source_documents enable row level security;
alter table public.source_spans enable row level security;
alter table public.characters enable row level security;
alter table public.character_profiles enable row level security;
alter table public.canon_events enable row level security;
alter table public.canon_facts enable row level security;
alter table public.character_knowledge enable row level security;
alter table public.canon_relationships enable row level security;
alter table public.world_lore enable row level security;
alter table public.dialogue_examples enable row level security;
alter table public.rag_chunks enable row level security;

-- Readable by anyone: the character picker is browsed by guests. Playability
-- (characters.active) is a picker-query filter, not an RLS rule, so a deactivated
-- character stays visible to existing sessions and notes. No client write policy.
create policy "characters are public" on public.characters
  for select using (true);
