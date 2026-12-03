import { assertEquals, assertRejects } from 'jsr:@std/assert@1';
import { collectImagePaths, removeInBatches, type StorageEntry } from './storage.ts';

const file = (n: string): StorageEntry => ({ name: n, id: 'x' });
const folder = (n: string): StorageEntry => ({ name: n, id: null });

Deno.test('pages past a full page of 100 until a short page', async () => {
  const offsets: number[] = [];
  const all = Array.from({ length: 130 }, (_, i) => file(`f${i}`));
  const paths = await collectImagePaths((p, o) => {
    if (p === 'u') { offsets.push(o); return Promise.resolve(all.slice(o, o + 100)); }
    return Promise.resolve([]);
  }, 'u', () => {});
  assertEquals(paths.length, 130);
  assertEquals(offsets, [0, 100]);
});

Deno.test('exactly 100 entries triggers a second (empty) page', async () => {
  const offsets: number[] = [];
  const all = Array.from({ length: 100 }, (_, i) => file(`f${i}`));
  const paths = await collectImagePaths((_p, o) => {
    offsets.push(o);
    return Promise.resolve(o === 0 ? all : []);
  }, 'u', () => {});
  assertEquals(paths.length, 100);
  assertEquals(offsets, [0, 100]);
});

Deno.test('id null entries are folders; a failing folder keeps the others', async () => {
  const logs: string[] = [];
  const paths = await collectImagePaths((p) => {
    if (p === 'u') return Promise.resolve([folder('s1'), folder('s2'), folder('s3')]);
    if (p === 'u/s2') return Promise.reject(new Error('boom'));
    return Promise.resolve([file(`${p}.jpg`)]);
  }, 'u', (m) => logs.push(m));
  assertEquals(paths, ['u/s1/u/s1.jpg', 'u/s3/u/s3.jpg']);
  assertEquals(logs.length, 1);
});

Deno.test('top-level listing failure returns empty and logs', async () => {
  const logs: string[] = [];
  const paths = await collectImagePaths(() => Promise.reject(new Error('x')), 'u', (m) => logs.push(m));
  assertEquals(paths, []);
  assertEquals(logs.length, 1);
});

Deno.test('removeInBatches attempts every batch and throws the first error', async () => {
  const seen: string[][] = [];
  await assertRejects(
    () => removeInBatches((b) => {
      seen.push(b);
      return seen.length === 1 ? Promise.reject(new Error('first')) : Promise.resolve();
    }, ['a', 'b', 'c'], 2),
    Error,
    'first',
  );
  assertEquals(seen, [['a', 'b'], ['c']]);
});
