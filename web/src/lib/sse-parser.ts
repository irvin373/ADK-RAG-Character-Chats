// Port of android SseParser.kt: events of supabase/functions/chat/sse.ts.
import type { MessageSegment } from '@/domain/models';
import { MOODS } from './chat-segments';

export type ChatSseEvent =
  | { type: 'turn_started'; turnId: string }
  | { type: 'segment_delta'; text: string }
  | { type: 'mood'; mood: string }
  | { type: 'turn_completed'; messageId: string; segments: MessageSegment[] }
  | { type: 'turn_error'; error: string; detail?: string };

function toEvent(name: string, payload: string): ChatSseEvent | null {
  let data: any;
  try {
    data = JSON.parse(payload);
  } catch {
    return null;
  }
  switch (name) {
    case 'turn_started':
      return typeof data?.turn_id === 'string' ? { type: name, turnId: data.turn_id } : null;
    case 'segment_delta':
      return typeof data?.text === 'string' ? { type: name, text: data.text } : null;
    case 'mood': {
      const mood = typeof data?.mood === 'string' ? data.mood.trim().toLowerCase() : '';
      return MOODS.includes(mood) ? { type: name, mood } : null;
    }
    case 'turn_completed':
      return typeof data?.message_id === 'string'
        ? { type: name, messageId: data.message_id, segments: data.segments ?? [] }
        : null;
    case 'turn_error':
      return typeof data?.error === 'string'
        ? { type: name, error: data.error, ...(data.detail ? { detail: data.detail } : {}) }
        : null;
    default:
      return null;
  }
}

/** Incremental parser: tolerates any chunk split, CRLF and comment lines. */
export class SseParser {
  private buffer = '';
  private event = '';
  private data: string[] = [];
  private skipLineFeed = false;

  feed(chunk: string): ChatSseEvent[] {
    const out: ChatSseEvent[] = [];
    for (const ch of chunk) {
      if (this.skipLineFeed) {
        this.skipLineFeed = false;
        if (ch === '\n') continue;
      }
      if (ch === '\r' || ch === '\n') {
        this.skipLineFeed = ch === '\r';
        this.line(this.buffer, out);
        this.buffer = '';
      } else {
        this.buffer += ch;
      }
    }
    return out;
  }

  /** Flushes a last event when the stream ends without a blank line. */
  finish(): ChatSseEvent[] {
    const out: ChatSseEvent[] = [];
    if (this.buffer) this.line(this.buffer, out);
    this.buffer = '';
    this.dispatch(out);
    return out;
  }

  private line(line: string, out: ChatSseEvent[]) {
    if (!line) return this.dispatch(out);
    if (line.startsWith(':')) return;
    const colon = line.indexOf(':');
    const field = colon < 0 ? line : line.slice(0, colon);
    const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
    if (field === 'event') this.event = value;
    else if (field === 'data') this.data.push(value);
  }

  private dispatch(out: ChatSseEvent[]) {
    const event = this.data.length ? toEvent(this.event || 'message', this.data.join('\n')) : null;
    this.event = '';
    this.data = [];
    if (event) out.push(event);
  }
}
