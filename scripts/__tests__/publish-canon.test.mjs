import { test } from 'node:test';
import assert from 'node:assert/strict';
import { load, build } from '../publish-canon.mjs';

const data = load();
const sql = build(data, { approve: true });
const draft = build(data, { approve: false });

test('resolves the story with an upsert on stories(slug)', () => {
  assert.match(sql, /insert into public\.stories \(slug, title\)/);
  assert.match(sql, /on conflict \(slug\) do update/);
  assert.match(sql, /\$q\$hired-by-the-heir\$q\$/);
  assert.match(sql, /\$q\$Hired by the Heir\$q\$/);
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

test('active = true for exactly vikar and agon', () => {
  const inserts = [...sql.matchAll(/insert into public\.characters \(story_id, slug, display_name, active\)\s+values \(v_story, \$q\$(\w+)\$q\$, [\s\S]*?, (true|false)\)/g)];
  assert.deepEqual(inserts.map((m) => [m[1], m[2]]), [['vikar', 'true'], ['agon', 'true']]);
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

test('chunk count matches the 88 expected rows', () => {
  assert.equal([...sql.matchAll(/insert into public\.rag_chunks/g)].length, 88);
});
