// Tiny local HTTP server: one page and one JSON endpoint. Keys stay on this side.
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import type { IncomingMessage, ServerResponse } from 'node:http';

export const MODES = ['callback', 'tool', 'off'] as const;
export type Mode = (typeof MODES)[number];

export interface TurnInput {
  message: string;
  mode: Mode;
  sessionId?: string;
}

export interface TurnResult {
  sessionId: string;
  reply: string;
  logs: string[];
}

const MAX_BODY = 10_000;

function send(res: ServerResponse, status: number, body: unknown) {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(body));
}

async function readJson(req: IncomingMessage): Promise<any> {
  let raw = '';
  for await (const chunk of req) {
    raw += chunk;
    if (raw.length > MAX_BODY) return undefined;
  }
  try {
    return JSON.parse(raw);
  } catch {
    return undefined;
  }
}

export function createWebServer(chat: (input: TurnInput) => Promise<TurnResult>) {
  return createServer(async (req, res) => {
    // Only answer to local names, so a rebound DNS name cannot reach this server.
    const host = (req.headers.host ?? '').replace(/:\d+$/, '');
    if (host !== '127.0.0.1' && host !== 'localhost') return send(res, 403, { error: 'forbidden' });

    if (req.method === 'GET' && req.url === '/') {
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      return res.end(readFileSync(new URL('./index.html', import.meta.url)));
    }
    if (req.method !== 'POST' || req.url !== '/api/chat') return send(res, 404, { error: 'not found' });
    if (!req.headers['content-type']?.startsWith('application/json')) {
      return send(res, 415, { error: 'expected application/json' });
    }

    const body = await readJson(req);
    const message = typeof body?.message === 'string' ? body.message.trim() : '';
    if (!message || !MODES.includes(body.mode)) return send(res, 400, { error: 'bad request' });
    const sessionId = typeof body.sessionId === 'string' ? body.sessionId : undefined;

    try {
      send(res, 200, await chat({ message, mode: body.mode, sessionId }));
    } catch (error) {
      send(res, 500, { error: error instanceof Error ? error.message : String(error) });
    }
  });
}
