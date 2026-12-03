-- "Report this reply" (spec C16).
--
-- Insert-only for clients: a user may file a report for a message in a
-- session they own. There is deliberately NO select/update/delete policy
-- and no such grant; reports are read by the service role only. A client
-- insert must therefore not request RETURNING.

create table public.message_reports (
  id uuid primary key default gen_random_uuid(),
  reporter_id uuid not null references auth.users(id) on delete cascade,
  message_id uuid not null references public.chat_messages(id) on delete cascade,
  session_id uuid not null references public.chat_sessions(id) on delete cascade,
  reason text not null check (char_length(reason) between 1 and 500),
  created_at timestamptz not null default now()
);

create index message_reports_message_idx on public.message_reports (message_id);
create index message_reports_session_idx on public.message_reports (session_id);
create index message_reports_reporter_idx on public.message_reports (reporter_id);

alter table public.message_reports enable row level security;

revoke all on public.message_reports from public, anon, authenticated;
grant insert on public.message_reports to authenticated;

-- The caller reports as themselves, in a session they own, about a message
-- that belongs to that session (no reporting arbitrary message ids).
create policy message_reports_insert_own on public.message_reports
  for insert to authenticated
  with check (
    reporter_id = (select auth.uid())
    and exists (
      select 1 from public.chat_sessions s
       where s.id = message_reports.session_id
         and s.user_id = (select auth.uid())
    )
    and exists (
      select 1 from public.chat_messages m
       where m.id = message_reports.message_id
         and m.session_id = message_reports.session_id
    )
  );
