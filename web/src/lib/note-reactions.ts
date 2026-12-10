// Port of android NoteReactions.kt.
import type { CharacterNote, NoteTone } from '@/domain/models';

export const MAX_USER_NOTE_CHARS = 100;
export const MAX_NOTE_QUOTE_CHARS = 300;

export type NoteValidation =
  | { ok: true; body: string }
  | { ok: false; reason: 'empty' }
  | { ok: false; reason: 'too_long'; length: number };

export function validateUserNote(raw: string): NoteValidation {
  const body = raw.trim();
  if (!body) return { ok: false, reason: 'empty' };
  const length = [...body].length; // code points, as the database counts
  return length > MAX_USER_NOTE_CHARS ? { ok: false, reason: 'too_long', length } : { ok: true, body };
}

export function noteQuoteOrNull(raw: string | null | undefined): string | null {
  return (raw ?? '').trim().slice(0, MAX_NOTE_QUOTE_CHARS) || null;
}

export function formatNoteExpiryCountdown(expiresAt: string, now = new Date()): string {
  const remaining = Date.parse(expiresAt) - now.getTime();
  if (remaining <= 0) return 'Expired';
  const total = Math.floor(remaining / 60_000);
  if (total < 1) return '< 1m left';
  const hours = Math.floor(total / 60);
  const minutes = total % 60;
  if (!hours) return `${minutes}m left`;
  return minutes ? `${hours}h ${minutes}m left` : `${hours}h left`;
}

export const NOTE_TONES: Record<NoteTone, { label: string; emoji: string; accent: string }> = {
  drama: { label: 'Drama', emoji: '🎭', accent: '#E5534B' },
  petty: { label: 'Petty', emoji: '💅', accent: '#E88B38' },
  romantic: { label: 'Romantic', emoji: '💘', accent: '#EC5B8E' },
  awkward: { label: 'Awkward', emoji: '😬', accent: '#D4A72C' },
  mundane: { label: 'Mundane', emoji: '☕', accent: '#7D8590' },
  funny: { label: 'Funny', emoji: '😂', accent: '#3FB950' },
  vulnerable: { label: 'Vulnerable', emoji: '🩹', accent: '#8B7EF8' },
};

export function formatCharacterNoteText(
  note: Pick<CharacterNote, 'kind'> & Partial<Pick<CharacterNote, 'body' | 'song_title' | 'artist'>>,
): string {
  if (note.kind === 'text') return (note.body ?? '').trim();
  return [note.song_title, note.artist]
    .map((part) => part?.trim())
    .filter(Boolean)
    .join(' · ');
}
