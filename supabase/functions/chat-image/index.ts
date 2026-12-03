// supabase/functions/chat-image/index.ts
//
// Accepts one image for a chat, classifies it, and only then stores it.
//
// The client cannot write to the chat-images bucket (no insert policy), so
// this is the only upload path and nothing reaches storage without passing
// reviewImage() first. A refused image is never written: the only trace is a
// chat_image_reviews row with no path. The storage path is always built here
// as <caller user id>/<session id>/<generated name>; the client never sends one.

import { createClient } from 'jsr:@supabase/supabase-js@2';
import { reviewImage } from '../_shared/gemini.ts';
import { MIME_EXT, validateImageUpload } from './validate.ts';

Deno.serve(async (req) => {
  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const authHeader = req.headers.get('Authorization') ?? '';

  const admin = createClient(
    Deno.env.get('SUPABASE_URL')!,
    Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!,
  );
  const asUser = createClient(
    Deno.env.get('SUPABASE_URL')!,
    Deno.env.get('SUPABASE_ANON_KEY')!,
    { global: { headers: { Authorization: authHeader } } },
  );

  // verify_jwt only proves a project JWT is present, and the anon key is one.
  const { data: auth } = await asUser.auth.getUser();
  const user = auth?.user;
  if (!user) return Response.json({ error: 'not_authenticated' }, { status: 401 });

  let body: unknown;
  try {
    body = await req.json();
  } catch {
    return Response.json({ error: 'bad_request' }, { status: 400 });
  }

  const v = validateImageUpload(body);
  if (!v.ok) return Response.json({ error: v.error }, { status: v.status });
  const { sessionId, mime, data, width, height } = v.value;

  // The session must be the caller's own: read as the user so RLS decides it.
  // Done before any classification or storage.
  const { data: session } = await asUser
    .from('chat_sessions')
    .select('id')
    .eq('id', sessionId)
    .maybeSingle();
  if (!session) {
    return Response.json({ error: 'session_not_found' }, { status: 404 });
  }

  const review = await reviewImage({ mimeType: mime, data });

  const record = async (path: string | null) => {
    await admin.from('chat_image_reviews').insert({
      user_id: user.id,
      session_id: sessionId,
      verdict: review.verdict,
      reason: review.reason,
      attachment_path: path,
    });
  };

  // Fails closed: a classification error is a refusal. The reason is recorded
  // but never returned (moderation signal).
  if (review.verdict !== 'allowed') {
    await record(null);
    return Response.json(
      { error: review.verdict === 'error' ? 'review_unavailable' : 'image_refused' },
      { status: review.verdict === 'error' ? 503 : 422 },
    );
  }

  const path = `${user.id}/${sessionId}/${crypto.randomUUID()}.${MIME_EXT[mime]}`;
  const bytes = Uint8Array.from(atob(data), (c) => c.charCodeAt(0));

  const { error: upErr } = await admin.storage
    .from('chat-images')
    .upload(path, bytes, { contentType: mime, upsert: false });

  if (upErr) {
    await record(null);
    return Response.json({ error: 'upload_failed' }, { status: 500 });
  }

  await record(path);

  // The path, not a URL: the client mints its own signed URL under the
  // owner-only select policy.
  return Response.json({ path, width, height });
});
