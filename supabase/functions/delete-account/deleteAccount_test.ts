import { assertEquals, assertRejects } from 'jsr:@std/assert@1';
import { deleteAccount } from './deleteAccount.ts';

function fakes(opts: { paths?: string[]; listFails?: boolean; removeFails?: boolean; deleteFails?: boolean } = {}) {
  const calls: string[] = [];
  const logs: string[] = [];
  return {
    calls,
    logs,
    deps: {
      listImagePaths: (u: string) => {
        calls.push(`list:${u}`);
        if (opts.listFails) return Promise.reject(new Error('list boom'));
        return Promise.resolve(opts.paths ?? []);
      },
      removeImages: (p: string[]) => {
        calls.push(`remove:${p.join(',')}`);
        if (opts.removeFails) return Promise.reject(new Error('remove boom'));
        return Promise.resolve();
      },
      deleteUser: (u: string) => {
        calls.push(`delete:${u}`);
        if (opts.deleteFails) return Promise.reject(new Error('delete boom'));
        return Promise.resolve();
      },
      log: (m: string) => { logs.push(m); },
    },
  };
}

Deno.test('removes images before deleting the user', async () => {
  const f = fakes({ paths: ['u/s/a.jpg', 'u/s/b.jpg'] });
  await deleteAccount(f.deps, 'u');
  assertEquals(f.calls, ['list:u', 'remove:u/s/a.jpg,u/s/b.jpg', 'delete:u']);
});

Deno.test('does not call removeImages when there are no images', async () => {
  const f = fakes();
  await deleteAccount(f.deps, 'u');
  assertEquals(f.calls, ['list:u', 'delete:u']);
});

Deno.test('still deletes the user when listing fails, and logs', async () => {
  const f = fakes({ listFails: true });
  await deleteAccount(f.deps, 'u');
  assertEquals(f.calls, ['list:u', 'delete:u']);
  assertEquals(f.logs.length, 1);
});

Deno.test('still deletes the user when removing fails, and logs', async () => {
  const f = fakes({ paths: ['u/s/a.jpg'], removeFails: true });
  await deleteAccount(f.deps, 'u');
  assertEquals(f.calls, ['list:u', 'remove:u/s/a.jpg', 'delete:u']);
  assertEquals(f.logs.length, 1);
});

Deno.test('propagates deleteUser failure', async () => {
  const f = fakes({ deleteFails: true });
  await assertRejects(() => deleteAccount(f.deps, 'u'), Error, 'delete boom');
});
