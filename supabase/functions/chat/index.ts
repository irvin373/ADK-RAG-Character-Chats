// supabase/functions/chat/index.ts
//
// One chat turn: verify the caller, reserve the turn, retrieve grounded canon
// and the player's own memories, stream a reply, persist it, settle the turn.
//
// JWT verification is ON via config.toml. The caller's token identifies the
// user; everything the turn depends on - persona, scenario, limits - is read
// server-side. The client sends only a session id, a message, an idempotency
// key, and optionally an attachment path and a note quote.
//
// Streams Server-Sent Events (see sse.ts for the event names).

import { createClient, type SupabaseClient } from 'jsr:@supabase/supabase-js@2';
import {
  CHAT_MODEL,
  embedOne,
  generateStream,
  lastFinishReason,
  type InlineImage,
} from '../_shared/gemini.ts';
import {
  buildSystemPrompt,
  extractMood,
  parseSegments,
  type Evidence,
  type Memory,
} from '../_shared/chat-prompt.ts';
import { beginTurnErrorCode, validateTurnRequest } from './validate.ts';
import { sse } from './sse.ts';

const HISTORY_TURNS = 16;
const EVIDENCE_LIMIT = 8;
/** Kept small on purpose: these colour the voice, they do not answer. */
const VOICE_LIMIT = 5;
const MEMORY_LIMIT = 5;
const DEFAULT_MAX_INPUT_CHARS = 2000;

const SSE_HEADERS = {
  'Content-Type': 'text/event-stream',
  'Cache-Control': 'no-cache',
  Connection: 'keep-alive',
};

/** The assistant message already stored for a turn, if any. */
async function storedReply(
  admin: SupabaseClient,
  turnId: string,
): Promise<{ id: string; segments_json: unknown } | null> {
  const { data } = await admin
    .from('chat_messages')
    .select('id, segments_json')
    .eq('turn_id', turnId)
    .eq('role', 'assistant')
    .order('created_at', { ascending: true })
    .limit(1)
    .maybeSingle();
  return data ?? null;
}

