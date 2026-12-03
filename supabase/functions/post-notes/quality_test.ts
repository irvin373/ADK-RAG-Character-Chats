import { assertEquals } from 'jsr:@std/assert@1';
import {
  isNearDuplicate,
  MAX_MUSIC_ARTIST_LENGTH,
  MAX_MUSIC_TITLE_LENGTH,
  MAX_TEXT_NOTE_LENGTH,
  validateNoteQuality,
} from './quality.ts';

Deno.test('valid short lowercase text notes pass, including mid-sentence CAPS and ...', () => {
  assertEquals(validateNoteQuality({ kind: 'text', body: '  no bc WHY did he say that  ' }), {
    ok: true,
    note: { kind: 'text', body: 'no bc WHY did he say that' },
  });
  assertEquals(validateNoteQuality({ kind: 'text', body: "i can't deal with this..." }), {
    ok: true,
    note: { kind: 'text', body: "i can't deal with this..." },
  });
  assertEquals(validateNoteQuality({ kind: 'text', body: 'ok but hear me out?' }), {
    ok: true,
    note: { kind: 'text', body: 'ok but hear me out?' },
  });
});

Deno.test('enforces text length bounds (1..60 trimmed)', () => {
  assertEquals(validateNoteQuality({ kind: 'text', body: '   ' }), {
    ok: false,
    reasons: ['empty_body'],
  });
  const exactly60 = 'a'.repeat(MAX_TEXT_NOTE_LENGTH);
  assertEquals(validateNoteQuality({ kind: 'text', body: `  ${exactly60}  ` }), {
    ok: true,
    note: { kind: 'text', body: exactly60 },
  });
  const over60 = 'a'.repeat(MAX_TEXT_NOTE_LENGTH + 1);
  const res = validateNoteQuality({ kind: 'text', body: over60 });
  assertEquals(res.ok, false);
  if (!res.ok) assertEquals(res.reasons.includes('body_too_long'), true);
});

Deno.test('enforces V8 mechanics: lowercase start and no trailing period', () => {
  const cap = validateNoteQuality({ kind: 'text', body: 'No bc why did he do that' });
  assertEquals(cap.ok, false);
  if (!cap.ok) assertEquals(cap.reasons.includes('starts_uppercase'), true);

  const capAfterEmoji = validateNoteQuality({ kind: 'text', body: '😭 Why would he say that' });
  assertEquals(capAfterEmoji.ok, false);
  if (!capAfterEmoji.ok) assertEquals(capAfterEmoji.reasons.includes('starts_uppercase'), true);

  const secondLineCap = validateNoteQuality({ kind: 'text', body: 'first line\nSecond line' });
  assertEquals(secondLineCap.ok, false);
  if (!secondLineCap.ok) assertEquals(secondLineCap.reasons.includes('starts_uppercase'), true);

  const period = validateNoteQuality({ kind: 'text', body: 'i am completely fine.' });
  assertEquals(period.ok, false);
  if (!period.ok) assertEquals(period.reasons.includes('trailing_period'), true);

  const twoDots = validateNoteQuality({ kind: 'text', body: 'i am fine..' });
  assertEquals(twoDots.ok, false);
  if (!twoDots.ok) assertEquals(twoDots.reasons.includes('trailing_period'), true);
});

Deno.test('rejects markdown, mood tags, and quote wrappers', () => {
  const wrappers = [
    '"no bc why"',
    "'no bc why'",
    '“no bc why”',
    '`no bc why`',
    '*sighs* no bc why',
    '**no bc why**',
    '# no bc why',
    '- no bc why',
    'no bc why [mood:warm]',
  ];
  for (const body of wrappers) {
    const res = validateNoteQuality({ kind: 'text', body });
    assertEquals(res.ok, false, `expected wrapper rejection for: ${body}`);
    if (!res.ok) {
      assertEquals(
        res.reasons.includes('markdown_or_quotes_wrapper'),
        true,
        `missing wrapper reason for: ${body}`,
      );
    }
  }
});

Deno.test('music notes enforce <= 34 char title and artist and reject wrappers', () => {
  const valid = validateNoteQuality({
    kind: 'music',
    song_title: 'a'.repeat(MAX_MUSIC_TITLE_LENGTH),
    artist: 'b'.repeat(MAX_MUSIC_ARTIST_LENGTH),
  });
  assertEquals(valid.ok, true);

  const longTitle = validateNoteQuality({
    kind: 'music',
    song_title: 'a'.repeat(MAX_MUSIC_TITLE_LENGTH + 1),
    artist: 'artist',
  });
  assertEquals(longTitle.ok, false);
  if (!longTitle.ok) assertEquals(longTitle.reasons.includes('song_title_too_long'), true);

  const longArtist = validateNoteQuality({
    kind: 'music',
    song_title: 'song',
    artist: 'b'.repeat(MAX_MUSIC_ARTIST_LENGTH + 1),
  });
  assertEquals(longArtist.ok, false);
  if (!longArtist.ok) assertEquals(longArtist.reasons.includes('artist_too_long'), true);

  const empty = validateNoteQuality({ kind: 'music', song_title: ' ', artist: '' });
  assertEquals(empty.ok, false);
});

Deno.test('rejects near-duplicates of recent text and music notes', () => {
  const recent = [
    { kind: 'text' as const, body: 'not him pretending he didnt see me' },
    { kind: 'music' as const, song_title: 'midnight rain', artist: 'someone' },
  ];

  assertEquals(isNearDuplicate("not him pretending he didn't see me!", [recent[0].body!]), true);
  assertEquals(isNearDuplicate('not him pretending that he didnt see me', [recent[0].body!]), true);
  assertEquals(isNearDuplicate('lowkey exhausted rn', [recent[0].body!]), false);

  const dupText = validateNoteQuality(
    { kind: 'text', body: "not him pretending he didn't see me" },
    recent,
  );
  assertEquals(dupText.ok, false);
  if (!dupText.ok) assertEquals(dupText.reasons.includes('near_duplicate'), true);

  const dupMusic = validateNoteQuality(
    { kind: 'music', song_title: 'Midnight Rain', artist: 'Someone' },
    recent,
  );
  assertEquals(dupMusic.ok, false);
  if (!dupMusic.ok) assertEquals(dupMusic.reasons.includes('near_duplicate'), true);
});
