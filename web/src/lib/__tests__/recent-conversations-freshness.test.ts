import { describe, expect, it } from 'vitest';
import type { ConversationSummary } from '@/domain/models';
import {
  applyFetchedConversations,
  initialConversations,
  markDirtyOnCompletedTurn,
  removeConversation,
  shouldRefreshConversations,
  zeroUnread,
} from '@/lib/recent-conversations-freshness';

const row = (id: string, last: string, at: string, unread = 0) =>
  ({ session_id: id, last_message: last, last_message_at: at, unread_count: unread }) as ConversationSummary;

const loaded = applyFetchedConversations(initialConversations, [
  row('a', 'hi', '2026-12-01T00:00:00Z', 2),
  row('b', 'yo', '2026-12-02T00:00:00Z'),
  row('empty', ' ', '2026-12-03T00:00:00Z'),
]);
const ids = (s: typeof loaded) => s.conversations.map((c) => c.session_id);

describe('recent conversations (V6)', () => {
  it('omits empty threads, newest first, and is then clean', () => {
    expect(ids(loaded)).toEqual(['b', 'a']);
    expect(shouldRefreshConversations(loaded)).toBe(false);
    expect(shouldRefreshConversations(initialConversations)).toBe(true);
  });

  it('reorders optimistically and goes dirty after a completed turn', () => {
    const next = markDirtyOnCompletedTurn(loaded, { sessionId: 'a', lastMessage: 'new', at: '2026-12-04T00:00:00Z' });
    expect(ids(next)).toEqual(['a', 'b']);
    expect(next.conversations[0].last_message).toBe('new');
    expect(next.isDirty).toBe(true);
  });

  it('zeroes unread and removes on delete', () => {
    expect(zeroUnread(loaded, 'a').conversations[1].unread_count).toBe(0);
    expect(ids(removeConversation(loaded, 'b'))).toEqual(['a']);
  });
});
