import { describe, expect, it } from 'vitest';
import { forwardToFunction } from '@/lib/proxy';

const config = { url: 'http://supabase.test', anonKey: 'anon-key' };

function request(headers: Record<string, string> = { authorization: 'Bearer user-jwt' }) {
  return new Request('http://web.test/api/chat', {
    method: 'POST',
    headers: { 'content-type': 'application/json', ...headers },
    body: '{"message":"hi"}',
  });
}

function upstream(response: Response) {
  const calls: { url: string; init: RequestInit }[] = [];
  const fetcher = (async (url: string, init: RequestInit) => {
    calls.push({ url, init });
    return response;
  }) as unknown as typeof fetch;
  return { calls, fetcher };
}

describe('forwardToFunction', () => {
  it('forwards the user token, anon key and body to the edge function', async () => {
    const { calls, fetcher } = upstream(new Response('{}'));
    await forwardToFunction('chat', request(), config, fetcher);

    expect(calls[0].url).toBe('http://supabase.test/functions/v1/chat');
    const headers = new Headers(calls[0].init.headers);
    expect(headers.get('authorization')).toBe('Bearer user-jwt');
    expect(headers.get('apikey')).toBe('anon-key');
    expect(headers.get('content-type')).toBe('application/json');
    expect(new TextDecoder().decode(calls[0].init.body as ArrayBuffer)).toBe('{"message":"hi"}');
  });

  it('does not forward other browser headers', async () => {
    const { calls, fetcher } = upstream(new Response('{}'));
    await forwardToFunction('chat', request({ authorization: 'Bearer t', cookie: 'a=1' }), config, fetcher);
    expect(new Headers(calls[0].init.headers).get('cookie')).toBeNull();
  });

  it('streams server-sent events through without buffering', async () => {
    let controller!: ReadableStreamDefaultController<Uint8Array>;
    const body = new ReadableStream<Uint8Array>({ start: (c) => void (controller = c) });
    const { fetcher } = upstream(new Response(body, { headers: { 'content-type': 'text/event-stream' } }));

    // Resolves while the upstream stream is still open.
    const res = await forwardToFunction('chat', request(), config, fetcher);
    expect(res.headers.get('content-type')).toBe('text/event-stream; charset=utf-8');
    expect(res.headers.get('cache-control')).toBe('no-cache, no-transform');
    expect(res.headers.get('x-accel-buffering')).toBe('no');

    controller.enqueue(new TextEncoder().encode('event: turn_started\n\n'));
    const { value } = await res.body!.getReader().read();
    expect(new TextDecoder().decode(value)).toBe('event: turn_started\n\n');
  });

  it('keeps the upstream status and JSON error', async () => {
    const { fetcher } = upstream(
      new Response('{"error":"session_not_found"}', { status: 404, headers: { 'content-type': 'application/json' } }),
    );
    const res = await forwardToFunction('chat', request(), config, fetcher);
    expect(res.status).toBe(404);
    expect(await res.json()).toEqual({ error: 'session_not_found' });
  });

  it('rejects a request without a user token', async () => {
    const { calls, fetcher } = upstream(new Response('{}'));
    const res = await forwardToFunction('chat', request({}), config, fetcher);
    expect(res.status).toBe(401);
    expect(calls).toHaveLength(0);
  });

  it('answers 502 when the function cannot be reached', async () => {
    const fetcher = (async () => {
      throw new Error('ECONNREFUSED');
    }) as unknown as typeof fetch;
    const res = await forwardToFunction('chat', request(), config, fetcher);
    expect(res.status).toBe(502);
    expect(await res.json()).toEqual({ error: 'upstream_unavailable' });
  });
});
