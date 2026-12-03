import { assertEquals } from 'jsr:@std/assert@1';
import { validateImageUpload } from './validate.ts';

const SID = '123e4567-e89b-42d3-a456-426614174000';
const ok = { session_id: SID, mime_type: 'image/jpeg', data: 'AAAA', width: 100, height: 80 };
const fail = (body: unknown, status: number, error: string) =>
  assertEquals(validateImageUpload(body), { ok: false, status, error });

Deno.test('valid jpeg passes', () => {
  assertEquals(validateImageUpload(ok), {
    ok: true,
    value: { sessionId: SID, mime: 'image/jpeg', data: 'AAAA', width: 100, height: 80 },
  });
});

Deno.test('png and webp pass', () => {
  for (const mime_type of ['image/png', 'image/webp']) {
    assertEquals(validateImageUpload({ ...ok, mime_type }).ok, true);
  }
});

Deno.test('non-object and missing fields are bad_request', () => {
  fail(null, 400, 'bad_request');
  fail([], 400, 'bad_request');
  fail('x', 400, 'bad_request');
  fail({ ...ok, session_id: undefined }, 400, 'bad_request');
  fail({ ...ok, mime_type: undefined }, 400, 'bad_request');
  fail({ ...ok, data: undefined }, 400, 'bad_request');
  fail({ ...ok, data: '' }, 400, 'bad_request');
});

Deno.test('session_id must be a uuid', () => {
  fail({ ...ok, session_id: 'abc' }, 400, 'bad_request');
  fail({ ...ok, session_id: '../x' }, 400, 'bad_request');
});

Deno.test('data must be base64', () => {
  fail({ ...ok, data: 'not base64!' }, 400, 'bad_request');
});

Deno.test('gif is unsupported_type 415', () => {
  fail({ ...ok, mime_type: 'image/gif' }, 415, 'unsupported_type');
});

Deno.test('bad dimensions', () => {
  for (const v of [0, -1, 1.5, NaN, 'abc', null, undefined]) {
    fail({ ...ok, width: v }, 400, 'bad_dimensions');
    fail({ ...ok, height: v }, 400, 'bad_dimensions');
  }
});

Deno.test('4096 passes, 4097 on either edge is image_too_large', () => {
  assertEquals(validateImageUpload({ ...ok, width: 4096, height: 4096 }).ok, true);
  fail({ ...ok, width: 4097 }, 413, 'image_too_large');
  fail({ ...ok, height: 4097 }, 413, 'image_too_large');
});

Deno.test('decoded size over 6 MB is 413, exactly 6 MB passes', () => {
  const max = 6 * 1024 * 1024; // divisible by 3, no padding
  assertEquals(validateImageUpload({ ...ok, data: 'A'.repeat((max / 3) * 4) }).ok, true);
  fail({ ...ok, data: 'A'.repeat((max / 3) * 4 + 4) }, 413, 'image_too_large');
});
