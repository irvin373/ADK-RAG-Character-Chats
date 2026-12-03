// supabase/functions/embed-canon/index.ts
//
// Backfills embeddings for approved canon chunks. Service-role only (invoked
// from the runbook / SQL with the service_role key); the provider key never
// leaves Supabase. A row is picked up when it has no embedding, so re-running
// is cheap and safe. Changing the embedding model means re-embedding all rows:
// vectors from two models are not comparable.
//
//   POST            -> { embedded, remaining, model, failures }  (call until remaining = 0)
//   ?probe=<text>   -> { with_embedding, keyword_only, embed_error }: search_canon run
//                      twice (with the query embedding, and with a null embedding)

import { createClient } from 'jsr:@supabase/supabase-js@2';
import { EMBED_BATCH_SIZE, EMBEDDING_MODEL, embedBatch, embedOne } from '../_shared/gemini.ts';
import { requireServiceRole } from '../_shared/require-service-role.ts';
import { embedPending } from './embed.ts';

const MAX_ROWS_PER_RUN = 500;

Deno.serve(async (req) => {
  // First statement on purpose: verify_jwt only proves the caller holds a
  // project JWT, and the anon key in the app bundle is one.
  const denied = requireServiceRole(req);
  if (denied) return denied;

  const supabase = createClient(
    Deno.env.get('SUPABASE_URL')!,
    Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!,
  );

  // ?probe=<question> runs real retrievals, with and without an embedding.
  const probe = new URL(req.url).searchParams.get('probe');
  if (probe) {
    const { data: version, error: vErr } = await supabase
      .from('story_versions').select('id').eq('status', 'approved').limit(1).maybeSingle();
    if (vErr || !version) {
      return Response.json({ probe, error: vErr?.message ?? 'no approved story version' }, { status: 500 });
    }
    let embedding: number[] | null = null;
    let embedError: string | null = null;
    try {
      embedding = await embedOne(probe, 'RETRIEVAL_QUERY');
    } catch (e) {
      embedError = e instanceof Error ? e.message : String(e);
    }
    // Two retrievals: with the query embedding, and keyword-only (null
    // embedding). AC3 passes when both return hits.
    const search = (p_embedding: string | null) =>
      supabase.rpc('search_canon', {
        p_query: probe,
        p_version_id: version.id,
        p_embedding,
        p_limit: 5,
      });
    const withEmb = embedding ? await search(JSON.stringify(embedding)) : null;
    const keyword = await search(null);
    return Response.json({
      probe,
      embed_error: embedError,
      error: withEmb?.error?.message ?? keyword.error?.message ?? null,
      with_embedding: withEmb?.data ?? [],
      keyword_only: keyword.data ?? [],
    });
  }

  const pending = () =>
    supabase.from('rag_chunks').select('id, content').is('embedding', null).not('approved_at', 'is', null);

  try {
    const result = await embedPending({
      fetchPending: async (limit) => {
        const { data, error } = await pending().order('id').limit(limit);
        if (error) throw new Error(error.message);
        return (data ?? []) as { id: string; content: string }[];
      },
      embed: (texts) => embedBatch(texts),
      save: async (id, vector) => {
        const { error } = await supabase
          .from('rag_chunks')
          .update({ embedding: JSON.stringify(vector), embedding_model: EMBEDDING_MODEL })
          .eq('id', id);
        if (error) throw new Error(error.message);
      },
      countRemaining: async () => {
        const { count, error } = await supabase
          .from('rag_chunks')
          .select('id', { count: 'exact', head: true })
          .is('embedding', null)
          .not('approved_at', 'is', null);
        if (error) throw new Error(error.message);
        return count ?? 0;
      },
    }, { maxRows: MAX_ROWS_PER_RUN, batchSize: EMBED_BATCH_SIZE });

    return Response.json({
      embedded: result.embedded,
      remaining: result.remaining,
      model: EMBEDDING_MODEL,
      failures: result.failures.slice(0, 5),
    });
  } catch (e) {
    return Response.json({ error: e instanceof Error ? e.message : String(e) }, { status: 500 });
  }
});
