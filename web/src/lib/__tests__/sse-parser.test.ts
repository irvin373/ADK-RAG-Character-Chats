import { describe, expect, it } from 'vitest';
import { SseParser } from '@/lib/sse-parser';

const frame = (event: string, data: unknown) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;

describe('SseParser', () => {
  it('parses every event of the chat contract', () => {
    const parser = new SseParser();
    const events = parser.feed(
      frame('turn_started', { turn_id: 't1' }) +
        frame('segment_delta', { text: 'Hel' }) +
        frame('mood', { mood: ' Warm ' }) +
        frame('turn_completed', { message_id: 'm1', segments: [{ type: 'dialogue', text: 'Hello' }] }) +
        frame('turn_error', { error: 'generation_failed', detail: 'x' }),
    );
    expect(events).toEqual([
      { type: 'turn_started', turnId: 't1' },
      { type: 'segment_delta', text: 'Hel' },
      { type: 'mood', mood: 'warm' },
      { type: 'turn_completed', messageId: 'm1', segments: [{ type: 'dialogue', text: 'Hello' }] },
      { type: 'turn_error', error: 'generation_failed', detail: 'x' },
    ]);
  });

  it('tolerates any chunk split and CRLF line endings', () => {
    const raw = ': keep-alive\r\n' + frame('segment_delta', { text: 'a' }).replaceAll('\n', '\r\n');
    const parser = new SseParser();
    const events = [...raw].flatMap((ch) => parser.feed(ch));
    expect(events).toEqual([{ type: 'segment_delta', text: 'a' }]);
  });

  it('ignores unknown events, unlisted moods and bad JSON', () => {
    const parser = new SseParser();
    expect(
      parser.feed(frame('other', {}) + frame('mood', { mood: 'furious' }) + 'event: segment_delta\ndata: {\n\n'),
    ).toEqual([]);
  });

  it('flushes a last event that has no trailing blank line', () => {
    const parser = new SseParser();
    expect(parser.feed('event: segment_delta\ndata: {"text":"z"}')).toEqual([]);
    expect(parser.finish()).toEqual([{ type: 'segment_delta', text: 'z' }]);
  });
});
