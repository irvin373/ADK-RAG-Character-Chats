-- Function privilege audit (spec V12, AC2): reads pg_proc.proacl for every
-- function in schema public. Extension members are excluded (ruling R1).
-- Trigger functions are excluded from the two lists but must not be
-- executable by anon or authenticated (ruling R5). fail_chat_turn is
-- service-role only (ruling R9). A NULL proacl means the default ACL, which
-- grants EXECUTE to PUBLIC, and counts as a failure.
-- Self-rolling-back; the report is raised as the exception message.

do $$
declare
  v_report text := E'\nPRIVILEGES CHECK\n';
  v_auth_list text[] := array[
    'start_chat_session', 'mark_session_read', 'recent_conversations',
    'delete_chat_session', 'forget_memory', 'begin_chat_turn',
    'live_character_notes', 'my_note', 'post_my_note', 'delete_my_note'];
  v_service_list text[] := array[
    'ensure_chat_session', 'search_canon', 'search_user_memories',
    'character_social_context', 'log_generation', 'mark_note_answered',
    'fail_chat_turn'];
  r record;
  v_name text;
  v_public boolean;
  v_anon boolean;
  v_auth boolean;
  v_service boolean;
  v_problems text;
  v_triggers integer := 0;
  v_missing integer := 0;
  v_ext_fns integer;
begin
  for r in
    select p.oid, p.proname, p.proowner, p.proacl, p.prosecdef, p.proconfig,
           p.oid::regprocedure::text as sig,
           p.prorettype = 'trigger'::regtype as is_trigger
      from pg_proc p
     where p.pronamespace = 'public'::regnamespace
       and not exists (
         select 1 from pg_depend d
          where d.classid = 'pg_proc'::regclass and d.objid = p.oid and d.deptype = 'e')
     order by p.proname, p.oid
  loop
    -- Effective ACL: a NULL proacl is the default (PUBLIC may execute).
    select coalesce(bool_or(a.grantee = 0 and a.privilege_type = 'EXECUTE'), false)
      into v_public
      from aclexplode(coalesce(r.proacl, acldefault('f', r.proowner))) a;
    select coalesce(bool_or(a.privilege_type = 'EXECUTE'), false) into v_anon
      from aclexplode(coalesce(r.proacl, acldefault('f', r.proowner))) a
     where a.grantee = 'anon'::regrole;
    v_auth := has_function_privilege('authenticated', r.oid, 'EXECUTE');
    v_service := has_function_privilege('service_role', r.oid, 'EXECUTE');
    -- anon through any path (direct grant, PUBLIC, role membership).
    v_anon := v_anon or has_function_privilege('anon', r.oid, 'EXECUTE');

    v_problems := '';
    if r.proacl is null then
      v_problems := v_problems || ' proacl is NULL (default PUBLIC execute);';
    end if;
    if v_public then
      v_problems := v_problems || ' PUBLIC has EXECUTE;';
    end if;
    if v_anon then
      v_problems := v_problems || ' anon has EXECUTE;';
    end if;

    if r.is_trigger then
      v_triggers := v_triggers + 1;
      if v_auth then
        v_problems := v_problems || ' authenticated has EXECUTE on a trigger function;';
      end if;
      v_report := v_report || case when v_problems = ''
        then format(E'PASS: trigger function %s not executable by anon/authenticated\n', r.sig)
        else format(E'FAIL: trigger function %s:%s\n', r.sig, v_problems) end;
      continue;
    end if;

    if r.proname = any (v_auth_list) then
      if not v_auth then
        v_problems := v_problems || ' authenticated lacks EXECUTE;';
      end if;
      v_report := v_report || case when v_problems = ''
        then format(E'PASS: %s executable by authenticated only (not anon, not PUBLIC)\n', r.sig)
        else format(E'FAIL: %s:%s\n', r.sig, v_problems) end;
    elsif r.proname = any (v_service_list) then
      if v_auth then
        v_problems := v_problems || ' authenticated has EXECUTE;';
      end if;
      if not v_service then
        v_problems := v_problems || ' service_role lacks EXECUTE;';
      end if;
      v_report := v_report || case when v_problems = ''
        then format(E'PASS: %s is service-role only\n', r.sig)
        else format(E'FAIL: %s:%s\n', r.sig, v_problems) end;
    else
      v_report := v_report || format(
        E'FAIL: %s is in neither the authenticated nor the service-only list\n', r.sig);
    end if;

    -- A security definer function must pin its search_path.
    if r.prosecdef then
      v_report := v_report || case
        when exists (select 1 from unnest(coalesce(r.proconfig, '{}'::text[])) c
                      where c like 'search_path=%')
        then format(E'PASS: %s is security definer with a pinned search_path\n', r.sig)
        else format(E'FAIL: %s is security definer without a pinned search_path\n', r.sig) end;
    end if;
  end loop;

  v_report := v_report || format(E'PASS: %s trigger function(s) in public audited separately\n', v_triggers);

  -- Every listed function must exist (a rename must not silently drop it).
  foreach v_name in array v_auth_list || v_service_list loop
    if not exists (select 1 from pg_proc where pronamespace = 'public'::regnamespace
                                          and proname = v_name) then
      v_report := v_report || format(E'FAIL: listed function %s does not exist\n', v_name);
      v_missing := v_missing + 1;
    end if;
  end loop;
  if v_missing = 0 then
    v_report := v_report || format(E'PASS: all %s listed functions exist\n',
      cardinality(v_auth_list) + cardinality(v_service_list));
  end if;

  -- The R1 exclusion above must not hide an extension installed into public:
  -- extensions live in schema "extensions", so public has no member functions.
  select count(*) into v_ext_fns
    from pg_proc p
    join pg_depend d on d.classid = 'pg_proc'::regclass and d.objid = p.oid
                    and d.deptype = 'e'
   where p.pronamespace = 'public'::regnamespace;
  v_report := v_report || case when v_ext_fns = 0
    then E'PASS: 0 extension-member functions in schema public\n'
    else format(E'FAIL: %s extension-member functions in schema public\n', v_ext_fns) end;

  raise exception '%', v_report;
end;
$$;
