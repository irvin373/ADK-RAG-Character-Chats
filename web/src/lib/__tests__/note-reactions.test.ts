import { describe, expect, it } from 'vitest';
import {
  formatCharacterNoteText,
  formatNoteExpiryCountdown,
  noteQuoteOrNull,
  validateUserNote,
} from '@/lib/note-reactions';

describe('notes', () => {
  it('validates a note by code points, not UTF-16 units', () => {
    expect(validateUserNote('  hi  ')).toEqual({ ok: true, body: 'hi' });
    expect(validateUserNote('   ')).toEqual({ ok: false, reason: 'empty' });
    expect(validateUserNote('😀'.repeat(100))).toMatchObject({ ok: true });
    expect(validateUserNote('a'.repeat(101))).toEqual({ ok: false, reason: 'too_long', length: 101 });
  });

  it('trims quotes to 300 characters', () => {
    expect(noteQuoteOrNull('  ')).toBeNull();
    expect(noteQuoteOrNull('a'.repeat(400))).toHaveLength(300);
  });

  it('formats the remaining time', () => {
    const now = new Date('2026-12-04T00:00:00Z');
    const left = (ms: number) => formatNoteExpiryCountdown(new Date(now.getTime() + ms).toISOString(), now);
    expect([left(0), left(30_000), left(5 * 60_000), left(2 * 3600_000), left(3 * 3600_000 + 60_000)]).toEqual([
      'Expired',
      '< 1m left',
      '5m left',
      '2h left',
      '3h 1m left',
    ]);
  });

  it('formats text and music notes', () => {
    expect(formatCharacterNoteText({ kind: 'text', body: ' hi ' })).toBe('hi');
    expect(formatCharacterNoteText({ kind: 'music', song_title: 'Song', artist: ' ' })).toBe('Song');
  });
});
