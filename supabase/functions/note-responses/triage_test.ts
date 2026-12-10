import { assertEquals } from 'jsr:@std/assert@1';
import { selectNoteResponders, type TriageCandidate } from './triage.ts';

const edward: TriageCandidate = {
  character_id: 'c-edward',
  slug: 'edward',
  display_name: 'Edward Elric',
};

const alphonse: TriageCandidate = {
  character_id: 'c-alphonse',
  slug: 'alphonse',
  display_name: 'Alphonse Elric',
};

const third: TriageCandidate = {
  character_id: 'c-third',
  slug: 'mustang',
  display_name: 'Roy Mustang',
};

Deno.test('empty note or empty cast always returns []', () => {
  assertEquals(selectNoteResponders('', [edward, alphonse], { rng: () => 0.99 }), []);
  assertEquals(selectNoteResponders('   \n\t  ', [edward, alphonse], { rng: () => 0.99 }), []);
  assertEquals(selectNoteResponders('cant sleep rn', [], { rng: () => 0.99 }), []);
});

Deno.test('selects 0, 1, or 2 replies deterministically from rng and caps at 2', () => {
  const zero = selectNoteResponders('wide awake again', [edward, alphonse, third], {
    rng: () => 0.05,
  });
  assertEquals(zero.length, 0);

  const one = selectNoteResponders('wide awake again', [edward, alphonse, third], {
    rng: () => 0.4,
  });
  assertEquals(one.length, 1);

  const two = selectNoteResponders('wide awake again', [edward, alphonse, third], {
    rng: () => 0.9,
  });
  assertEquals(two.length, 2);
});

Deno.test('deduplicates repeated character_ids in cast', () => {
  const res = selectNoteResponders('wide awake', [edward, edward], { rng: () => 0.95 });
  assertEquals(res.length, 1);
  assertEquals(res[0].character_id, 'c-edward');
});

Deno.test('custom scorer prioritizes higher scores and excludes <= 0', () => {
  const res = selectNoteResponders('long night', [edward, alphonse, third], {
    rng: () => 0.9,
    scorer: (_note, c) => {
      if (c.character_id === 'c-third') return 10;
      if (c.character_id === 'c-alphonse') return 5;
      return 0;
    },
  });
  assertEquals(res.map((c) => c.character_id), ['c-third', 'c-alphonse']);
});

Deno.test('mentioning a character prioritizes them and replies even on low rng', () => {
  const res = selectNoteResponders('edward pls explain this', [alphonse, edward], {
    rng: () => 0.01,
  });
  assertEquals(res.length, 1);
  assertEquals(res[0].character_id, 'c-edward');
});
