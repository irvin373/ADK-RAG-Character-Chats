// Pure core of the embed-canon job: no network, no Deno APIs, fully injectable.
import { EMBEDDING_DIMENSION } from '../_shared/gemini.ts';

export interface EmbedDeps {
  fetchPending(limit: number): Promise<{ id: string; content: string }[]>;
  embed(texts: string[]): Promise<number[][]>;
  save(id: string, vector: number[]): Promise<void>;
  countRemaining(): Promise<number>;
}

export interface EmbedResult {
  embedded: number;
  remaining: number;
  failures: string[];
}

const msg = (e: unknown) => (e instanceof Error ? e.message : String(e));

export async function embedPending(
  deps: EmbedDeps,
  opts: { maxRows: number; batchSize: number },
): Promise<EmbedResult> {
  const rows = await deps.fetchPending(opts.maxRows);
  let embedded = 0;
  const failures: string[] = [];

  for (let i = 0; i < rows.length; i += opts.batchSize) {
    const batch = rows.slice(i, i + opts.batchSize);
    let vectors: number[][];
    try {
      vectors = await deps.embed(batch.map((r) => r.content));
    } catch (e) {
      // Leave the batch unembedded rather than storing a wrong vector: those
      // rows stay keyword-searchable and the next run retries them.
      failures.push(msg(e));
      continue;
    }

    for (let j = 0; j < batch.length; j++) {
      const v = vectors[j];
      if (!Array.isArray(v) || v.length !== EMBEDDING_DIMENSION) {
        failures.push(
          `${batch[j].id}: bad vector length ${Array.isArray(v) ? v.length : 'missing'}, expected ${EMBEDDING_DIMENSION}`,
        );
        continue;
      }
      try {
        await deps.save(batch[j].id, v);
        embedded++;
      } catch (e) {
        failures.push(`${batch[j].id}: ${msg(e)}`);
      }
    }
  }

  return { embedded, remaining: await deps.countRemaining(), failures };
}
