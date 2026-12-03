// Pure social-world prompt builders and structured JSON parsers for post-notes.
//
// Uses story_id (never series_id) and imports all voice/register constants and
// renderers directly from ../_shared/chat-prompt.ts (A2/V8 single source of truth).

import {
  COMMON_EMOJI,
  type Persona,
  renderPersona,
  renderPostingStyle,
  TWEET_REGISTER,
  TYPED_NOT_SPOKEN,
} from '../_shared/chat-prompt.ts';

export const SOCIAL_EVENT_TONES = [
  'drama',
  'petty',
  'romantic',
  'awkward',
  'mundane',
  'funny',
  'vulnerable',
] as const;

export type SocialEventTone = (typeof SOCIAL_EVENT_TONES)[number];
export type ParticipantRole = 'involved' | 'witness' | 'unaware';

const VALID_TONES = new Set<string>(SOCIAL_EVENT_TONES);
const VALID_ROLES = new Set<string>(['involved', 'witness', 'unaware']);

export interface WorldCharacter {
  id: string;
  story_id: number;
  slug: string;
  display_name: string;
  persona: Persona;
}

export interface SocialEventParticipant {
  character_id: string;
  role: ParticipantRole;
  knows: string | null;
  hiding: string | null;
  stance: string | null;
}

export interface SocialEvent {
  id: string;
  story_id: number;
  summary: string;
  status: 'ongoing' | 'resolved';
  tone: SocialEventTone;
  last_referenced_at: string;
  participants: SocialEventParticipant[];
}

export interface RecentWorldNote {
  id: string;
  character_id: string;
  character_name?: string;
  kind: 'text' | 'music';
  body: string | null;
  song_title: string | null;
  artist: string | null;
  posted_at: string;
  event_id: string | null;
}

export interface ParsedSocialEvent {
  story_id: number;
  summary: string;
  status: 'ongoing' | 'resolved';
  tone: SocialEventTone;
  participants: SocialEventParticipant[];
}

export type ParsedNotePayload =
  | {
      ok: true;
      note:
        | { kind: 'text'; body: string }
        | { kind: 'music'; song_title: string; artist: string };
      resolvesEvent: boolean;
    }
  | { ok: false; error: string };

/** Safely extracts a plain JSON object from raw model output (handling code fences or prose). */
export function extractJsonObject(raw: string): Record<string, unknown> | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;

  const tryParse = (text: string): Record<string, unknown> | null => {
    try {
      const parsed = JSON.parse(text);
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        return parsed as Record<string, unknown>;
      }
      return null;
    } catch {
      return null;
    }
  };

  const direct = tryParse(trimmed);
  if (direct) return direct;

  const fenceMatch = trimmed.match(/```(?:json)?\s*([\s\S]*?)\s*```/i);
  if (fenceMatch) {
    const fenced = tryParse(fenceMatch[1].trim());
    if (fenced) return fenced;
  }

  // Scan for the first balanced {...} span outside string literals.
  const start = trimmed.indexOf('{');
  if (start === -1) return null;

  let depth = 0;
  let inString = false;
  let escaped = false;
  for (let i = start; i < trimmed.length; i++) {
    const ch = trimmed[i];
    if (inString) {
      if (escaped) {
        escaped = false;
      } else if (ch === '\\') {
        escaped = true;
      } else if (ch === '"') {
        inString = false;
      }
      continue;
    }
    if (ch === '"') {
      inString = true;
    } else if (ch === '{') {
      depth++;
    } else if (ch === '}') {
      depth--;
      if (depth === 0) {
        return tryParse(trimmed.slice(start, i + 1));
      }
    }
  }

  return null;
}

