// Port of android ChatSegments.kt.
import type { MessageSegment, SegmentType } from '@/domain/models';

/** Mirrors `MOODS` in supabase/functions/_shared/chat-prompt.ts. */
export const MOODS: readonly string[] = [
  'curious',
  'playful',
  'guarded',
  'warm',
  'restless',
  'wounded',
  'cold',
  'amused',
  'conflicted',
];

const MOOD_TAG = /\[mood:\s*([a-zA-Z]+)\s*\]\s*$/;
const ASTERISK_RUN = /\*([^*]+)\*/g;
const STARTS_LINE = /(^|\n)\s*$/;

export function extractMood(raw: string): { text: string; mood: string | null } {
  const match = MOOD_TAG.exec(raw);
  if (!match) return { text: raw.trim(), mood: null };
  const candidate = match[1].toLowerCase();
  return { text: raw.slice(0, match.index).trim(), mood: MOODS.includes(candidate) ? candidate : null };
}

/** Splits *action* clauses from speech; short mid-sentence emphasis stays in the sentence. */
export function parseSegments(raw: string): MessageSegment[] {
  const segments: MessageSegment[] = [];
  const push = (type: SegmentType, text: string) => {
    for (const part of type === 'narration' ? [text] : text.split(/\n+/)) {
      const trimmed = part.trim();
      if (trimmed) segments.push({ type, text: trimmed });
    }
  };

  let last = 0;
  let pending = '';
  for (const match of raw.matchAll(ASTERISK_RUN)) {
    const before = raw.slice(last, match.index);
    const inner = match[1];
    last = match.index + match[0].length;
    if (!STARTS_LINE.test(before) && inner.trim().split(/\s+/).length < 3) {
      pending += before + inner;
      continue;
    }
    push('dialogue', pending + before);
    pending = '';
    push('narration', inner);
  }
  push('dialogue', pending + raw.slice(last));
  return segments;
}
