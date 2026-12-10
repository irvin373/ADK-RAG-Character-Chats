// Server-side pass-through to Supabase edge functions, which have no CORS headers.

export interface ProxyConfig {
  url: string;
  anonKey: string;
}

export type EdgeFunction = 'chat' | 'chat-image' | 'delete-account' | 'note-responses' | 'debug-prompt';

export function proxyConfig(): ProxyConfig {
  const url = process.env.NEXT_PUBLIC_SUPABASE_URL;
  const anonKey = process.env.NEXT_PUBLIC_SUPABASE_ANON_KEY;
  if (!url || !anonKey) throw new Error('NEXT_PUBLIC_SUPABASE_URL and NEXT_PUBLIC_SUPABASE_ANON_KEY are required');
  return { url, anonKey };
}

export async function forwardToFunction(
  name: EdgeFunction,
  request: Request,
  config: ProxyConfig = proxyConfig(),
  fetcher: typeof fetch = fetch,
): Promise<Response> {
  const authorization = request.headers.get('authorization');
  if (!authorization) return Response.json({ error: 'unauthorized' }, { status: 401 });

  // Only these headers cross over; cookies and the rest stay in the browser.
  const headers = new Headers({ authorization, apikey: config.anonKey });
  const contentType = request.headers.get('content-type');
  if (contentType) headers.set('content-type', contentType);

  let upstream: Response;
  try {
    upstream = await fetcher(`${config.url}/functions/v1/${name}`, {
      method: 'POST',
      headers,
      body: await request.arrayBuffer(),
      signal: request.signal,
    });
  } catch {
    return Response.json({ error: 'upstream_unavailable' }, { status: 502 });
  }

  const upstreamType = upstream.headers.get('content-type') ?? 'application/json';
  const responseHeaders = new Headers({ 'content-type': upstreamType });
  if (upstreamType.startsWith('text/event-stream')) {
    responseHeaders.set('content-type', 'text/event-stream; charset=utf-8');
    responseHeaders.set('cache-control', 'no-cache, no-transform');
    responseHeaders.set('x-accel-buffering', 'no');
  }
  // Passing the body stream through keeps SSE incremental (A3).
  return new Response(upstream.body, { status: upstream.status, headers: responseHeaders });
}
