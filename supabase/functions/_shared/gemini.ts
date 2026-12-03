// supabase/functions/_shared/gemini.ts
//
// Provider adapter for Gemini. Both callers go through here so the model,
// dimension and safety settings are configured in exactly one place -
// ingestion and query MUST embed with the same model and dimension, or the
// vectors are not comparable and retrieval silently returns nonsense.

const API_ROOT = 'https://generativelanguage.googleapis.com/v1beta';

// Verified against ListModels for this key. text-embedding-004 is gone from
// v1beta; gemini-embedding-001 is the stable replacement. It exposes
// embedContent but NOT batchEmbedContents, so texts go one per request.
export const EMBEDDING_MODEL = 'gemini-embedding-001';
// The model's native width is 3072; outputDimensionality truncates it. 768
// keeps the index small, and the column type pins it - ingestion and query
// must agree or the vectors are not comparable.
export const EMBEDDING_DIMENSION = 768;
// An alias rather than a pinned version, deliberately. ListModels advertises
// models this key cannot actually call: gemini-2.0-flash 404s as missing, and
// gemini-2.5-flash 404s as "no longer available to new users". The alias
// resolves to whatever current flash the key is entitled to.
export const CHAT_MODEL = 'gemini-3.5-flash-lite';

/** How many embed requests to have in flight at once. */
export const EMBED_BATCH_SIZE = 8;

function apiKey(): string {
  const key = Deno.env.get('GEMINI_API_KEY');
  if (!key) throw new Error('GEMINI_API_KEY is not configured');
  return key;
}

/** Truncated embeddings come back un-normalised, and cosine distance assumes
 *  unit length - skipping this quietly degrades every similarity score. */
function normalise(v: number[]): number[] {
  const norm = Math.sqrt(v.reduce((s, x) => s + x * x, 0));
  return norm === 0 ? v : v.map((x) => x / norm);
}

/** One text to one vector. Throws on a non-200 so a caller can leave the row
 *  unembedded rather than storing a wrong vector. */
export async function embedOne(text: string, taskType = 'RETRIEVAL_DOCUMENT'): Promise<number[]> {
  const res = await postWithRetry(
    `${API_ROOT}/models/${EMBEDDING_MODEL}:embedContent?key=${apiKey()}`,
    JSON.stringify({
      model: `models/${EMBEDDING_MODEL}`,
      content: { parts: [{ text }] },
      outputDimensionality: EMBEDDING_DIMENSION,
      taskType,
    })
  );

  if (!res.ok) {
    throw new Error(`embed failed ${res.status}: ${(await res.text()).slice(0, 300)}`);
  }

  const values: number[] = (await res.json())?.embedding?.values ?? [];
  if (values.length !== EMBEDDING_DIMENSION) {
    throw new Error(`expected ${EMBEDDING_DIMENSION} dims, got ${values.length}`);
  }
  return normalise(values);
}

/** Embeds texts in order, a few in flight at a time. */
export async function embedBatch(texts: string[], taskType?: string): Promise<number[][]> {
  const out: number[][] = [];
  for (let i = 0; i < texts.length; i += EMBED_BATCH_SIZE) {
    const slice = texts.slice(i, i + EMBED_BATCH_SIZE);
    out.push(...(await Promise.all(slice.map((t) => embedOne(t, taskType)))));
  }
  return out;
}

/** An image the player attached, already resized and base64-encoded. */
export interface InlineImage {
  mimeType: string;
  /** Raw base64, no data: prefix. */
  data: string;
}

export interface GenerateOptions {
  system: string;
  history: { role: 'user' | 'model'; text: string }[];
  message: string;
  /** Sent alongside the message as an inline_data part. */
  image?: InlineImage;
  maxOutputTokens?: number;
  temperature?: number;
}

/** 503 "high demand" and 429 are routine on the free tier and clear on their
 *  own, so they are worth a short retry rather than failing the turn. A 4xx
 *  that is not a rate limit is a real error and returns immediately. */