Deno.serve(async (req) => {
  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const authHeader = req.headers.get('Authorization') ?? '';
  // Service role: server-side reads and writes, and the service-only RPCs
  // (fail_chat_turn, search_canon, search_user_memories, log_generation,
  // character_social_context).
  const admin = createClient(
    Deno.env.get('SUPABASE_URL')!,
    Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!,
  );
  // Carries the caller's token, so begin_chat_turn (auth.uid()) and the
  // session read (RLS) act as the user, not as the service.
  const asUser = createClient(
    Deno.env.get('SUPABASE_URL')!,
    Deno.env.get('SUPABASE_ANON_KEY')!,
    { global: { headers: { Authorization: authHeader } } },
  );

  const { data: auth } = await asUser.auth.getUser();
  const user = auth?.user;
  if (!user) return Response.json({ error: 'not_authenticated' }, { status: 401 });

  let rawBody: unknown;
  try {
    rawBody = await req.json();
  } catch {
    return Response.json({ error: 'bad_request' }, { status: 400 });
  }

  // The input limit is server-owned (V11); the client never sends it.
  const { data: cfg } = await admin.from('chat_config').select('max_input_chars').maybeSingle();
  const checked = validateTurnRequest(rawBody, {
    userId: user.id,
    maxInputChars: cfg?.max_input_chars ?? DEFAULT_MAX_INPUT_CHARS,
  });
  if (!checked.ok) {
    return Response.json({ error: checked.error }, { status: checked.status });
  }
  const body = checked.value;
  const isOpening = body.opening;
  const message = body.message;
  const noteQuote = body.note_quote;
  const attachment = body.attachment_path;

  // Session must belong to the caller; RLS enforces that on this read.
  const { data: session } = await asUser
    .from('chat_sessions')
    .select('id, character_id, scenario_id, version_id')
    .eq('id', body.session_id)
    .single();
  if (!session) return Response.json({ error: 'session_not_found' }, { status: 404 });

  // Reserve the turn. Idempotent on client_turn_id, so a retry after a
  // dropped stream returns the same turn and is not counted again.
  const { data: turnRows, error: turnErr } = await asUser.rpc('begin_chat_turn', {
    p_session_id: body.session_id,
    p_client_turn_id: body.client_turn_id,
  });
  if (turnErr) {
    const { status, error } = beginTurnErrorCode(turnErr.message ?? '');
    return Response.json({ error }, { status });
  }
  const turn = Array.isArray(turnRows) ? turnRows[0] : turnRows;
  const turnId: string | undefined = turn?.turn_id;
  if (!turnId) return Response.json({ error: 'turn_failed' }, { status: 429 });

  // Service role only (R9). One-way pending -> failed; a no-op otherwise.
  const fail = async (code: string) => {
    await admin.rpc('fail_chat_turn', { p_turn_id: turnId, p_error_code: code });
  };

  // A replay of a turn that already completed generates nothing: it returns
  // the stored reply, so a retry never produces a second assistant message.
  const { data: turnRow } = await admin
    .from('chat_turns')
    .select('status')
    .eq('id', turnId)
    .single();
  if (turnRow?.status === 'completed') {
    const reply = await storedReply(admin, turnId);
    const replay = sse('turn_started', { turn_id: turnId }) +
      (reply
        ? sse('turn_completed', { message_id: reply.id, segments: reply.segments_json ?? [] })
        : sse('turn_error', { error: 'generation_failed', detail: 'reply_missing' }));
    return new Response(replay, { headers: SSE_HEADERS });
  }

  try {
    // ---------------------------------------------------------- context
    const [{ data: character }, { data: profile }, { data: scenario }] = await Promise.all([
      admin.from('characters').select('id, story_id, display_name, slug')
        .eq('id', session.character_id).single(),
      admin.from('character_profiles')
        .select('identity_json, persona_json, speech_style_json, motivations_json, boundaries_json')
        .eq('character_id', session.character_id).eq('version_id', session.version_id).single(),
      session.scenario_id
        ? admin.from('chat_scenarios')
          .select('title, location, player_role, is_canon_event, story_time_order')
          .eq('id', session.scenario_id).single()
        : Promise.resolve({ data: null }),
    ]);
    if (!character || !profile) {
      await fail('character_unavailable');
      return Response.json({ error: 'character_unavailable' }, { status: 404 });
    }

    // Their live note and the incident behind it, as they understand it.
    const { data: socialRows } = await admin.rpc('character_social_context', {
      p_character_id: session.character_id,
    });
    const social = Array.isArray(socialRows) ? socialRows[0] : socialRows;

    // An opening, or an image without a caption, has no player message to
    // retrieve against; the scene grounds both. embedContent rejects empty
    // content, so never embed an empty string.
    const sceneQuery = [scenario?.title, scenario?.location, character.display_name]
      .filter(Boolean)
      .join(' ');
    // A reply to a note retrieves against the note as well.
    const retrievalQuery = isOpening || !message
      ? sceneQuery
      : noteQuote
      ? `${noteQuote} ${message}`
      : message;
    const queryEmbedding = retrievalQuery
      ? await embedOne(retrievalQuery, 'RETRIEVAL_QUERY')
      : null;
    // JSON.stringify(null) is "null", which Postgres would reject as a vector.
    const embeddingLiteral = queryEmbedding ? JSON.stringify(queryEmbedding) : null;

    const [{ data: evidence }, { data: voice }, { data: memories }, { data: history }] =
      await Promise.all([
        // Facts and scene summaries ground the answer; dialogue is fetched
        // separately and sparingly, so quotes do not drown the facts.
        admin.rpc('search_canon', {
          p_query: retrievalQuery,
          p_version_id: session.version_id,
          p_character_id: session.character_id,
          p_story_time: scenario?.story_time_order ?? null,
          p_embedding: embeddingLiteral,
          p_limit: EVIDENCE_LIMIT,
          p_record_types: ['event_summary', 'fact', 'lore', 'perspective'],
        }),
        admin.rpc('search_canon', {
          p_query: retrievalQuery,
          p_version_id: session.version_id,
          p_character_id: session.character_id,
          p_story_time: scenario?.story_time_order ?? null,
          p_embedding: embeddingLiteral,
          p_limit: VOICE_LIMIT,
          p_record_types: ['dialogue'],
        }),
        admin.rpc('search_user_memories', {
          p_user_id: user.id,
          p_character_id: session.character_id,
          p_embedding: embeddingLiteral,
          p_limit: MEMORY_LIMIT,
        }),
        // This turn's own user message (stored by an earlier attempt) is
        // excluded: the prompt below carries it, so it must not appear twice.
        admin.from('chat_messages')
          .select('role, raw_text')
          .eq('session_id', session.id)
          .or(`turn_id.is.null,turn_id.neq.${turnId}`)
          .order('created_at', { ascending: false })
          .limit(HISTORY_TURNS),
      ]);

    const system = buildSystemPrompt({
      persona: {
        display_name: character.display_name,
        identity: profile.identity_json,
        persona: profile.persona_json,
        speech_style: profile.speech_style_json,
        motivations: profile.motivations_json,
        boundaries: profile.boundaries_json,
      },
      evidence: (evidence ?? []) as Evidence[],
      voice: (voice ?? []) as Evidence[],
      memories: (memories ?? []) as Memory[],
      scenario: scenario
        ? {
          title: scenario.title,
          location: scenario.location,
          player_role: scenario.player_role,
          is_canon_event: scenario.is_canon_event,
        }
        : null,
      social: social
        ? {
          note: social.note_body ?? null,
          eventSummary: social.what_i_know ?? social.event_summary ?? null,
          hiding: social.what_i_am_hiding ?? null,
          stance: social.my_stance ?? null,
        }
        : null,
    });

    // Oldest first for the model; the query above read newest first.
    const priorTurns = (history ?? [])
      .slice()
      .reverse()
      .map((m: { role: string; raw_text: string }) => ({
        role: m.role === 'assistant' ? ('model' as const) : ('user' as const),
        text: m.raw_text,
      }));

    // The user's message is persisted before the reply streams, so an
    // interrupted turn still leaves the conversation coherent on reopen.
    // An opening has no user message. A retried or concurrent attempt for
    // the same turn may already have stored it; the unique (turn_id, role)
    // index makes this a no-op then, so it is never stored twice.
    if (!isOpening) {
      const { error: userMsgErr } = await admin.from('chat_messages').upsert({
        session_id: session.id,
        turn_id: turnId,
        user_id: user.id,
        role: 'user',
        raw_text: message,
        segments_json: message ? [{ type: 'dialogue', text: message }] : [],
        attachment_path: attachment,
        attachment_width: body.attachment_width,
        attachment_height: body.attachment_height,
        note_quote: noteQuote || null,
      }, { onConflict: 'turn_id,role', ignoreDuplicates: true });
      if (userMsgErr) throw new Error(`user_message: ${userMsgErr.message}`);
    }

    // The image is fetched as the service role: the bucket is private.
    let image: InlineImage | undefined;
    if (attachment) {
      const { data: blob } = await admin.storage.from('chat-images').download(attachment);
      if (blob) {
        const buf = new Uint8Array(await blob.arrayBuffer());
        let binary = '';
        // Chunked: spreading a multi-MB array into String.fromCharCode blows
        // the argument limit and throws RangeError.
        for (let i = 0; i < buf.length; i += 8192) {
          binary += String.fromCharCode(...buf.subarray(i, i + 8192));
        }
        image = { mimeType: blob.type || 'image/jpeg', data: btoa(binary) };
      }
    }

    const prompt = isOpening
      ? 'Message them first. You have just noticed them; say something. ' +
        'One short line of *action*, then one or two spoken lines - typed the way you type, exactly as described above. ' +
        'This is a message, not a scene opening: do not set a stage, do not write a paragraph of prose, ' +
        'do not greet them as a stranger would, and do not ask what they want.'
      : image
      ? `They have just shown you this picture${message ? `, saying: "${message}"` : ''}. ` +
        'React to it as yourself - what you notice, what it makes you think or feel. ' +
        'Do not describe or list what is in it, and do not mention photographs, ' +
        'screens or phones; in your world they have simply shown you this.'
      : noteQuote
      ? `They are replying to the note you posted, which said: "${noteQuote}".\n` +
        `What they said: "${message}"\n\n` +
        'Answer as someone whose note just got a reply. You know exactly what you meant by it - ' +
        'say more about what happened, complain about it again, get embarrassed, deny it, or ask ' +
        'what they would have done. Never ask what they are talking about, and never act as though ' +
        'the note were news to you.'
      : message;

    // ----------------------------------------------------------- stream
    const stream = new ReadableStream({
      async start(controller) {
        const enc = new TextEncoder();
        const send = (e: string, d: unknown) => controller.enqueue(enc.encode(sse(e, d)));
        let full = '';

        send('turn_started', { turn_id: turnId });

        try {
          const startedAt = Date.now();
          for await (
            const delta of generateStream({
              system,
              history: priorTurns,
              message: prompt,
              image,
            })
          ) {
            full += delta;
            send('segment_delta', { text: delta });
          }

          // Awaited, not fired and forgotten: an edge isolate can be torn
          // down the moment the response finishes. log_generation swallows
          // its own errors so it can never fail the turn.
          await admin.rpc('log_generation', {
            p_kind: isOpening ? 'opening' : 'chat',
            p_character_id: session.character_id,
            p_session_id: session.id,
            p_turn_id: turnId,
            p_system_prompt: system,
            p_input: prompt,
            p_output: full,
            p_model: CHAT_MODEL,
            p_finish_reason: lastFinishReason.value || null,
            p_latency_ms: Date.now() - startedAt,
            p_user_id: user.id,
          });

          if (!full.trim()) throw new Error('empty_completion');

          // The mood tag is the model's, so only an allowlisted mood (via
          // extractMood) is persisted or emitted; anything else leaves the
          // previous mood standing.
          const { text: cleaned, mood } = extractMood(full);
          const segments = parseSegments(cleaned);

          // Sends the reply another attempt for this turn already stored.
          const sendStored = async (detail: string) => {
            const existing = await storedReply(admin, turnId);
            if (existing) {
              send('turn_completed', {
                message_id: existing.id,
                segments: existing.segments_json ?? [],
              });
            } else {
              send('turn_error', { error: 'generation_failed', detail });
            }
          };

          const { data: saved, error: saveErr } = await admin
            .from('chat_messages')
            .insert({
              session_id: session.id,
              turn_id: turnId,
              user_id: user.id,
              role: 'assistant',
              raw_text: cleaned,
              segments_json: segments,
            })
            .select('id')
            .single();
          // 23505 on (turn_id, role): a concurrent attempt stored its reply
          // first. That attempt settles the turn; this one only reports it.
          if (saveErr?.code === '23505') {
            await sendStored('reply_conflict');
            return;
          }
          if (saveErr || !saved) throw new Error(`assistant_message: ${saveErr?.message ?? 'no row'}`);

          // Withdraws this attempt's reply. A failed delete is surfaced, never
          // silently left as a second reply candidate.
          const withdraw = async () => {
            const { error: delErr } = await admin.from('chat_messages').delete().eq('id', saved.id);
            if (delErr) console.error(`chat: withdraw reply ${saved.id} failed: ${delErr.message}`);
            return delErr;
          };

          // Only a still-pending turn completes (defence in depth behind the
          // unique index). If the update itself errors, the reply is
          // withdrawn and the catch marks the turn failed, so a turn never
          // stays pending after its generation ended (V1).
          const { data: settled, error: settleErr } = await admin
            .from('chat_turns')
            .update({
              status: 'completed',
              settled_at: new Date().toISOString(),
              // Kept even on success: the only record of an early stop.
              error_code: lastFinishReason.value || null,
            })
            .eq('id', turnId)
            .eq('status', 'pending')
            .select('id');
          if (settleErr) {
            await withdraw();
            throw new Error(`complete_turn: ${settleErr.message}`);
          }
          if (!settled || settled.length === 0) {
            const delErr = await withdraw();
            if (delErr) {
              send('turn_error', { error: 'generation_failed', detail: 'withdraw_failed' });
            } else {
              await sendStored('turn_not_pending');
            }
            return;
          }

          if (mood) {
            await admin.from('chat_sessions').update({ mood }).eq('id', session.id);
            send('mood', { mood });
          }
          await admin
            .from('chat_sessions')
            .update({ updated_at: new Date().toISOString() })
            .eq('id', session.id);

          send('turn_completed', { message_id: saved.id, segments });
        } catch (e) {
          // The provider's own message is kept on the turn: this row is the
          // only record of why it failed.
          const why = e instanceof Error ? e.message : String(e);
          await fail(why.slice(0, 400));
          send('turn_error', {
            error: 'generation_failed',
            detail: e instanceof Error ? e.message.slice(0, 200) : 'unknown',
          });
        } finally {
          controller.close();
        }
      },
    });

    return new Response(stream, { headers: SSE_HEADERS });
  } catch (e) {
    await fail(`server: ${e instanceof Error ? e.message : String(e)}`.slice(0, 400));
    return Response.json(
      { error: 'server_error', detail: e instanceof Error ? e.message.slice(0, 200) : 'unknown' },
      { status: 500 },
    );
  }
});
