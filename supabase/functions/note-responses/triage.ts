// Pure, deterministic triage helper for note-responses (V9, AC5).
//
// Selects 0..2 eligible active characters (with whom the caller has a chat
// session) to reply to a user's note. Empty note or empty cast returns [].

export const MAX_NOTE_REPLIES = 2;

export interface TriageCandidate {
  character_id: string;
  slug: string;
  display_name: string;
  last_interaction_at?: string | null;
}

export interface TriageOptions {
  maxReplies?: number;
  rng?: () => number;
  scorer?: (noteBody: string, candidate: TriageCandidate) => number;
}

const GENERIC_TITLES = new Set(['prince', 'king', 'queen', 'lord', 'lady', 'sir', 'duke']);

function safeRandom(rng: () => number): number {
  const v = rng();
  if (!Number.isFinite(v) || v < 0) return 0;
  if (v >= 1) return 1 - Number.EPSILON;
  return v;
}

function escapeRegExp(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

export function mentionsCandidate(noteBody: string, candidate: TriageCandidate): boolean {
  const lower = noteBody.toLowerCase();
  const names = new Set<string>();

  if (candidate.slug.trim().length >= 2) {
    names.add(candidate.slug.trim().toLowerCase());
  }
  for (const part of candidate.display_name.toLowerCase().split(/\s+/)) {
    const clean = part.replace(/[^\p{L}\p{N}]/gu, '');
    if (clean.length >= 3 && !GENERIC_TITLES.has(clean)) {
      names.add(clean);
    }
  }

  for (const name of names) {
    const re = new RegExp(`(^|[^\\p{L}\\p{N}])${escapeRegExp(name)}($|[^\\p{L}\\p{N}])`, 'u');
    if (re.test(lower)) return true;
  }
  return false;
}

/** Deterministic default relevance scorer for a candidate against a user note. */
export function defaultScoreCandidate(noteBody: string, candidate: TriageCandidate): number {
  if (!noteBody.trim()) return 0;
  return mentionsCandidate(noteBody, candidate) ? 1.5 : 0.5;
}

function shuffleTieGroup<T>(items: readonly T[], rng: () => number): T[] {
  const copy = items.slice();
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(safeRandom(rng) * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

/** Picks 0..2 eligible characters to reply to `noteBody`. */
export function selectNoteResponders<T extends TriageCandidate>(
  noteBody: string,
  cast: readonly T[],
  options: TriageOptions = {},
): T[] {
  const trimmed = noteBody.trim();
  if (!trimmed || cast.length === 0) return [];

  const maxReplies = Math.max(0, Math.min(MAX_NOTE_REPLIES, options.maxReplies ?? MAX_NOTE_REPLIES));
  if (maxReplies === 0) return [];

  const rng = options.rng ?? Math.random;
  const scorer = options.scorer ?? defaultScoreCandidate;

  // Deduplicate candidates by character_id.
  const unique: T[] = [];
  const seen = new Set<string>();
  for (const c of cast) {
    if (seen.has(c.character_id)) continue;
    seen.add(c.character_id);
    unique.push(c);
  }

  const scored = unique
    .map((candidate) => ({ candidate, score: scorer(trimmed, candidate) }))
    .filter((entry) => Number.isFinite(entry.score) && entry.score > 0);

  if (scored.length === 0) return [];

  // Group by score descending and shuffle ties deterministically using rng.
  scored.sort((a, b) => b.score - a.score);
  const ordered: T[] = [];
  let idx = 0;
  while (idx < scored.length) {
    const tierScore = scored[idx].score;
    const tier: T[] = [];
    while (idx < scored.length && scored[idx].score === tierScore) {
      tier.push(scored[idx].candidate);
      idx++;
    }
    ordered.push(...shuffleTieGroup(tier, rng));
  }

  const hasExplicitMention = ordered.some((c) => mentionsCandidate(trimmed, c));
  const roll = safeRandom(rng);

  let targetCount: number;
  if (hasExplicitMention) {
    targetCount = roll >= 0.65 ? Math.min(2, maxReplies) : 1;
  } else if (roll < 0.15) {
    targetCount = 0;
  } else if (roll < 0.65) {
    targetCount = 1;
  } else {
    targetCount = Math.min(2, maxReplies);
  }

  return ordered.slice(0, Math.min(targetCount, maxReplies, ordered.length));
}
