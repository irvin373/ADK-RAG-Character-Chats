// Port of android ChatRows.kt: messages -> the flat list the thread renders.
import type { ChatMessage, MessageSegment } from '@/domain/models';
import { extractMood, parseSegments } from './chat-segments';
import { formatThreadDayStamp } from './conversation-time';
import { isEmojiOnlyMessage } from './emoji-message';

interface Base {
  rowKey: string;
}

interface FromMessage extends Base {
  message: ChatMessage;
}

export type ChatRow =
  | (Base & { kind: 'day'; label: string })
  | (FromMessage & { kind: 'note'; quote: string })
  | (FromMessage & { kind: 'image'; path: string })
  | (FromMessage & { kind: 'narration'; text: string })
  | (FromMessage & { kind: 'emoji'; text: string })
  | (FromMessage & { kind: 'bubble'; text: string; isFirstInGroup: boolean; isLastInGroup: boolean })
  | (FromMessage & { kind: 'seen' });

function segmentsOf(message: ChatMessage): MessageSegment[] {
  if (message.segments.length) return message.segments;
  if (!message.rawText.trim()) return [];
  return message.role === 'user'
    ? [{ type: 'dialogue', text: message.rawText.trim() }]
    : parseSegments(extractMood(message.rawText).text);
}

/** Index of the user message to mark as seen, or -1. */
function seenIndex(messages: ChatMessage[], lastReadAt?: string | null): number {
  const index = messages.findLastIndex((m) => m.role === 'user' && !m.isPending);
  if (index < 0) return -1;
  const answered = messages.slice(index + 1).some((m) => m.role === 'assistant');
  const read = !!lastReadAt && Date.parse(lastReadAt) >= Date.parse(messages[index].createdAt);
  return answered || read ? index : -1;
}

export function buildChatRows(
  messages: ChatMessage[],
  { lastReadAt, now = new Date() }: { lastReadAt?: string | null; now?: Date } = {},
): ChatRow[] {
  const rows: ChatRow[] = [];
  const seen = seenIndex(messages, lastReadAt);
  let previousDay = '';

  messages.forEach((message, index) => {
    const day = new Date(message.createdAt).toDateString();
    if (day !== previousDay) {
      rows.push({ kind: 'day', rowKey: `day:${day}`, label: formatThreadDayStamp(message.createdAt, now) });
      previousDay = day;
    }
    const quote = message.noteQuote?.trim();
    if (quote) rows.push({ kind: 'note', rowKey: `${message.key}:note`, message, quote });
    const path = message.attachmentPath?.trim();
    if (path) rows.push({ kind: 'image', rowKey: `${message.key}:image`, message, path });

    segmentsOf(message).forEach((segment, i) => {
      const rowKey = `${message.key}:seg:${i}`;
      const { text } = segment;
      if (segment.type === 'narration') rows.push({ kind: 'narration', rowKey, message, text });
      else if (isEmojiOnlyMessage(text)) rows.push({ kind: 'emoji', rowKey, message, text: text.trim() });
      else rows.push({ kind: 'bubble', rowKey, message, text, isFirstInGroup: true, isLastInGroup: true });
    });
    if (index === seen) rows.push({ kind: 'seen', rowKey: `${message.key}:seen`, message });
  });

  // Consecutive bubbles from one author form a group.
  const sameGroup = (a: ChatRow | undefined, role: ChatMessage['role']) =>
    a?.kind === 'bubble' && a.message.role === role;
  return rows.map((row, i) =>
    row.kind === 'bubble'
      ? {
          ...row,
          isFirstInGroup: !sameGroup(rows[i - 1], row.message.role),
          isLastInGroup: !sameGroup(rows[i + 1], row.message.role),
        }
      : row,
  );
}
