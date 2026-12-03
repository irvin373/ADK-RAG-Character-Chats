// supabase/functions/delete-account/index.ts
//
// Deletes the caller's account (Google Play requirement). The caller is taken
// from the JWT, never from the body. Storage objects under chat-images/<uid>/
// are removed first; the auth user delete then cascades to all user rows.

import { createClient } from 'jsr:@supabase/supabase-js@2';
import { deleteAccount } from './deleteAccount.ts';
import { collectImagePaths, PAGE_SIZE, removeInBatches } from './storage.ts';

const BUCKET = 'chat-images';

Deno.serve(async (req) => {
  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const url = Deno.env.get('SUPABASE_URL')!;
  const admin = createClient(url, Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!);
  const asUser = createClient(url, Deno.env.get('SUPABASE_ANON_KEY')!, {
    global: { headers: { Authorization: req.headers.get('Authorization') ?? '' } },
  });

  const { data: auth, error: authError } = await asUser.auth.getUser();
  const user = auth?.user;
  if (authError && authError.status !== undefined && authError.status >= 500) {
    return Response.json({ error: 'auth_unavailable' }, { status: 500 });
  }
  if (!user) return Response.json({ error: 'not_authenticated' }, { status: 401 });

  const bucket = admin.storage.from(BUCKET);

  try {
    await deleteAccount({
      listImagePaths: (userId) =>
        collectImagePaths(async (prefix, offset) => {
          const { data, error } = await bucket.list(prefix, { limit: PAGE_SIZE, offset });
          if (error) throw error;
          return data ?? [];
        }, userId, (m) => console.error(m)),
      removeImages: (paths) =>
        removeInBatches(async (batch) => {
          const { error } = await bucket.remove(batch);
          if (error) throw error;
        }, paths),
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
