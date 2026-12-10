import { describe, expect, it } from 'vitest';
import { isEmojiOnlyMessage } from '@/lib/emoji-message';

describe('isEmojiOnlyMessage', () => {
  it.each(['😀', '😀 😀😀', '👨‍👩‍👧', '👍🏽', '🇨🇱', '1️⃣', '❤️'])('accepts %s', (text) => {
    expect(isEmojiOnlyMessage(text)).toBe(true);
  });

  it.each(['', 'hi', 'hi 😀', '😀😀😀😀', '1', '©', '#'])('rejects "%s"', (text) => {
    expect(isEmojiOnlyMessage(text)).toBe(false);
  });
});
