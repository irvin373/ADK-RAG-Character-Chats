-- Character note length caps (ported from the reference note-length-check).
-- Self-rolling-back: the report is raised as the exception message.

do $$
declare
  v_report text := E'\nNOTE LENGTH CAP\n';
  v_story bigint;
  v_char uuid;
begin
  insert into public.stories (slug, title) values ('__nl_story__', 'NL Story')
  returning id into v_story;
  insert into public.characters (story_id, slug, display_name, active)
  values (v_story, '__nl_char__', 'NL Character', true) returning id into v_char;

  begin
    insert into public.character_notes (character_id, kind, body)
    values (v_char, 'text', repeat('x', 61));
    v_report := v_report || E'FAIL: a 61-character note was accepted\n';
  exception when check_violation then
    v_report := v_report || E'PASS: 61 characters refused\n';
  end;

  begin
    insert into public.character_notes (character_id, kind, body)
    values (v_char, 'text', repeat('x', 60));
    v_report := v_report || E'PASS: exactly 60 accepted\n';
  exception when others then
    v_report := v_report || format(E'FAIL: 60 refused (%s)\n', sqlerrm);
  end;

  begin
    insert into public.character_notes (character_id, kind, song_title, artist)
    values (v_char, 'music', repeat('s', 35), 'ok');
    v_report := v_report || E'FAIL: a 35-character song title was accepted\n';
  exception when check_violation then
    v_report := v_report || E'PASS: an over-long song title is refused\n';
  end;

  begin
    insert into public.character_notes (character_id, kind, song_title, artist)
    values (v_char, 'music', 'ok', repeat('a', 35));
    v_report := v_report || E'FAIL: a 35-character artist was accepted\n';
  exception when check_violation then
    v_report := v_report || E'PASS: an over-long artist is refused\n';
  end;

  raise exception '%', v_report;   -- rolls the whole thing back
end;
$$;
