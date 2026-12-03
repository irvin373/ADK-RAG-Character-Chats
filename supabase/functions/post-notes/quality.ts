// Pure quality validator for generated character notes.
//
// Enforces character_notes_length DB constraints, V8 typing mechanics
// (lowercase start, no terminal full stop, no markdown or quotes wrapper),
// and near-duplicate rejection against recent notes.

export const MAX_TEXT_NOTE_LENGTH = 60;
export const MAX_MUSIC_TITLE_LENGTH = 34;
export const MAX_MUSIC_ARTIST_LENGTH = 34;

const WORD_JACCARD_THRESHOLD = 0.7;
const BIGRAM_DICE_THRESHOLD = 0.8;

export type NoteCandidate =
  | { kind: 'text'; body: string }
  | { kind: 'music'; song_title: string; artist: string };

export type ValidatedNote =
  | { kind: 'text'; body: string }
  | { kind: 'music'; song_title: string; artist: string };

export interface RecentNoteSample {
  kind: 'text' | 'music';
  body?: string | null;
  song_title?: string | null;
  artist?: string | null;
}

export type QualityResult =
  | { ok: true; note: ValidatedNote }
  | { ok: false; reasons: string[] };

const MOOD_TAG_RE = /\[mood:\s*[a-z]+\s*\]/i;
const OUTER_QUOTE_PAIRS: readonly [string, string][] = [
  ['"', '"'],
  ["'", "'"],
  ['“', '”'],
  ['‘', '’'],
  ['`', '`'],
];

