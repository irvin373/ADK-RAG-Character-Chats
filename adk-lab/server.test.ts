import assert from 'node:assert/strict';
import { request } from 'node:http';
import type { AddressInfo } from 'node:net';
import { after, test } from 'node:test';
import { createWebServer } from './server.ts';

const calls: unknown[] = [];
const server = createWebServer(async (input) => {
  calls.push(input);
  if (input.message === 'boom') throw new Error('model unavailable');
  return { sessionId: input.sessionId ?? 's-1', reply: 'Good day.', logs: ['[rag] 0 chunks'] };
});
await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
const { port } = server.address() as AddressInfo;
const base = `http://127.0.0.1:${port}`;
after(() => server.close());

const post = (body: unknown, type = 'application/json') =>
  fetch(`${base}/api/chat`, {
    method: 'POST',
    headers: { 'Content-Type': type },
    body: typeof body === 'string' ? body : JSON.stringify(body),
  });

test('serves the page', async () => {
  const res = await fetch(base);
  assert.equal(res.status, 200);
  assert.match(res.headers.get('content-type') ?? '', /text\/html/);
  assert.match(await res.text(), /id="root"/);
});

test('runs a turn and returns the reply and retrieval log', async () => {
  const res = await post({ message: ' hi ', mode: 'tool' });
  assert.equal(res.status, 200);
  assert.deepEqual(await res.json(), { sessionId: 's-1', reply: 'Good day.', logs: ['[rag] 0 chunks'] });
  assert.deepEqual(calls.at(-1), { message: 'hi', mode: 'tool', sessionId: undefined });
});

test('rejects bad input without running a turn', async () => {
  const before = calls.length;
  assert.equal((await post({ message: '  ', mode: 'tool' })).status, 400);
  assert.equal((await post({ message: 'hi', mode: 'root' })).status, 400);
  assert.equal((await post('not json')).status, 400);
  // Another website cannot post JSON here without a preflight, which is never granted.
  assert.equal((await post({ message: 'hi', mode: 'off' }, 'text/plain')).status, 415);
  assert.equal(calls.length, before);
});

test('rejects a foreign Host header (DNS rebinding)', async () => {
  const status = await new Promise<number>((resolve) => {
    request({ port, host: '127.0.0.1', path: '/', headers: { Host: 'evil.example' } }, (res) => {
      res.resume();
      resolve(res.statusCode ?? 0);
    }).end();
  });
  assert.equal(status, 403);
});

test('reports a failed turn', async () => {
  const res = await post({ message: 'boom', mode: 'off' });
  assert.equal(res.status, 500);
  assert.deepEqual(await res.json(), { error: 'model unavailable' });
});
