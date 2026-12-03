-- Notes posting cron (B1, B2, AC5).
--
-- Installs pg_cron and pg_net outside schema public (zero extension functions
-- in public) and schedules post-notes every 2 hours from 12:00 through 04:00 UTC
-- using Vault secrets (project_url, service_role_key) created during bootstrap.
-- Guarded inside a DO block so local environments without cron/net/vault do
-- not fail migrations. Never commit real secrets here.

create schema if not exists extensions;

do $$
declare
  v_job_id bigint;
begin
  begin
    create extension if not exists pg_cron with schema extensions;
  exception when others then
    raise notice 'Skipping pg_cron installation: %', sqlerrm;
  end;

  begin
    create extension if not exists pg_net with schema extensions;
  exception when others then
    raise notice 'Skipping pg_net installation: %', sqlerrm;
  end;

  if to_regnamespace('cron') is null
     or to_regnamespace('net') is null
     or to_regclass('vault.decrypted_secrets') is null then
    raise notice 'Skipping post-notes-every-2h cron job: cron, net, or vault is not active.';
    return;
  end if;

  for v_job_id in
    select jobid from cron.job where jobname = 'post-notes-every-2h'
  loop
    perform cron.unschedule(v_job_id);
  end loop;

  perform cron.schedule(
    'post-notes-every-2h',
    '0 12,14,16,18,20,22,0,2,4 * * *',
    $cmd$
      select net.http_post(
        url := (select decrypted_secret from vault.decrypted_secrets where name = 'project_url')
               || '/functions/v1/post-notes',
        headers := jsonb_build_object(
          'Content-Type', 'application/json',
          'Authorization', 'Bearer ' || (select decrypted_secret from vault.decrypted_secrets where name = 'service_role_key')
        ),
        body := '{}'::jsonb
      )
      where exists (select 1 from vault.decrypted_secrets where name = 'project_url')
        and exists (select 1 from vault.decrypted_secrets where name = 'service_role_key');
    $cmd$
  );
end;
$$;