function hasWrapperFormatting(value: string, allowInnerApostrophe: boolean): boolean {
  if (MOOD_TAG_RE.test(value)) return true;
  if (value.includes('```') || value.includes('`')) return true;
  if (/^#{1,6}\s/.test(value) || /^>\s/.test(value)) return true;
  if (/^[-*+]\s/.test(value)) return true;
  if (/\*\*|__/.test(value)) return true;
  if (/^\*[^*]+\*$/.test(value) || /^_[^_]+_$/.test(value)) return true;
  if (/\*[^*]+\*/.test(value)) return true;

  for (const [open, close] of OUTER_QUOTE_PAIRS) {
    if (value.startsWith(open) && value.endsWith(close) && value.length >= 2) {
      return true;
    }
  }
  if (value.startsWith('"') || value.endsWith('"') || value.startsWith('“') || value.endsWith('”')) {
    return true;
  }
  if (!allowInnerApostrophe && (value.startsWith("'") || value.endsWith("'"))) {
    return true;
  }
  return false;
}

function startsWithUppercaseRule(line: string): boolean {
  if (/^\p{Lu}/u.test(line)) return true;
  // Also reject lines that begin with emoji/punctuation followed by a capitalised start.
  const withoutPrefix = line.replace(/^[^\p{L}\p{N}]+/u, '');
  return /^\p{Lu}/u.test(withoutPrefix);
}

function endsWithFullStop(line: string): boolean {
  if (!line.endsWith('.')) return false;
  // Allow an exact three-dot ellipsis ("...") for a held breath per TWEET_REGISTER,
  // while rejecting a single full stop (".") or malformed "..".
  if (/\.\.\.$/.test(line) && !/\.\.\.\.$/.test(line)) return false;
  return true;
}

export function normalizeNoteText(text: string): string {
  return text
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\s]/gu, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function bigrams(text: string): string[] {
  const compact = text.replace(/\s+/g, ' ').trim();
  if (compact.length < 2) return compact ? [compact] : [];
  const out: string[] = [];
  for (let i = 0; i < compact.length - 1; i++) {
    out.push(compact.slice(i, i + 2));
  }
  return out;
}

function diceCoefficient(a: string, b: string): number {
  const ba = bigrams(a);
  const bb = bigrams(b);
  if (ba.length === 0 || bb.length === 0) return 0;

  const counts = new Map<string, number>();
  for (const g of ba) counts.set(g, (counts.get(g) ?? 0) + 1);

  let intersection = 0;
  for (const g of bb) {
    const n = counts.get(g) ?? 0;
    if (n > 0) {
      intersection++;
      counts.set(g, n - 1);
    }
  }
  return (2 * intersection) / (ba.length + bb.length);
}

function wordJaccard(a: string, b: string): number {
  const wa = new Set(a.split(' ').filter(Boolean));
  const wb = new Set(b.split(' ').filter(Boolean));
  if (wa.size === 0 || wb.size === 0) return 0;

  let intersection = 0;
  for (const w of wa) {
    if (wb.has(w)) intersection++;
  }
  const union = wa.size + wb.size - intersection;
  return union === 0 ? 0 : intersection / union;
}

/** Returns true if `candidate` is identical or too close to any recent text sample. */
export function isNearDuplicate(candidate: string, recentTexts: readonly string[]): boolean {
  const norm = normalizeNoteText(candidate);
  if (!norm) return false;

  for (const recent of recentTexts) {
    const normRecent = normalizeNoteText(recent);
    if (!normRecent) continue;
    if (norm === normRecent) return true;
    if (norm.length >= 12 && normRecent.length >= 12) {
      if (norm.includes(normRecent) || normRecent.includes(norm)) return true;
    }
    if (wordJaccard(norm, normRecent) >= WORD_JACCARD_THRESHOLD) return true;
    if (diceCoefficient(norm, normRecent) >= BIGRAM_DICE_THRESHOLD) return true;
  }
  return false;
}

/** Validates a note candidate against DB limits, V8 typing mechanics, and recency dedup. */
export function validateNoteQuality(
  candidate: NoteCandidate,
  recentNotes: readonly RecentNoteSample[] = [],
): QualityResult {
  const reasons: string[] = [];

  if (candidate.kind === 'text') {
    const body = typeof candidate.body === 'string' ? candidate.body.trim() : '';
    if (body.length === 0) {
      reasons.push('empty_body');
      return { ok: false, reasons };
    }
    if (body.length > MAX_TEXT_NOTE_LENGTH) {
      reasons.push('body_too_long');
    }
    if (hasWrapperFormatting(body, true)) {
      reasons.push('markdown_or_quotes_wrapper');
    }

    const lines = body.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
    if (lines.some(startsWithUppercaseRule)) {
      reasons.push('starts_uppercase');
    }
    if (lines.some(endsWithFullStop)) {
      reasons.push('trailing_period');
    }

    const recentBodies = recentNotes
      .filter((n) => n.kind === 'text' && typeof n.body === 'string' && n.body.trim().length > 0)
      .map((n) => n.body!);
    if (isNearDuplicate(body, recentBodies)) {
      reasons.push('near_duplicate');
    }

    return reasons.length === 0
      ? { ok: true, note: { kind: 'text', body } }
      : { ok: false, reasons };
  }

  if (candidate.kind === 'music') {
    const song_title = typeof candidate.song_title === 'string' ? candidate.song_title.trim() : '';
    const artist = typeof candidate.artist === 'string' ? candidate.artist.trim() : '';

    if (song_title.length === 0) reasons.push('empty_song_title');
    if (artist.length === 0) reasons.push('empty_artist');
    if (song_title.length > MAX_MUSIC_TITLE_LENGTH) reasons.push('song_title_too_long');
    if (artist.length > MAX_MUSIC_ARTIST_LENGTH) reasons.push('artist_too_long');
    if (
      (song_title && hasWrapperFormatting(song_title, true)) ||
      (artist && hasWrapperFormatting(artist, true))
    ) {
      reasons.push('markdown_or_quotes_wrapper');
    }

    if (song_title && artist) {
      const recentTracks = recentNotes
        .filter((n) => n.kind === 'music' && n.song_title && n.artist)
        .map((n) => `${n.song_title} ${n.artist}`);
      if (isNearDuplicate(`${song_title} ${artist}`, recentTracks)) {
        reasons.push('near_duplicate');
      }
    }

    return reasons.length === 0
      ? { ok: true, note: { kind: 'music', song_title, artist } }
      : { ok: false, reasons };
  }

  return { ok: false, reasons: ['invalid_kind'] };
}
