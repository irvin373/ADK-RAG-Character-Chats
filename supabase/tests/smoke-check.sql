-- Smoke check: the local database is reachable and the runner works.
-- Self-rolling-back: the report is raised as the exception message.
--
--   supabase db query --local -f supabase/tests/smoke-check.sql
do $$
declare
  v_report text := E'\nSMOKE CHECK\n';
  v_one integer;
begin
  select 1 into v_one;
  v_report := v_report || case when v_one = 1
    then E'PASS: database reachable\n'
    else E'FAIL: database not reachable\n' end;
  raise exception '%', v_report;
end;
$$;
