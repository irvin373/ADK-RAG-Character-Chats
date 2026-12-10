import { describe, expect, it } from 'vitest';
import type { ChatMessage } from '@/domain/models';
import { withCompletedTurn } from '@/lib/chat-turn-completed';

const user: ChatMessage = {
  key: 'local-1',
  serverId: null,
  isPending: true,
  role: 'user',
  segments: [],
  rawText: 'hi',
  createdAt: '2026-12-04T00:00:00Z',
};

const done = {
  optimisticUserMessage: user,
  assistantMessageId: 'a1',
  assistantSegments: [{ type: 'dialogue' as const, text: 'Good day.' }],
  completedAt: '2026-12-04T00:00:01Z',
};

describe('withCompletedTurn', () => {
  it('confirms the user message keeping its key and appends the reply', () => {
    const result = withCompletedTurn([user], done);
    expect(result.map((m) => [m.key, m.isPending])).toEqual([
      ['local-1', false],
      ['a1', false],
    ]);
    expect(result[1].rawText).toBe('Good day.');
  });

  it('is idempotent when the stream replays', () => {
    const once = withCompletedTurn([user], done);
    expect(withCompletedTurn(once, done)).toEqual(once);
  });

  it('restores a dropped user message before an already loaded reply', () => {
    const [, reply] = withCompletedTurn([user], done);
    expect(withCompletedTurn([reply], done).map((m) => m.key)).toEqual(['local-1', 'a1']);
  });

  it('parses the raw text when the server sends no segments', () => {
    const result = withCompletedTurn([], {
      ...done,
      optimisticUserMessage: null,
      assistantSegments: [],
      assistantRawText: 'Fine. [mood:cold]',
    });
    expect(result[0].segments).toEqual([{ type: 'dialogue', text: 'Fine.' }]);
    expect(result[0].rawText).toBe('Fine.');
  });
});
