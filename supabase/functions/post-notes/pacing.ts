// Pure pacing logic for post-notes (V9, AC5).
//
// Treats every cron run as an opportunity rather than an instruction:
// - 4h dwell per character since their last note
// - 90m quiet stretch across the cast unless continuing an ongoing social event
// - 55% roll (rng() < 0.55)
// - Fisher-Yates shuffled cast
// - At most one unrelated post per run

export const DWELL_MS = 4 * 60 * 60 * 1000;
export const QUIET_STRETCH_MS = 90 * 60 * 1000;
export const POST_CHANCE = 0.55;
export const MAX_UNRELATED_POSTS_PER_RUN = 1;

export interface PacingCharacter {
  id: string;
  story_id: number;
}

export interface PacingNote {
  id: string;
  character_id: string;
  posted_at: string;
  event_id: string | null;
}

export interface PacingEvent {
  id: string;
  story_id: number;
  last_referenced_at: string;
}

export interface PacingOptions {
  now?: Date;
  rng?: () => number;
  dwellMs?: number;
  quietMs?: number;
  postChance?: number;
}

export type PacingSkipReason =
  | 'empty_cast'
  | 'all_dwelling'
  | 'quiet_stretch'
  | 'rolled_skip';

export type PacingPlan<C extends PacingCharacter, E extends PacingEvent> =
  | {
      shouldPost: false;
      reason: PacingSkipReason;
      mode: null;
      character: null;
      event: null;
      maxUnrelatedPosts: 0;
    }
  | {
      shouldPost: true;
      reason: 'ok';
      mode: 'continue_event' | 'new_event';
      character: C;
      event: E | null;
      maxUnrelatedPosts: typeof MAX_UNRELATED_POSTS_PER_RUN;
    };

function safeRandom(rng: () => number): number {
  const v = rng();
  if (!Number.isFinite(v) || v < 0) return 0;
  if (v >= 1) return 1 - Number.EPSILON;
  return v;
}

/** Returns a Fisher-Yates shuffled copy of `items` without mutating the input. */
export function shuffleCast<T>(items: readonly T[], rng: () => number = Math.random): T[] {
  const copy = items.slice();
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(safeRandom(rng) * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

function parseMs(iso: string): number | null {
  const ms = Date.parse(iso);
  return Number.isFinite(ms) ? ms : null;
}

function skip<C extends PacingCharacter, E extends PacingEvent>(
  reason: PacingSkipReason,
): PacingPlan<C, E> {
  return {
    shouldPost: false,
    reason,
    mode: null,
    character: null,
    event: null,
    maxUnrelatedPosts: 0,
  };
}

/** Picks at most one post opportunity for a cron run from cast, recent notes, and ongoing events. */
export function planPostNotesRun<C extends PacingCharacter, E extends PacingEvent>(input: {
  cast: readonly C[];
  recentNotes: readonly PacingNote[];
  ongoingEvents: readonly E[];
  options?: PacingOptions;
}): PacingPlan<C, E> {
  const { cast, recentNotes, ongoingEvents, options } = input;
  if (cast.length === 0) return skip('empty_cast');

  const nowMs = (options?.now ?? new Date()).getTime();
  const rng = options?.rng ?? Math.random;
  const dwellMs = options?.dwellMs ?? DWELL_MS;
  const quietMs = options?.quietMs ?? QUIET_STRETCH_MS;
  const postChance = options?.postChance ?? POST_CHANCE;

  const castIds = new Set(cast.map((c) => c.id));
  const lastPostedByChar = new Map<string, number>();
  const eventNoteChars = new Map<string, Set<string>>();
  let latestCastNoteMs: number | null = null;

  for (const note of recentNotes) {
    if (!castIds.has(note.character_id)) continue;
    const ms = parseMs(note.posted_at);
    if (ms === null) continue;

    const prev = lastPostedByChar.get(note.character_id);
    if (prev === undefined || ms > prev) {
      lastPostedByChar.set(note.character_id, ms);
    }
    if (latestCastNoteMs === null || ms > latestCastNoteMs) {
      latestCastNoteMs = ms;
    }
    if (note.event_id) {
      let chars = eventNoteChars.get(note.event_id);
      if (!chars) {
        chars = new Set();
        eventNoteChars.set(note.event_id, chars);
      }
      chars.add(note.character_id);
    }
  }

  const eligible = cast.filter((c) => {
    const lastMs = lastPostedByChar.get(c.id);
    return lastMs === undefined || nowMs - lastMs >= dwellMs;
  });
  if (eligible.length === 0) return skip('all_dwelling');

  const eligibleStoryIds = new Set(eligible.map((c) => c.story_id));
  const continuableEvents = ongoingEvents
    .filter((ev) => eligibleStoryIds.has(ev.story_id))
    .slice()
    .sort((a, b) => (parseMs(b.last_referenced_at) ?? 0) - (parseMs(a.last_referenced_at) ?? 0));

  const inQuietStretch = latestCastNoteMs !== null && nowMs - latestCastNoteMs < quietMs;
  if (inQuietStretch && continuableEvents.length === 0) {
    return skip('quiet_stretch');
  }

  if (!(safeRandom(rng) < postChance)) {
    return skip('rolled_skip');
  }

  const shuffled = shuffleCast(eligible, rng);

  // Pick a character/event pair for continuing an ongoing event, preferring a
  // shuffled eligible character who has not yet posted on that event.
  const pickContinuablePair = (): { character: C; event: E } | null => {
    for (const ev of continuableEvents) {
      const posted = eventNoteChars.get(ev.id) ?? new Set<string>();
      const freshChar = shuffled.find((c) => c.story_id === ev.story_id && !posted.has(c.id));
      if (freshChar) return { character: freshChar, event: ev };
    }
    for (const ev of continuableEvents) {
      const anyChar = shuffled.find((c) => c.story_id === ev.story_id);
      if (anyChar) return { character: anyChar, event: ev };
    }
    return null;
  };

  if (inQuietStretch) {
    const pair = pickContinuablePair();
    if (!pair) return skip('quiet_stretch');
    return {
      shouldPost: true,
      reason: 'ok',
      mode: 'continue_event',
      character: pair.character,
      event: pair.event,
      maxUnrelatedPosts: MAX_UNRELATED_POSTS_PER_RUN,
    };
  }

  // Outside quiet stretch: continue an ongoing event when a fresh participant
  // can pick up the thread and the coin flip chooses continuation; otherwise
  // emit at most one unrelated post (new_event).
  const pair = pickContinuablePair();
  if (pair) {
    const posted = eventNoteChars.get(pair.event.id) ?? new Set<string>();
    const isFreshFollowUp = !posted.has(pair.character.id);
    if (isFreshFollowUp && safeRandom(rng) < 0.5) {
      return {
        shouldPost: true,
        reason: 'ok',
        mode: 'continue_event',
        character: pair.character,
        event: pair.event,
        maxUnrelatedPosts: MAX_UNRELATED_POSTS_PER_RUN,
      };
    }
  }

  return {
    shouldPost: true,
    reason: 'ok',
    mode: 'new_event',
    character: shuffled[0],
    event: null,
    maxUnrelatedPosts: MAX_UNRELATED_POSTS_PER_RUN,
  };
}
