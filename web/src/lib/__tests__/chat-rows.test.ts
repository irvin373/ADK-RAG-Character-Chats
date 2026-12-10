import { describe, expect, it } from 'vitest';
import type { ChatMessage } from '@/domain/models';
import { buildChatRows } from '@/lib/chat-rows';

const now = new Date(2026, 11, 4, 15);
const time = (minute: number) => new Date(2026, 11, 4, 12, minute).toISOString();

function message(key: string, role: ChatMessage['role'], rawText: string, extra: Partial<ChatMessage> = {}) {
  return { key, serverId: key, isPending: false, role, rawText, segments: [], createdAt: time(0), ...extra };
}

describe('buildChatRows', () => {
  it('stamps the day, splits segments and marks bubble groups', () => {
    const rows = buildChatRows(
      [message('a', 'assistant', '*He nods.*\nGood day.\nSit. [mood:warm]')],
      { now },
    );
    expect(rows.map((r) => r.kind)).toEqual(['day', 'narration', 'bubble', 'bubble']);
    expect(rows[0]).toMatchObject({ label: 'Today' });
    expect(rows[2]).toMatchObject({ text: 'Good day.', isFirstInGroup: true, isLastInGroup: false });
    expect(rows[3]).toMatchObject({ text: 'Sit.', isFirstInGroup: false, isLastInGroup: true });
  });

  it('shows note quote, image and emoji rows', () => {
    const rows = buildChatRows(
      [message('u', 'user', '😀', { noteQuote: ' my note ', attachmentPath: 'u/1.jpg' })],
      { now },
    );
    expect(rows.map((r) => r.kind)).toEqual(['day', 'note', 'image', 'emoji']);
    expect(new Set(rows.map((r) => r.rowKey)).size).toBe(rows.length);
  });

  it('marks the last confirmed user message as seen once answered or read', () => {
    const user = message('u', 'user', 'hi');
    const seen = (messages: ChatMessage[], lastReadAt?: string) =>
      buildChatRows(messages, { now, lastReadAt }).some((r) => r.kind === 'seen');

    expect(seen([user])).toBe(false);
    expect(seen([user, message('a', 'assistant', 'yes')])).toBe(true);
    expect(seen([user], time(1))).toBe(true);
    expect(seen([{ ...user, isPending: true }], time(1))).toBe(false);
  });
});
