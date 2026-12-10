// Guards the canon parser: 4 episodes / 14 scenes, exact source spans, and a
// character's assertion is never stored as a fact.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  classify, segment, verify, eventId, buildEvent,
  EXPECTED_EPISODES, EXPECTED_SCENES, SCENES_PER_EPISODE,
} from '../ingest-hbth.mjs';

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