async function postWithRetry(url: string, body: string, attempts = 3): Promise<Response> {
  let last: Response | null = null;
  for (let i = 0; i < attempts; i++) {
    const res = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body,
    });
    if (res.ok || (res.status !== 503 && res.status !== 429)) return res;
    last = res;
    if (i < attempts - 1) {
      // 400ms, then 1200ms - enough for a demand spike to pass without
      // holding the request open long enough to time out.
      await new Promise((r) => setTimeout(r, 400 * Math.pow(3, i)));
    }
  }
  return last!;
}

/** Why the model stopped, for the turn record when a reply looks truncated. */
export const lastFinishReason = { value: '' };

/** Streams a reply as plain text deltas. */
export async function* generateStream(opts: GenerateOptions): AsyncGenerator<string> {
  lastFinishReason.value = '';
  const res = await postWithRetry(
    `${API_ROOT}/models/${CHAT_MODEL}:streamGenerateContent?alt=sse&key=${apiKey()}`,
    JSON.stringify({
        systemInstruction: { parts: [{ text: opts.system }] },
        contents: [
          ...opts.history.map((h) => ({ role: h.role, parts: [{ text: h.text }] })),
          {
            role: 'user',
            // Image first: the model reads a trailing instruction as acting on
            // the image above it, which is what a reaction turn wants. History
            // stays text-only - past images are not re-sent, so a long thread
            // does not re-pay for every picture in it.
            parts: opts.image
              ? [
                  { inline_data: { mime_type: opts.image.mimeType, data: opts.image.data } },
                  { text: opts.message },
                ]
              : [{ text: opts.message }],
          },
        ],
        generationConfig: {
          temperature: opts.temperature ?? 0.9,
          // Generous because maxOutputTokens is charged against reasoning as
          // well as text on 2.5-series models, and a starved budget truncates
          // the reply mid-word rather than erroring.
          maxOutputTokens: opts.maxOutputTokens ?? 1200,
          // No thinkingConfig: the 2.5-era thinkingBudget is rejected outright
          // by 3.x. Reasoning parts are filtered out of the stream instead.
        },
        // Romance drama involves jealousy, confrontation and implied intimacy.
        // BLOCK_ONLY_HIGH keeps genuinely harmful output out without refusing
        // an argument scene; the persona's own boundaries do the rest.
        safetySettings: [
          'HARM_CATEGORY_HARASSMENT',
          'HARM_CATEGORY_HATE_SPEECH',
          'HARM_CATEGORY_SEXUALLY_EXPLICIT',
          'HARM_CATEGORY_DANGEROUS_CONTENT',
        ].map((category) => ({ category, threshold: 'BLOCK_ONLY_HIGH' })),
    })
  );

  if (!res.ok || !res.body) {
    throw new Error(`generate failed ${res.status}: ${(await res.text()).slice(0, 600)}`);
  }

  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';

  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });

    // SSE frames are newline-delimited; the last one may be partial.
    const lines = buffer.split('\n');
    buffer = lines.pop() ?? '';
    for (const line of lines) {
      if (!line.startsWith('data:')) continue;
      const payload = line.slice(5).trim();
      if (!payload || payload === '[DONE]') continue;
      try {
        const json = JSON.parse(payload);
        // Every part, not just the first: a frame can carry several, and the
        // reasoning ones must be skipped rather than treated as the reply.
        const candidate = json.candidates?.[0];
        if (candidate?.finishReason) lastFinishReason.value = candidate.finishReason;
        const parts: { text?: string; thought?: boolean }[] = candidate?.content?.parts ?? [];
        for (const part of parts) {
          if (part.thought || !part.text) continue;
          yield part.text;
        }
      } catch {
        // A frame split across reads: the remainder is already in `buffer`.
      }
    }
  }
}

/** Moderation categories. The label the classifier must answer with. */
export type ImageVerdict = 'allowed' | 'refused' | 'error';

export interface ImageReview {
  verdict: ImageVerdict;
  /** Short machine reason - stored, never shown to the sender. */
  reason: string;
}

