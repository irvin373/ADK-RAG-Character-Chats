// Port of android ChatTurnCompleted.kt (V5): idempotent merge of a finished turn.
import type { ChatMessage, MessageSegment } from '@/domain/models';
import { extractMood, parseSegments } from './chat-segments';

export interface CompletedTurn {
  optimisticUserMessage: ChatMessage | null;
  assistantMessageId: string;
  assistantSegments: MessageSegment[];
  assistantRawText?: string;
  confirmedUserServerId?: string | null;
  completedAt?: string;
}

export function withCompletedTurn(messages: ChatMessage[], turn: CompletedTurn): ChatMessage[] {
  const { optimisticUserMessage: user, assistantMessageId: id, confirmedUserServerId = null } = turn;
  const updated = [...messages];
  const findReply = () =>
    updated.findIndex((m) => m.serverId === id || (m.role === 'assistant' && m.key === id));

  if (user) {
    const index = updated.findIndex(
      (m) => m.key === user.key || (confirmedUserServerId !== null && m.serverId === confirmedUserServerId),
    );
    if (index >= 0) {
      const existing = updated[index];
      updated[index] = {
        ...existing,
        key: user.key,
        serverId: confirmedUserServerId ?? existing.serverId,
        isPending: false,
      };
    } else {
      const confirmed = { ...user, serverId: confirmedUserServerId ?? user.serverId, isPending: false };
      const reply = findReply();
      if (reply >= 0) updated.splice(reply, 0, confirmed);
      else updated.push(confirmed);
    }
  }

  const cleaned = extractMood(turn.assistantRawText ?? '').text;
  const segments = turn.assistantSegments.length
    ? turn.assistantSegments
    : cleaned
      ? parseSegments(cleaned)
      : [];
  const rawText = cleaned || segments.map((s) => s.text).join('\n');

  const reply = findReply();
  if (reply >= 0) {
    const existing = updated[reply];
    updated[reply] = {
      ...existing,
      serverId: id,
      isPending: false,
      segments: segments.length ? segments : existing.segments,
      rawText: rawText || existing.rawText,
    };
  } else {
    updated.push({
      key: id,
      serverId: id,
      isPending: false,
      role: 'assistant',
      segments,
      rawText,
      createdAt: turn.completedAt ?? new Date().toISOString(),
    });
  }
  return updated;
}
