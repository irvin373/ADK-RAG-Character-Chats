import { assertEquals } from 'jsr:@std/assert@1';
import { beginTurnErrorCode, validateTurnRequest } from './validate.ts';
import { sse } from './sse.ts';

const U = '11111111-1111-1111-1111-111111111111';
const S = '22222222-2222-2222-2222-222222222222';
const ctx = { userId: U, maxInputChars: 10 };
const base = { session_id: S, client_turn_id: 't1', message: 'hello' };

function fail(body: unknown, status: number, error: string) {
  assertEquals(validateTurnRequest(body, ctx), { ok: false, status, error });
}
function ok(body: unknown) {
  const r = validateTurnRequest(body, ctx);
  if (!r.ok) throw new Error(`expected ok, got ${r.status} ${r.error}`);
  return r.value;
}

Deno.test('non-object body is bad_request', () => {
  fail(null, 400, 'bad_request');
  fail('x', 400, 'bad_request');
  fail([], 400, 'bad_request');
});
Deno.test('missing or non-string ids are bad_request', () => {
  fail({ ...base, session_id: undefined }, 400, 'bad_request');
  fail({ ...base, client_turn_id: '' }, 400, 'bad_request');
  fail({ ...base, session_id: 5 }, 400, 'bad_request');
});
Deno.test('non-string message without opening is bad_request', () => {
  fail({ ...base, message: undefined }, 400, 'bad_request');
  fail({ ...base, message: 5 }, 400, 'bad_request');
});
Deno.test('empty or whitespace message without attachment is empty_message', () => {
  fail({ ...base, message: '' }, 400, 'empty_message');
  fail({ ...base, message: '  \n\t ' }, 400, 'empty_message');
  fail({ ...base, message: '', attachment_path: '   ' }, 400, 'empty_message');
});
Deno.test('length boundary is measured on the trimmed message', () => {
  assertEquals(ok({ ...base, message: 'a'.repeat(10) }).message, 'a'.repeat(10));
  fail({ ...base, message: 'a'.repeat(11) }, 400, 'message_too_long');
  // padding does not count toward the limit
  assertEquals(ok({ ...base, message: `  ${'a'.repeat(10)}  ` }).message, 'a'.repeat(10));
  fail({ ...base, message: `  ${'a'.repeat(11)}  ` }, 400, 'message_too_long');
});
Deno.test('attachment-only is valid', () => {
  const v = ok({ ...base, message: '', attachment_path: `${U}/${S}/a.jpg` });
  assertEquals(v.attachment_path, `${U}/${S}/a.jpg`);
  assertEquals(v.message, '');
});
Deno.test('opening with empty or missing message is valid', () => {
  const v = ok({ ...base, message: '', opening: true });
  assertEquals(v.opening, true);
  assertEquals(ok({ ...base, message: undefined, opening: true }).message, '');
  assertEquals(ok(base).opening, false);
});
Deno.test('note_quote trimmed and cut to 300', () => {
  assertEquals(ok({ ...base, note_quote: '  hi  ' }).note_quote, 'hi');
  assertEquals(ok({ ...base, note_quote: 'x'.repeat(400) }).note_quote.length, 300);
  assertEquals(ok(base).note_quote, '');
  assertEquals(ok({ ...base, note_quote: 7 }).note_quote, '');
});
Deno.test('bad attachment paths are 403 bad_attachment', () => {
  const bad = [
    `other/${S}/a.jpg`,
    `${U}/other/a.jpg`,
    `${U}/${S}/../x.jpg`,
    `${U}/${S}/a/b.jpg`,
    `${U}/${S}`,
    `${U}/${S}/`,
    `${U}/${S}/..`,
    `${U}/${S}/.`,
    `${U}//a.jpg`,
    `${U}/${S}//a.jpg`,
    `/${U}/${S}/a.jpg`,
    `${U}\\${S}\\a.jpg`,
    `${U}/${S}/a\\b.jpg`,
    `${U}/./a.jpg`,
    `../${S}/a.jpg`,
    U,
  ];
  for (const p of bad) fail({ ...base, attachment_path: p }, 403, 'bad_attachment');
  fail({ ...base, attachment_path: 5 }, 403, 'bad_attachment');
});
Deno.test('foreign attachment is rejected alongside a valid message', () => {
  fail({ ...base, attachment_path: `x/${S}/a.jpg` }, 403, 'bad_attachment');
});
Deno.test('attachment dimensions: positive integers kept, else null; null without attachment', () => {
  const path = `${U}/${S}/a.jpg`;
  const v = ok({ ...base, attachment_path: path, attachment_width: 800, attachment_height: 600 });
  assertEquals([v.attachment_width, v.attachment_height], [800, 600]);
  const w = ok({ ...base, attachment_path: path, attachment_width: '640', attachment_height: -1 });
  assertEquals([w.attachment_width, w.attachment_height], [640, null]);
  const z = ok({ ...base, attachment_path: path, attachment_width: 1.5, attachment_height: 'abc' });
  assertEquals([z.attachment_width, z.attachment_height], [null, null]);
  const n = ok({ ...base, attachment_width: 800, attachment_height: 600 });
  assertEquals([n.attachment_path, n.attachment_width, n.attachment_height], [null, null, null]);
});
Deno.test('non-uuid session_id is bad_request, even with a matching path', () => {
  fail({ ...base, session_id: '..', attachment_path: `${U}/../a.jpg` }, 400, 'bad_request');
  fail({ ...base, session_id: 'abc' }, 400, 'bad_request');
  assertEquals(ok({ ...base, session_id: S.toUpperCase() }).session_id, S.toUpperCase());
});
Deno.test('any dot segment, null byte refused; %2e%2e is a literal file name', () => {
  fail({ ...base, attachment_path: `${U}/../${S}/a.jpg` }, 403, 'bad_attachment');
  fail({ ...base, attachment_path: `${U}/${S}/a\0.jpg` }, 403, 'bad_attachment');
  fail({ ...base, attachment_path: `./${S}/a.jpg` }, 403, 'bad_attachment');
  // Storage treats the name literally (no URL decoding of the object key), so this is allowed.
  assertEquals(ok({ ...base, attachment_path: `${U}/${S}/%2e%2e` }).attachment_path, `${U}/${S}/%2e%2e`);
});
Deno.test('sse formats an event', () => {
  assertEquals(sse('mood', { mood: 'x' }), 'event: mood\ndata: {"mood":"x"}\n\n');
});
Deno.test('begin_chat_turn errors: cap 429, session_not_found 404, anything else 429 turn_failed', () => {
  const cap = { status: 429, error: 'daily_chat_limit_reached' };
  assertEquals(beginTurnErrorCode('daily_chat_limit_reached'), cap);
  assertEquals(beginTurnErrorCode('ERROR: daily_chat_limit_reached (P0001)'), cap);
  assertEquals(beginTurnErrorCode('session_not_found'), { status: 404, error: 'session_not_found' });
  const other = { status: 429, error: 'turn_failed' };
  assertEquals(beginTurnErrorCode('not_authenticated'), other);
  assertEquals(beginTurnErrorCode('insufficient_coins'), other);
  assertEquals(beginTurnErrorCode(''), other);
});