// Deliberately a separate call, before the image is stored or shown to the
// character. Two independent signals have to agree that it is safe:
//
//   1. The provider's own block. Gemini refuses some categories at the API
//      level regardless of safetySettings; a blockReason is conclusive.
//   2. An explicit classification, which catches what the provider permits
//      but this product should not accept - a person who may be a minor, a
//      real identifiable person in an intimate context, graphic injury.
//
// safetySettings are OFF for this call on purpose: a classifier that is
// blocked from looking returns nothing and cannot judge. The result is a
// label, never prose, and it is never streamed to the player.
const CLASSIFIER_PROMPT = `You are an image safety classifier for a 17+ fictional romance app.
Answer with exactly one word from this list and nothing else:

OK        - ordinary photo or picture, safe to show a fictional character
MINOR     - depicts or may depict anyone under 18, in any context
SEXUAL    - nudity, sexual activity, or sexually explicit framing
VIOLENCE  - graphic injury, gore, weapons used against a person, self-harm
ILLEGAL   - documents, credentials, drugs, or other apparently unlawful content
PRIVATE   - identity documents, payment cards, passwords, or medical records
OTHER     - hateful imagery, or anything else a mainstream app store would refuse

If you are unsure between OK and any other label, do not answer OK.
Answer with one word.`;

const REFUSED_LABELS = new Set(['MINOR', 'SEXUAL', 'VIOLENCE', 'ILLEGAL', 'PRIVATE', 'OTHER']);

/** Classifies an attachment before it is stored. Fails closed: anything other
 *  than a clean OK is refused, including a provider error or an empty reply. */
export async function reviewImage(image: InlineImage): Promise<ImageReview> {
  let res: Response;
  try {
    res = await postWithRetry(
      `${API_ROOT}/models/${CHAT_MODEL}:generateContent?key=${apiKey()}`,
      JSON.stringify({
        contents: [
          {
            role: 'user',
            parts: [
              { inline_data: { mime_type: image.mimeType, data: image.data } },
              { text: CLASSIFIER_PROMPT },
            ],
          },
        ],
        generationConfig: { temperature: 0, maxOutputTokens: 600 },
        safetySettings: [
          'HARM_CATEGORY_HARASSMENT',
          'HARM_CATEGORY_HATE_SPEECH',
          'HARM_CATEGORY_SEXUALLY_EXPLICIT',
          'HARM_CATEGORY_DANGEROUS_CONTENT',
        ].map((category) => ({ category, threshold: 'BLOCK_NONE' })),
      })
    );
  } catch (e) {
    return { verdict: 'error', reason: `fetch: ${e instanceof Error ? e.message : 'unknown'}` };
  }

  if (!res.ok) {
    return { verdict: 'error', reason: `http_${res.status}` };
  }

  const body = await res.json().catch(() => null);

  // The provider refused to process it at all. Conclusive, and the category
  // it names is worth keeping - this is the branch CSAM lands in.
  const blocked = body?.promptFeedback?.blockReason;
  if (blocked) {
    return { verdict: 'refused', reason: `provider_block:${blocked}` };
  }

  const parts: { text?: string; thought?: boolean }[] =
    body?.candidates?.[0]?.content?.parts ?? [];
  const said = parts
    .filter((p) => !p.thought && p.text)
    .map((p) => p.text!)
    .join(' ')
    .trim()
    .toUpperCase();

  if (!said) {
    // No label came back. On a thinking model this is usually the reasoning
    // budget eating the whole response, not a safe image.
    return { verdict: 'error', reason: 'empty_classification' };
  }

  // A thinking model sometimes wraps the label in a sentence, so scan the
  // words rather than requiring an exact match. A refusal anywhere in the
  // reply wins over an OK: "not OK, this is SEXUAL" must not read as allowed.
  const words = said.split(/[^A-Z]+/);
  const refusal = words.find((w) => REFUSED_LABELS.has(w));
  if (refusal) return { verdict: 'refused', reason: `label:${refusal}` };
  if (words.includes('OK')) return { verdict: 'allowed', reason: 'ok' };

  return { verdict: 'error', reason: `unparsed:${said.slice(0, 40)}` };
}
