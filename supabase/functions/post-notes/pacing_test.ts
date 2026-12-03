import { assertEquals, assertNotEquals } from 'jsr:@std/assert@1';
import {
  DWELL_MS,
  MAX_UNRELATED_POSTS_PER_RUN,
  type PacingCharacter,
  type PacingEvent,
  type PacingNote,
  planPostNotesRun,
  QUIET_STRETCH_MS,
  shuffleCast,
} from './pacing.ts';

const NOW = new Date('2026-12-03T16:00:00.000Z');
const ago = (ms: number) => new Date(NOW.getTime() - ms).toISOString();

const cast: PacingCharacter[] = [
  { id: 'c1', story_id: 1 },
  { id: 'c2', story_id: 1 },
  { id: 'c3', story_id: 1 },
];

Deno.test('empty cast returns empty_cast skip', () => {
  const plan = planPostNotesRun({
    cast: [],
    recentNotes: [],
    ongoingEvents: [],
    options: { now: NOW, rng: () => 0.1 },
  });
  assertEquals(plan.shouldPost, false);
  assertEquals(plan.reason, 'empty_cast');
  assertEquals(plan.maxUnrelatedPosts, 0);
});

Deno.test('4h dwell skips when all characters posted within 4h, allows at exactly 4h', () => {
  const recentWithin4h: PacingNote[] = [
    { id: 'n1', character_id: 'c1', posted_at: ago(DWELL_MS - 60_000), event_id: null },
    { id: 'n2', character_id: 'c2', posted_at: ago(DWELL_MS - 1_000), event_id: null },
    { id: 'n3', character_id: 'c3', posted_at: ago(10 * 60_000), event_id: null },
  ];
  const skipped = planPostNotesRun({
    cast,
    recentNotes: recentWithin4h,
    ongoingEvents: [],
    options: { now: NOW, rng: () => 0.1 },
  });
  assertEquals(skipped.shouldPost, false);
  assertEquals(skipped.reason, 'all_dwelling');

  // c1 is at exactly 4h and latest cast note is > 90m ago -> eligible.
  const atBoundary: PacingNote[] = [
    { id: 'n1', character_id: 'c1', posted_at: ago(DWELL_MS), event_id: null },
    { id: 'n2', character_id: 'c2', posted_at: ago(QUIET_STRETCH_MS + 1_000), event_id: null },
    { id: 'n3', character_id: 'c3', posted_at: ago(QUIET_STRETCH_MS + 2_000), event_id: null },
  ];
  const posted = planPostNotesRun({
    cast,
    recentNotes: atBoundary,
    ongoingEvents: [],
    options: { now: NOW, rng: () => 0.1 },
  });
  assertEquals(posted.shouldPost, true);
  assertEquals(posted.character?.id, 'c1');
});

Deno.test('quiet stretch skips if any cast note within 90m and no ongoing social event', () => {
  const recent: PacingNote[] = [
    { id: 'n1', character_id: 'c1', posted_at: ago(30 * 60_000), event_id: null },
  ];
  const plan = planPostNotesRun({
    cast,
    recentNotes: recent,
    ongoingEvents: [],
    options: { now: NOW, rng: () => 0.1 },
  });
  assertEquals(plan.shouldPost, false);
  assertEquals(plan.reason, 'quiet_stretch');
});

Deno.test('quiet stretch allows continuing an ongoing social event by non-dwelling cast', () => {
  const recent: PacingNote[] = [
    { id: 'n1', character_id: 'c1', posted_at: ago(20 * 60_000), event_id: 'ev1' },
  ];
  const ongoing: PacingEvent[] = [
    { id: 'ev1', story_id: 1, last_referenced_at: ago(20 * 60_000) },
  ];
  const plan = planPostNotesRun({
    cast,
    recentNotes: recent,
    ongoingEvents: ongoing,
    options: { now: NOW, rng: () => 0.1 },
  });
  assertEquals(plan.shouldPost, true);
  assertEquals(plan.mode, 'continue_event');
  assertEquals(plan.event?.id, 'ev1');
  // c1 is in dwell; selected character must be c2 or c3.
  assertNotEquals(plan.character?.id, 'c1');
});

Deno.test('quiet stretch ignores ongoing event belonging to a different story_id', () => {
  const recent: PacingNote[] = [
    { id: 'n1', character_id: 'c1', posted_at: ago(20 * 60_000), event_id: null },
  ];
  const otherStoryEvents: PacingEvent[] = [
    { id: 'ev-other', story_id: 99, last_referenced_at: ago(20 * 60_000) },
  ];
  const plan = planPostNotesRun({
    cast,
    recentNotes: recent,
    ongoingEvents: otherStoryEvents,
    options: { now: NOW, rng: () => 0.1 },
  });
  assertEquals(plan.shouldPost, false);
  assertEquals(plan.reason, 'quiet_stretch');
});

Deno.test('55% roll skips at >= 0.55 and posts below 0.55 with at most one unrelated post', () => {
  const skipped = planPostNotesRun({
    cast,
    recentNotes: [],
    ongoingEvents: [],
    options: { now: NOW, rng: () => 0.55 },
  });
  assertEquals(skipped.shouldPost, false);
  assertEquals(skipped.reason, 'rolled_skip');

  const posted = planPostNotesRun({
    cast,
    recentNotes: [],
    ongoingEvents: [],
    options: { now: NOW, rng: () => 0.54 },
  });
  assertEquals(posted.shouldPost, true);
  assertEquals(posted.mode, 'new_event');
  assertEquals(posted.maxUnrelatedPosts, MAX_UNRELATED_POSTS_PER_RUN);
  assertEquals(MAX_UNRELATED_POSTS_PER_RUN, 1);
});

Deno.test('Fisher-Yates shuffle does not mutate input and respects injected rng', () => {
  const original = ['a', 'b', 'c', 'd'];
  let idx = 0;
  const seq = [0.0, 0.0, 0.0]; // swaps each step with index 0
  const shuffled = shuffleCast(original, () => seq[idx++] ?? 0);
  assertEquals(original, ['a', 'b', 'c', 'd']);
  assertEquals(shuffled.slice().sort(), original.slice().sort());
  assertNotEquals(shuffled, original);
});
