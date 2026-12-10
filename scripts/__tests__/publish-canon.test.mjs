import { test } from 'node:test';
import assert from 'node:assert/strict';
import { load, build } from '../publish-canon.mjs';

const data = load();
const sql = build(data, { approve: true });
const draft = build(data, { approve: false });

test('resolves the story with an upsert on stories(slug)', () => {
  assert.match(sql, /insert into public\.stories \(slug, title\)/);
  assert.match(sql, /on conflict \(slug\) do update/);
  assert.match(sql, /\$q\$fullmetal-alchemist\$q\$/);
  assert.match(sql, /\$q\$Fullmetal Alchemist\$q\$/);
  assert.match(sql, /insert into public\.story_versions \(story_id,/);
});

test('contains no unlock_episode and no series', () => {
  assert.doesNotMatch(sql, /unlock_episode/);
  assert.doesNotMatch(sql, /series/i);
});

test('embedding model is gemini-embedding-001', () => {
  assert.match(sql, /\$q\$gemini-embedding-001\$q\$, 'v1'/);
  assert.doesNotMatch(sql, /text-embedding-004/);
});

test('active = true for exactly edward and alphonse', () => {
  const inserts = [...sql.matchAll(/insert into public\.characters \(story_id, slug, display_name, active\)\s+values \(v_story, \$q\$(\w+)\$q\$, [\s\S]*?, (true|false)\)/g)];
  assert.deepEqual(inserts.map((m) => [m[1], m[2]]), [['edward', 'true'], ['alphonse', 'true']]);
  assert.doesNotMatch(draft.replace(/insert into public\.characters[\s\S]*?returning/g, ''), /active = true/);
  assert.equal([...draft.matchAll(/, false\)\s+on conflict \(story_id, slug\)/g)].length, 2);
});

test('deletes the version chunks before reinserting', () => {
  const del = sql.indexOf('delete from public.rag_chunks where version_id = v_version');
  const ins = sql.indexOf('insert into public.rag_chunks');
  assert.ok(del > 0 && ins > del);
});

test('re-publishing is idempotent: spans and dialogue are cleared first', () => {
  assert.match(sql, /delete from public\.source_spans where document_id = v_doc/);
  assert.match(sql, /delete from public\.dialogue_examples where version_id = v_version/);
});

test('chunk count matches the 41 expected rows', () => {
  // 8 scene summaries, 9 facts, 24 dialogue lines.
  assert.equal([...sql.matchAll(/insert into public\.rag_chunks/g)].length, 41);
});

test('every fact points at an existing event', () => {
  const ids = new Set(data.events.map((e) => e.id));
  for (const f of data.facts) assert.ok(ids.has(f.event_id), f.id);
});

test('chronology is a strict sequence and each scene has a hashed span', () => {
  assert.deepEqual(data.events.map((e) => e.chronology_order), data.events.map((_, i) => i + 1));
  for (const e of data.events) assert.match(e.source_spans[0].text_hash, /^[0-9a-f]{64}$/);
});
