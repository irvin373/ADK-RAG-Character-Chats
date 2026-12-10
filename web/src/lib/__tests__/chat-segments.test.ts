import { describe, expect, it } from 'vitest';
import { extractMood, parseSegments } from '@/lib/chat-segments';

describe('extractMood', () => {
  it('strips a trailing tag and keeps an allowlisted mood', () => {
    expect(extractMood('Fine. [mood: Cold]')).toEqual({ text: 'Fine.', mood: 'cold' });
  });

  it('strips an unlisted mood but reports none', () => {
    expect(extractMood('Fine. [mood:furious]')).toEqual({ text: 'Fine.', mood: null });
  });

  it('trims text without a tag', () => {
    expect(extractMood('  Fine.  ')).toEqual({ text: 'Fine.', mood: null });
  });
});

describe('parseSegments', () => {
  it('separates narration from dialogue, one bubble per line', () => {
    expect(parseSegments('*He looks away.*\nYour Highness.\n\nGood day.')).toEqual([
      { type: 'narration', text: 'He looks away.' },
      { type: 'dialogue', text: 'Your Highness.' },
      { type: 'dialogue', text: 'Good day.' },
    ]);
  });

  it('keeps short mid-sentence emphasis inside the sentence', () => {
    expect(parseSegments('I *never* said that.')).toEqual([{ type: 'dialogue', text: 'I never said that.' }]);
  });

  it('treats a long mid-sentence clause as narration', () => {
    expect(parseSegments('Well *turns to the window* perhaps.')).toEqual([
      { type: 'dialogue', text: 'Well' },
      { type: 'narration', text: 'turns to the window' },
      { type: 'dialogue', text: 'perhaps.' },
    ]);
  });
});
