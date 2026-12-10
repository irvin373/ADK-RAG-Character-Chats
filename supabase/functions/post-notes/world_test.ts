import { assertEquals, assertMatch, assertNotMatch } from 'jsr:@std/assert@1';
import {
  COMMON_EMOJI,
  TWEET_REGISTER,
  TYPED_NOT_SPOKEN,
} from '../_shared/chat-prompt.ts';
import {
  buildCreateEventPrompt,
  buildNotePrompt,
  extractJsonObject,
  parseGeneratedNotePayload,
  parseSocialEventPayload,
  type WorldCharacter,
} from './world.ts';

const edward: WorldCharacter = {
  id: '11111111-1111-1111-1111-111111111111',
  story_id: 7,
  slug: 'edward',
  display_name: 'Edward Elric',
  persona: {
    display_name: 'Edward Elric',
    identity: { role: 'Advisor son' },
    persona: {
      core: 'Composed and precise.',
      posting_style: { register: 'short and dry' },
    },
    speech_style: { register: 'Formal, clipped' },
    motivations: { primary: 'Duty' },
    boundaries: {},
  },
};

const alphonse: WorldCharacter = {
  id: '22222222-2222-2222-2222-222222222222',
  story_id: 7,
  slug: 'alphonse',
  display_name: 'Alphonse Elric',
  persona: {
    display_name: 'Alphonse Elric',
    identity: { role: 'State Alchemist' },
    persona: { core: 'Teasing and reckless.' },
    speech_style: { register: 'Loose' },
    motivations: { primary: 'Freedom' },
    boundaries: {},
  },
};

Deno.test('world prompts use story_id (never series_id) and shared voice constants', () => {
  const evPrompt = buildCreateEventPrompt({
    storyId: 7,
    storyTitle: 'Fullmetal Alchemist',
    leadCharacter: edward,
    cast: [edward, alphonse],
    recentEvents: [],
    recentNotes: [],
  });
  assertMatch(evPrompt.message, /story_id: 7/);
  assertNotMatch(evPrompt.message, /series_id/i);
  assertNotMatch(evPrompt.system, /series_id/i);

  const notePrompt = buildNotePrompt({
    character: edward,
    storyId: 7,
    event: {
      story_id: 7,
      summary: 'Alphonse knocked over the ledger ink in the east hall.',
      status: 'ongoing',
      tone: 'petty',
      participants: [],
    },
    participant: {
      character_id: edward.id,
      role: 'involved',
      knows: 'Alphonse was stalling.',
      hiding: 'Actually kept the stained page.',
      stance: 'irritated',
    },
    recentNotes: [],
    retryReason: 'trailing_period',
  });

  assertEquals(notePrompt.system.includes(TWEET_REGISTER), true);
  assertEquals(notePrompt.system.includes(TYPED_NOT_SPOKEN), true);
  assertEquals(notePrompt.system.includes(COMMON_EMOJI), true);
  assertMatch(notePrompt.system, /How you type: short and dry/);
  assertMatch(notePrompt.message, /story_id="7"/);
  assertMatch(notePrompt.message, /Actually kept the stained page/);
  assertMatch(notePrompt.message, /trailing_period/);
  assertNotMatch(notePrompt.message, /series_id/i);
});

Deno.test('extractJsonObject safely handles fenced, prose-wrapped, and malformed outputs', () => {
  assertEquals(extractJsonObject('```json\n{"a":1,"b":"x"}\n```'), { a: 1, b: 'x' });
  assertEquals(extractJsonObject('Here is the result:\n{"a":"{braces}","b":2}\nthanks'), {
    a: '{braces}',
    b: 2,
  });
  assertEquals(extractJsonObject('[1,2,3]'), null);
  assertEquals(extractJsonObject('not json at all'), null);
});

Deno.test('parseSocialEventPayload validates story_id, tones, roles, and filters invalid cast ids', () => {
  const validIds = new Set([edward.id, alphonse.id]);
  const raw = '```json\n' + JSON.stringify({
    summary: 'Alphonse left the academy terrace early.',
    tone: 'UNKNOWN_TONE',
    status: 'ongoing',
    participants: [
      { character_id: edward.id, role: 'witness', knows: 'saw him leave', hiding: 'followed him', stance: 'cold' },
      { character_id: '99999999-9999-9999-9999-999999999999', role: 'involved', knows: 'fake', hiding: null, stance: null },
      { character_id: edward.id, role: 'involved', knows: 'duplicate', hiding: null, stance: null },
    ],
  }) + '\n```';

  const parsed = parseSocialEventPayload(raw, validIds, 7);
  assertEquals(parsed.ok, true);
  if (parsed.ok) {
    assertEquals(parsed.event.story_id, 7);
    assertEquals(parsed.event.tone, 'drama');
    assertEquals(parsed.event.participants.length, 1);
    assertEquals(parsed.event.participants[0].role, 'witness');
    assertEquals(parsed.event.participants[0].hiding, 'followed him');
  }

  const bad = parseSocialEventPayload('{"summary":"ok","participants":[]}', validIds, 7);
  assertEquals(bad.ok, false);
});

Deno.test('parseGeneratedNotePayload parses text and music notes and rejects broken payloads', () => {
  assertEquals(parseGeneratedNotePayload('{"kind":"text","body":"not him again","resolves_event":true}'), {
    ok: true,
    note: { kind: 'text', body: 'not him again' },
    resolvesEvent: true,
  });

  assertEquals(
    parseGeneratedNotePayload('```json\n{"kind":"music","song_title":"wire","artist":"someone"}\n```'),
    {
      ok: true,
      note: { kind: 'music', song_title: 'wire', artist: 'someone' },
      resolvesEvent: false,
    },
  );

  assertEquals(parseGeneratedNotePayload('just plain text').ok, false);
  assertEquals(parseGeneratedNotePayload('{"kind":"music","song_title":"only title"}').ok, false);
});
