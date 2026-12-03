import { assertEquals } from 'jsr:@std/assert@1';
import { EMBEDDING_DIMENSION } from '../_shared/gemini.ts';
import { requireServiceRole } from '../_shared/require-service-role.ts';
import { embedPending } from './embed.ts';

const vec = (n = EMBEDDING_DIMENSION) => new Array<number>(n).fill(0.1);
const rows = (n: number) => Array.from({ length: n }, (_, i) => ({ id: `r${i}`, content: `c${i}` }));

function makeDeps(over: Partial<Parameters<typeof embedPending>[0]> = {}) {
  const calls = { fetchLimit: -1, embedSizes: [] as number[], saved: [] as string[] };
  const deps = {
    fetchPending: (limit: number) => {
      calls.fetchLimit = limit;
      return Promise.resolve(rows(5));
    },
    embed: (texts: string[]) => {
      calls.embedSizes.push(texts.length);
      return Promise.resolve(texts.map(() => vec()));
    },
    save: (id: string) => {
      calls.saved.push(id);
      return Promise.resolve();
    },
    countRemaining: () => Promise.resolve(0),
    ...over,
  };
  return { deps, calls };
}

Deno.test('embeds all rows in batches and passes maxRows to fetchPending', async () => {
  const { deps, calls } = makeDeps();
  const r = await embedPending(deps, { maxRows: 500, batchSize: 2 });
  assertEquals(calls.fetchLimit, 500);
  assertEquals(calls.embedSizes, [2, 2, 1]);
  assertEquals(r, { embedded: 5, remaining: 0, failures: [] });
});

Deno.test('a throwing batch is recorded and later batches still run', async () => {
  let n = 0;
  const { deps, calls } = makeDeps({
    embed: (texts) => {
      n++;
      if (n === 2) return Promise.reject(new Error('boom'));
      calls.embedSizes.push(texts.length);
      return Promise.resolve(texts.map(() => vec()));
    },
  });
  const r = await embedPending(deps, { maxRows: 10, batchSize: 2 });
  assertEquals(r.embedded, 3);
  assertEquals(r.failures, ['boom']);
  assertEquals(calls.saved, ['r0', 'r1', 'r4']);
});

Deno.test('a save failure is recorded and not counted', async () => {
  const { deps } = makeDeps({
    save: (id) => (id === 'r1' ? Promise.reject(new Error('db down')) : Promise.resolve()),
  });
  const r = await embedPending(deps, { maxRows: 10, batchSize: 8 });
  assertEquals(r.embedded, 4);
  assertEquals(r.failures, ['r1: db down']);
});

Deno.test('a wrong-dimension vector never reaches save', async () => {
  const { deps, calls } = makeDeps({
    embed: (texts) => Promise.resolve(texts.map((_, i) => (i === 0 ? vec(3) : vec()))),
  });
  const r = await embedPending(deps, { maxRows: 10, batchSize: 8 });
  assertEquals(r.embedded, 4);
  assertEquals(calls.saved, ['r1', 'r2', 'r3', 'r4']);
  assertEquals(r.failures.length, 1);
  assertEquals(r.failures[0].startsWith('r0:'), true);
});

Deno.test('a short embed result is recorded, not saved', async () => {
  const { deps, calls } = makeDeps({ embed: () => Promise.resolve([vec()]) });
  const r = await embedPending(deps, { maxRows: 10, batchSize: 2 });
  assertEquals(calls.saved, ['r0', 'r2', 'r4']);
  assertEquals(r.embedded, 3);
  assertEquals(r.failures.length, 2);
});

Deno.test('remaining comes from countRemaining; empty fetch embeds nothing', async () => {
  const { deps, calls } = makeDeps({
    fetchPending: () => Promise.resolve([]),
    countRemaining: () => Promise.resolve(7),
  });
  const r = await embedPending(deps, { maxRows: 10, batchSize: 2 });
  assertEquals(r, { embedded: 0, remaining: 7, failures: [] });
  assertEquals(calls.embedSizes, []);
});

Deno.test('requireServiceRole: refuses missing and anon tokens, accepts service_role claim', () => {
  const jwt = (role: string) => `h.${btoa(JSON.stringify({ role })).replace(/=+$/, '')}.s`;
  const req = (t?: string) => new Request('http://x', { headers: t ? { Authorization: `Bearer ${t}` } : {} });
  assertEquals(requireServiceRole(req())?.status, 403);
  assertEquals(requireServiceRole(req(jwt('anon')))?.status, 403);
  assertEquals(requireServiceRole(req(jwt('service_role'))), null);
});
