// Pure request validation for chat-image. No Supabase, network or env access.

export interface ImageUpload {
  sessionId: string;
  mime: string;
  data: string;
  width: number;
  height: number;
}

export type ImageValidation =
  | { ok: true; value: ImageUpload }
  | { ok: false; status: number; error: string };

/** Must agree with the chat-images bucket's allowed_mime_types. */
export const MIME_EXT: Record<string, string> = {
  'image/jpeg': 'jpg',
  'image/png': 'png',
  'image/webp': 'webp',
};

/** 6 MB, matching the bucket's file_size_limit (6291456). */
export const MAX_BYTES = 6 * 1024 * 1024;
export const MAX_DIMENSION = 4096;

// Same shape as chat/validate.ts; duplicated on purpose (small, avoids a cross-function import).
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const B64_RE = /^[A-Za-z0-9+/]*={0,2}$/;

const fail = (status: number, error: string): ImageValidation => ({ ok: false, status, error });

/** base64 decodes to 3 bytes per 4 chars, less any padding. */
export function decodedBytes(b64: string): number {
  const padding = b64.endsWith('==') ? 2 : b64.endsWith('=') ? 1 : 0;
  return Math.floor((b64.length * 3) / 4) - padding;
}

function dimension(v: unknown): number | null {
  const n = typeof v === 'string' && v.trim() !== '' ? Number(v) : v;
  return typeof n === 'number' && Number.isInteger(n) && n >= 1 ? n : null;
}

export function validateImageUpload(body: unknown): ImageValidation {
  if (typeof body !== 'object' || body === null || Array.isArray(body)) {
    return fail(400, 'bad_request');
  }
  const b = body as Record<string, unknown>;
  const { session_id: sessionId, mime_type: mime, data } = b;
  if (typeof sessionId !== 'string' || !UUID_RE.test(sessionId)) return fail(400, 'bad_request');
  if (typeof mime !== 'string' || !mime) return fail(400, 'bad_request');
  if (typeof data !== 'string' || !data) return fail(400, 'bad_request');
  if (!Object.hasOwn(MIME_EXT, mime)) return fail(415, 'unsupported_type');
  if (!B64_RE.test(data) || data.length % 4 !== 0) return fail(400, 'bad_request');

  const width = dimension(b.width);
  const height = dimension(b.height);
  if (width === null || height === null) return fail(400, 'bad_dimensions');
  if (width > MAX_DIMENSION || height > MAX_DIMENSION) return fail(413, 'image_too_large');
  if (decodedBytes(data) > MAX_BYTES) return fail(413, 'image_too_large');

  return { ok: true, value: { sessionId, mime, data, width, height } };
}
