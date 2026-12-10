import { describe, expect, it } from 'vitest';
import type { ChatSseEvent } from '@/lib/sse-parser';
import type { ThreadApi, TurnRequest } from '@/data/thread-store';
import { createThreadStore } from '@/data/thread-store';

const reply: ChatSseEvent = {
  type: 'turn_completed',
  messageId: 'a1',
  segments: [{ type: 'dialogue', text: 'Good day.' }],
};

function fakeApi(turns: (ChatSseEvent[] | Error)[], rows: any[] = []) {
  const requests: TurnRequest[] = [];
  let loads = 0;
  const api: ThreadApi = {
    async loadThread() {
      loads++;
      return { session: { id: 's1', mood: 'curious' } as any, rows };
    },
    async *streamTurn(request) {
      requests.push(request);
      const next = turns.shift()!;
      if (next instanceof Error) throw next;
      yield* next;
    },
  };
  let n = 0;
  const store = createThreadStore('s1', api, () => `id-${++n}`);
  return { store, requests, loads: () => loads };
}

describe('thread store', () => {
  it('sends, applies the mood and confirms the turn', async () => {
    const { store, requests } = fakeApi([
      [{ type: 'turn_started', turnId: 't1' }, { type: 'mood', mood: 'warm' }, reply],
    ]);
    await store.load();
    await store.send({ message: ' hi ' });

    const state = store.getState();
    expect(requests[0]).toMatchObject({ session_id: 's1', message: 'hi', client_turn_id: 'id-1', opening: false });
    expect(state.messages.map((m) => [m.rawText, m.isPending])).toEqual([
      ['hi', false],
      ['Good day.', false],
    ]);
    expect(state.mood).toBe('warm');
    expect(state.isStreaming).toBe(false);
  });

  it('keeps the same client_turn_id on retry (V1)', async () => {
    const { store, requests } = fakeApi([[{ type: 'turn_error', error: 'generation_failed' }], [reply]]);
    await store.load();
    await store.send({ message: 'hi' });
    expect(store.getState().failedTurn?.error).toBe('generation_failed');

    await store.retry();
    expect(requests.map((r) => r.client_turn_id)).toEqual(['id-1', 'id-1']);
    expect(store.getState().messages).toHaveLength(2);
    expect(store.getState().failedTurn).toBeNull();
  });

  it('records a failure when the request throws or the stream just ends', async () => {
    const { store } = fakeApi([new Error('daily_chat_limit_reached'), []]);
    await store.load();
    await store.send({ message: 'a' });
    expect(store.getState().failedTurn?.error).toBe('daily_chat_limit_reached');
    await store.retry();
    expect(store.getState().failedTurn?.error).toBe('stream_interrupted');
  });

  it('does not auto-send before the thread has loaded (V3), nor an empty message', async () => {
    const { store, requests } = fakeApi([[reply]]);
    await store.send({ message: '', opening: true });
    await store.send({ message: 'x', noteQuote: 'note' });
    await store.load();
    await store.send({ message: '   ' });
    expect(requests).toHaveLength(0);
  });

  it('does not refetch while streaming (V4)', async () => {
    let release!: () => void;
    let loads = 0;
    const store = createThreadStore('s1', {
      async loadThread() {
        loads++;
        return { session: null, rows: [] };
      },
      async *streamTurn() {
        await new Promise<void>((resolve) => (release = resolve));
        yield reply;
      },
    });
    await store.load();
    const sending = store.send({ message: 'hi' });
    await store.load();
    expect(loads).toBe(1);
    release();
    await sending;
  });

  it('keeps the local key when the server row arrives (V2)', async () => {
    const rows: any[] = [];
    const { store } = fakeApi([[{ type: 'turn_started', turnId: 't1' }, reply]], rows);
    await store.load();
    await store.send({ message: 'hi' });
    const createdAt = new Date().toISOString();
    rows.push(
      { id: 'u1', turn_id: 't1', role: 'user', raw_text: 'hi', segments_json: [], created_at: createdAt },
      { id: 'a1', turn_id: 't1', role: 'assistant', raw_text: 'Good day.', segments_json: [], created_at: createdAt },
    );
    await store.load();
    expect(store.getState().messages.map((m) => [m.key, m.serverId])).toEqual([
      ['local-id-1', 'u1'],
      ['a1', 'a1'],
    ]);
  });
});
