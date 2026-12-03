// Pure request validation for the chat function. Depends only on its input:
// no Supabase, network or environment access.

export interface TurnRequest {
  session_id: string;
  message: string;
  client_turn_id: string;
  opening: boolean;
  note_quote: string;
  attachment_path: string | null;
  attachment_width: number | null;
  attachment_height: number | null;
}

export type ValidationResult =
  | { ok: true; value: TurnRequest }
  | { ok: false; status: number; error: string };

const NOTE_QUOTE_MAX = 300;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

const fail = (status: number, error: string): ValidationResult => ({ ok: false, status, error });

// Exactly <userId>/<sessionId>/<file>: no empty, '.' or '..' segments, no backslash.
function attachmentPathOk(path: string, userId: string, sessionId: string): boolean {
  if (path.includes('\\') || path.includes('\0')) return false;
  const parts = path.split('/');
  if (parts.length !== 3) return false;
  // Any empty, '.' or '..' segment is refused, whatever it is compared to.
  if (parts.some((p) => p === '' || p === '.' || p === '..')) return false;
  const [owner, session] = parts;
  return owner === userId && session === sessionId;
}

function dimension(v: unknown): number | null {
  const n = typeof v === 'string' && v.trim() !== '' ? Number(v) : v;
  return typeof n === 'number' && Number.isInteger(n) && n > 0 ? n : null;
}

export function validateTurnRequest(
  body: unknown,
  ctx: { userId: string; maxInputChars: number },
): ValidationResult {
  if (typeof body !== 'object' || body === null || Array.isArray(body)) {
    return fail(400, 'bad_request');
  }
  const b = body as Record<string, unknown>;
  if (typeof b.session_id !== 'string' || !UUID_RE.test(b.session_id)) return fail(400, 'bad_request');
  if (typeof b.client_turn_id !== 'string' || !b.client_turn_id) return fail(400, 'bad_request');

  const opening = b.opening === true;
  if (!opening && typeof b.message !== 'string') return fail(400, 'bad_request');

  // Length is measured on the trimmed message, as the reference does.
  const message = (typeof b.message === 'string' ? b.message : '').trim();
  const noteQuote = (typeof b.note_quote === 'string' ? b.note_quote : '')
    .trim().slice(0, NOTE_QUOTE_MAX);
  const rawAttachment = b.attachment_path;
  if (rawAttachment !== undefined && rawAttachment !== null && typeof rawAttachment !== 'string') {
    return fail(403, 'bad_attachment');
  }
  const attachment = (rawAttachment ?? '').trim() || null;

  if (!opening && !message && !attachment) return fail(400, 'empty_message');
  if (message.length > ctx.maxInputChars) return fail(400, 'message_too_long');
  if (attachment && !attachmentPathOk(attachment, ctx.userId, b.session_id)) {
    return fail(403, 'bad_attachment');
  }

  return {
    ok: true,
    value: {
      session_id: b.session_id,
      message,
      client_turn_id: b.client_turn_id,
      opening,
      note_quote: noteQuote,
      attachment_path: attachment,
      attachment_width: attachment ? dimension(b.attachment_width) : null,
      attachment_height: attachment ? dimension(b.attachment_height) : null,
    },
  };
}

/** Maps a begin_chat_turn error message to the client response. */
export function beginTurnErrorCode(message: string): { status: number; error: string } {
  if (message.includes('daily_chat_limit')) return { status: 429, error: 'daily_chat_limit_reached' };
  if (message.includes('session_not_found')) return { status: 404, error: 'session_not_found' };
  return { status: 429, error: 'turn_failed' };
}
