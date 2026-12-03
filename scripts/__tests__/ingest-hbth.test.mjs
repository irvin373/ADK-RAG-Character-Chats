// Guards the canon parser: 4 episodes / 14 scenes, exact source spans, and a
// character's assertion is never stored as a fact.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { join } from 'node:path';
import {
  classify, segment, verify, eventId, buildEvent,
  EXPECTED_EPISODES, EXPECTED_SCENES, SCENES_PER_EPISODE,
} from '../ingest-hbth.mjs';

const CONTENT = 'content/hired-by-the-heir/production-v1';
const readEvent = (id) => JSON.parse(readFileSync(join(CONTENT, 'events', `${id}.json`), 'utf8'));
const EVENT_IDS = SCENES_PER_EPISODE.flatMap((n, i) =>
  Array.from({ length: n }, (_, j) => eventId(i + 1, j + 1)));

/** Synthetic outline with the approved 4+4+3+3 shape, in the DOCX conventions. */
function sampleParagraphs() {
  const out = [];
  SCENES_PER_EPISODE.forEach((n, i) => {
    out.push(`EPISODE ${i + 1}: Title ${i + 1}`, 'A logline.', '[INT]');
    for (let s = 1; s <= n; s++) {
      out.push(`SCENE ${s}. Place ${i + 1}.${s}`, 'The hall is quiet.', "AGON I don't care.", 'VIKAR (flat) Fine.', '[AGON OS] Why.');
    }
  });
  return out;
}

test('segmenting the sample yields 4 episodes and 14 scenes', () => {
  const eps = segment(sampleParagraphs());
  assert.equal(eps.length, EXPECTED_EPISODES);
  assert.equal(eps.reduce((n, e) => n + e.scenes.length, 0), EXPECTED_SCENES);
  assert.deepEqual(eps.map((e) => e.scenes.length), [4, 4, 3, 3]);
  assert.deepEqual(verify(eps), []);
});

test('verify reports a wrong shape', () => {
  const eps = segment(sampleParagraphs().slice(0, 20));
  assert.ok(verify(eps).length > 0);
});

test('classify: speaker is never a name plus a stray pronoun', () => {
  assert.deepEqual(classify("AGON I don't care."), { kind: 'dialogue', speaker: 'AGON', parenthetical: null, text: "I don't care." });
  assert.equal(classify('KING ARGONUS Enough.').speaker, 'KING ARGONUS');
  assert.equal(classify('[AGON OS] Why.').kind, 'inner_monologue');
  assert.equal(classify('[INT]').kind, 'marker');
  assert.equal(classify('The hall is quiet.').kind, 'action');
});

test('buildEvent carries a span hash and no unrequested approval', () => {
  const paras = sampleParagraphs();
  const ep = segment(paras)[0];
  const e = buildEvent(ep, ep.scenes[0], paras);
  assert.equal(e.id, 'E01_S01');
  assert.match(e.source_spans[0].text_hash, /^[0-9a-f]{64}$/);
  assert.equal(e.status, 'draft');
  assert.deepEqual(e.atomic_facts, []);
});

test('produced all 14 scene records across 4 episodes', () => {
  assert.equal(EVENT_IDS.length, 14);
  for (const id of EVENT_IDS) assert.ok(existsSync(join(CONTENT, 'events', `${id}.json`)), id);
});

test('manifest records the 4+4+3+3 shape and a source hash', () => {
  const m = JSON.parse(readFileSync(join(CONTENT, 'manifest.json'), 'utf8'));
  assert.equal(m.counts.episodes, 4);
  assert.equal(m.counts.scenes, 14);
  assert.deepEqual(m.episodes.map((e) => e.scenes), [4, 4, 3, 3]);
  assert.match(m.source_document.sha256, /^[0-9a-f]{64}$/);
  assert.equal(m.status, 'draft');
});

test('every event carries a source span with a content hash', () => {
  for (const id of EVENT_IDS) {
    const e = readEvent(id);
    assert.equal(e.source_spans.length, 1);
    const s = e.source_spans[0];
    assert.ok(s.paragraph_end >= s.paragraph_start);
    assert.match(s.text_hash, /^[0-9a-f]{64}$/);
    assert.equal(s.episode, e.episode);
    assert.equal(s.scene, e.scene);
  }
});

test('chronology is a strict sequence in document order', () => {
  assert.deepEqual(EVENT_IDS.map((id) => readEvent(id).chronology_order), Array.from({ length: 14 }, (_, i) => i + 1));
});

test('nothing is auto-approved and no facts are invented', () => {
  for (const id of EVENT_IDS) {
    const e = readEvent(id);
    assert.equal(e.status, 'draft');
    assert.deepEqual(e.atomic_facts, []);
  }
});

test('dialogue lines are speaker-attributed; speakers are the known cast', () => {
  const CAST = ['AGON', 'VIKAR', 'KING ARGONUS', 'QUEEN HELENA', 'BRADIS'];
  const seen = new Set();
  for (const id of EVENT_IDS) {
    for (const l of readEvent(id).dialogue) {
      assert.ok(l.speaker.length > 0);
      assert.ok(Number.isInteger(l.paragraph));
      assert.ok(['dialogue', 'inner_monologue'].includes(l.kind));
      seen.add(l.speaker);
    }
  }
  assert.deepEqual([...seen].sort(), [...CAST].sort());
});

test('E04_S02 is the bluff scene and stores no intimacy fact', () => {
  const e = readEvent('E04_S02');
  assert.match(e.summary, /falsely claims/i);
  assert.match(e.title, /BLUFF/i);
  assert.doesNotMatch(JSON.stringify(e.atomic_facts), /"truth_status"\s*:\s*"true"/);
});

test('the midnight rose is a real Episode 2 event', () => {
  const e = readEvent('E02_S04');
  assert.equal(e.episode, 2);
  assert.match(e.title, /MIDNIGHT ROSE/i);
});