function cleanOptionalText(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

/** Parses and validates a social-event JSON response, pinning `story_id` and valid cast IDs. */
export function parseSocialEventPayload(
  raw: string,
  validCharacterIds: ReadonlySet<string>,
  storyId: number,
): { ok: true; event: ParsedSocialEvent } | { ok: false; error: string } {
  const obj = extractJsonObject(raw);
  if (!obj) return { ok: false, error: 'invalid_json' };

  const summary = cleanOptionalText(obj.summary);
  if (!summary) return { ok: false, error: 'missing_summary' };

  const rawTone = typeof obj.tone === 'string' ? obj.tone.trim().toLowerCase() : '';
  const tone: SocialEventTone = VALID_TONES.has(rawTone)
    ? (rawTone as SocialEventTone)
    : 'drama';

  const rawStatus = typeof obj.status === 'string' ? obj.status.trim().toLowerCase() : '';
  const status: 'ongoing' | 'resolved' = rawStatus === 'resolved' ? 'resolved' : 'ongoing';

  const seen = new Set<string>();
  const participants: SocialEventParticipant[] = [];
  if (Array.isArray(obj.participants)) {
    for (const item of obj.participants) {
      if (!item || typeof item !== 'object' || Array.isArray(item)) continue;
      const p = item as Record<string, unknown>;
      const cid = typeof p.character_id === 'string' ? p.character_id.trim() : '';
      if (!cid || !validCharacterIds.has(cid) || seen.has(cid)) continue;
      seen.add(cid);

      const rawRole = typeof p.role === 'string' ? p.role.trim().toLowerCase() : '';
      const role: ParticipantRole = VALID_ROLES.has(rawRole)
        ? (rawRole as ParticipantRole)
        : 'involved';

      participants.push({
        character_id: cid,
        role,
        knows: cleanOptionalText(p.knows),
        hiding: cleanOptionalText(p.hiding),
        stance: cleanOptionalText(p.stance),
      });
    }
  }

  if (participants.length === 0) {
    return { ok: false, error: 'missing_valid_participants' };
  }

  return {
    ok: true,
    event: {
      story_id: storyId,
      summary,
      status,
      tone,
      participants,
    },
  };
}

/** Parses and validates a character note JSON response (`text` or `music`). */
export function parseGeneratedNotePayload(raw: string): ParsedNotePayload {
  const obj = extractJsonObject(raw);
  if (!obj) return { ok: false, error: 'invalid_json' };

  const resolvesEvent = obj.resolves_event === true;
  const rawKind = typeof obj.kind === 'string' ? obj.kind.trim().toLowerCase() : '';

  if (rawKind === 'music') {
    if (typeof obj.song_title !== 'string' || typeof obj.artist !== 'string') {
      return { ok: false, error: 'missing_music_fields' };
    }
    return {
      ok: true,
      note: {
        kind: 'music',
        song_title: obj.song_title.trim(),
        artist: obj.artist.trim(),
      },
      resolvesEvent,
    };
  }

  if (rawKind === '' || rawKind === 'text') {
    if (typeof obj.body !== 'string') {
      return { ok: false, error: 'missing_body' };
    }
    return {
      ok: true,
      note: {
        kind: 'text',
        body: obj.body.trim(),
      },
      resolvesEvent,
    };
  }

  return { ok: false, error: `unsupported_kind:${rawKind}` };
}

/** Builds the system + user prompt to create one new social event for a story cast. */
export function buildCreateEventPrompt(input: {
  storyId: number;
  storyTitle: string;
  leadCharacter: WorldCharacter;
  cast: readonly WorldCharacter[];
  recentEvents: readonly SocialEvent[];
  recentNotes: readonly RecentWorldNote[];
}): { system: string; message: string } {
  const storyCast = input.cast.filter((c) => c.story_id === input.storyId);
  const castDescriptions = storyCast.map((c) => {
    const id = c.persona.identity ?? {};
    const role = typeof id.role === 'string' ? ` (${id.role})` : '';
    const rels = Array.isArray((c.persona.persona as Record<string, unknown>)?.known_relationships)
      ? ((c.persona.persona as Record<string, unknown>).known_relationships as Record<string, unknown>[])
          .map((r) => `${r.character}: ${r.relation}`)
          .join('; ')
      : '';
    return `- id="${c.id}" name="${c.display_name}" slug="${c.slug}"${role}${rels ? ` | ${rels}` : ''}`;
  });

  const recentEventLines = input.recentEvents
    .filter((e) => e.story_id === input.storyId)
    .slice(0, 5)
    .map((e) => `- [${e.status}/${e.tone}] ${e.summary}`);

  const recentNoteLines = input.recentNotes
    .slice(0, 6)
    .map((n) =>
      n.kind === 'music'
        ? `- ${n.character_name ?? n.character_id}: [music] ${n.song_title} - ${n.artist}`
        : `- ${n.character_name ?? n.character_id}: ${n.body}`
    );

  const system = [
    'You generate behind-the-scenes social incidents for fictional story characters.',
    'These incidents motivate short status notes characters post publicly.',
    'Never invent an ending to the main canon plot. Keep incidents grounded in everyday friction, small embarrassments, jealousies, overheard remarks, minor schemes, or quiet tenderness among the cast.',
    'Return ONLY valid JSON matching the requested schema, with no extra commentary.',
  ].join('\n');

  const message = [
    `Story: ${input.storyTitle} (story_id: ${input.storyId})`,
    `Focus character: ${input.leadCharacter.display_name} (${input.leadCharacter.id})`,
    '',
    'Cast in this story:',
    ...castDescriptions,
    recentEventLines.length > 0 ? '\nRecent incidents (do NOT repeat these):' : '',
    ...recentEventLines,
    recentNoteLines.length > 0 ? '\nRecent public notes:' : '',
    ...recentNoteLines,
    '',
    'Create ONE fresh incident for this story_id. Include the focus character (and any relevant cast members) in participants.',
    'Output JSON with exactly these fields:',
    '{',
    '  "summary": "objective third-person record of what actually happened (1-2 sentences)",',
    `  "tone": one of ${JSON.stringify(SOCIAL_EVENT_TONES)},`,
    '  "status": "ongoing" or "resolved",',
    '  "participants": [',
    '    {',
    '      "character_id": "uuid from cast above",',
    '      "role": "involved" | "witness" | "unaware",',
    '      "knows": "what this character thinks happened",',
    '      "hiding": "what this character is concealing (or null)",',
    '      "stance": "how this character feels about it"',
    '    }',
    '  ]',
    '}',
  ]
    .filter((l) => l !== '')
    .join('\n');

  return { system, message };
}

/** Builds the system + user prompt for a character's public note grounded in a social event. */
export function buildNotePrompt(input: {
  character: WorldCharacter;
  storyId: number;
  event: SocialEvent | ParsedSocialEvent;
  participant: SocialEventParticipant | null;
  recentNotes: readonly RecentWorldNote[];
  replyToNote?: RecentWorldNote | null;
  retryReason?: string | null;
}): { system: string; message: string } {
  const identity = renderPersona(input.character.persona);
  const postingStyle = renderPostingStyle(
    (input.character.persona.persona as Record<string, unknown> | undefined)?.posting_style,
  );

  const system = [
    'You are writing ONE short public status note (like a close-friends / Instagram Note) posted by a fictional character.',
    'Keep everything safe: no sexually explicit content, nothing sexual or romantic involving anyone under 18.',
    '\n--- WHO YOU ARE ---\n' + identity,
    postingStyle ? '\n--- HOW YOU TYPE ---\n' + postingStyle : '',
    '\n--- HOW NOTES ARE TYPED ---\n' + TWEET_REGISTER,
    TYPED_NOT_SPOKEN,
    `Emoji, only if it fits naturally: ${COMMON_EMOJI}. Never a row of emoji.`,
    'Return ONLY a single JSON object. No markdown fences, no commentary.',
  ]
    .filter(Boolean)
    .join('\n');

  const recentBodies = input.recentNotes
    .slice(0, 8)
    .map((n) =>
      n.kind === 'music'
        ? `- ${n.character_name ?? n.character_id}: [music] ${n.song_title} - ${n.artist}`
        : `- ${n.character_name ?? n.character_id}: ${n.body}`
    );

  const participantBlock = input.participant
    ? [
        `Your role: ${input.participant.role}`,
        input.participant.knows ? `What you think happened: ${input.participant.knows}` : '',
        input.participant.stance ? `Your stance: ${input.participant.stance}` : '',
        input.participant.hiding
          ? `What you are HIDING (never confess directly; let it shape what you deflect or subtweet): ${input.participant.hiding}`
          : '',
      ].filter(Boolean)
    : ['You caught wind of this happening around you.'];

  const message = [
    `<world_event story_id="${input.storyId}" tone="${input.event.tone}">`,
    `What happened: ${input.event.summary}`,
    ...participantBlock,
    '</world_event>',
    input.replyToNote
      ? `\n<replying_to>\n${input.replyToNote.character_name ?? 'Someone'} just posted: "${
          input.replyToNote.body ?? `${input.replyToNote.song_title} - ${input.replyToNote.artist}`
        }"\nReact or subtweet back without repeating their words.\n</replying_to>`
      : '',
    recentBodies.length > 0
      ? '\n<recent_notes>\nDo NOT repeat or paraphrase any of these recent notes:\n' +
        recentBodies.join('\n') +
        '\n</recent_notes>'
      : '',
    input.retryReason
      ? `\nCORRECTION REQUIRED: Your previous draft was rejected (${input.retryReason}). Follow every constraint strictly.`
      : '',
    '\nRules for your note:',
    '- Usually choose kind "text" (~85% of the time); occasionally choose kind "music" if a song fits the mood better.',
    '- If kind = "text": body MUST be 1-60 characters, trimmed, non-empty, START LOWERCASE (no leading capital letter), NO trailing "." (period), NO surrounding quotes, NO markdown/asterisks, NO [mood:...] tag.',
    '- If kind = "music": song_title <= 34 chars and artist <= 34 chars, both non-empty, no quotes/markdown.',
    '- Set "resolves_event": true only if this event is now over/settled, otherwise false.',
    'Output JSON ONLY:',
    '{"kind":"text","body":"...","resolves_event":false}  OR  {"kind":"music","song_title":"...","artist":"...","resolves_event":false}',
  ]
    .filter(Boolean)
    .join('\n');

  return { system, message };
}
