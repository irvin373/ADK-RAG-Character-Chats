// supabase/functions/delete-account/index.ts
//
// Deletes the caller's account (Google Play requirement). The caller is taken
// from the JWT, never from the body. Storage objects under chat-images/<uid>/
// are removed first; the auth user delete then cascades to all user rows.

import { createClient } from 'jsr:@supabase/supabase-js@2';
import { deleteAccount } from './deleteAccount.ts';

const BUCKET = 'chat-images';
const PAGE = 100;
const REMOVE_BATCH = 1000;

Deno.serve(async (req) => {
  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const url = Deno.env.get('SUPABASE_URL')!;
  const admin = createClient(url, Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!);
  const asUser = createClient(url, Deno.env.get('SUPABASE_ANON_KEY')!, {
    global: { headers: { Authorization: req.headers.get('Authorization') ?? '' } },
  });

  const { data: auth } = await asUser.auth.getUser();
  const user = auth?.user;
  if (!user) return Response.json({ error: 'not_authenticated' }, { status: 401 });

  const bucket = admin.storage.from(BUCKET);

  // list() is not recursive and is paginated: page through a folder.
  async function listAll(prefix: string) {
    const items: { name: string; id: string | null }[] = [];
    for (let offset = 0;; offset += PAGE) {
      const { data, error } = await bucket.list(prefix, { limit: PAGE, offset });
      if (error) throw error;
      items.push(...(data ?? []));
      if (!data || data.length < PAGE) return items;
    }
  }

  try {
    await deleteAccount({
      // Layout is <userId>/<sessionId>/<file>: walk session folders, then files.
      async listImagePaths(userId) {
        const paths: string[] = [];
        for (const entry of await listAll(userId)) {
          if (entry.id !== null) {
            paths.push(`${userId}/${entry.name}`); // stray file at user level
            continue;
          }
          for (const file of await listAll(`${userId}/${entry.name}`)) {
            if (file.id !== null) paths.push(`${userId}/${entry.name}/${file.name}`);
          }
        }
        return paths;
      },
      async removeImages(paths) {
        for (let i = 0; i < paths.length; i += REMOVE_BATCH) {
          const { error } = await bucket.remove(paths.slice(i, i + REMOVE_BATCH));
          if (error) throw error;
        }
      },
      async deleteUser(userId) {
        const { error } = await admin.auth.admin.deleteUser(userId);
        if (error) throw error;
      },
      log: (m) => console.error(m),
    }, user.id);
  } catch (e) {
    console.error('delete-account failed', e instanceof Error ? e.message : e);
    return Response.json({ error: 'delete_failed' }, { status: 500 });
  }

  return Response.json({ ok: true });
});
