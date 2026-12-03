// supabase/functions/post-notes/index.ts
//
// Cron-driven character notes generator (V8, V9, AC5).
// Service-role only: verify_jwt alone is insufficient because the anon key is a
// valid JWT signed by this project.

import { createClient, type SupabaseClient } from 'jsr:@supabase/supabase-js@2';
import { CHAT_MODEL, generateStream, lastFinishReason } from '../_shared/gemini.ts';
import { requireServiceRole } from '../_shared/require-service-role.ts';
import { planPostNotesRun } from './pacing.ts';
import { type RecentNoteSample, validateNoteQuality, type ValidatedNote } from './quality.ts';
import {
  buildCreateEventPrompt,
  buildNotePrompt,
  parseGeneratedNotePayload,
  parseSocialEventPayload,
  type RecentWorldNote,
  type SocialEvent,
  type SocialEventParticipant,
  type WorldCharacter,
} from './world.ts';

const LOOKBACK_NOTES_LIMIT = 40;
const ONGOING_EVENTS_LIMIT = 10;

async function generateText(opts: {
  system: string;
  message: string;
  temperature?: number;
}): Promise<{ text: string; finishReason: string | null; latencyMs: number }> {
  const startedAt = Date.now();
  let text = '';
  for await (
    const delta of generateStream({
      system: opts.system,
      history: [],
      message: opts.message,
      temperature: opts.temperature ?? 0.9,
    })
  ) {
    text += delta;
  }
  return {
    text,
    finishReason: lastFinishReason.value || null,
    latencyMs: Date.now() - startedAt,
  };
}

async function logGen(
  admin: SupabaseClient,
  params: {
    kind: 'note' | 'note_event';
    characterId: string | null;
    systemPrompt?: string | null;
    input?: string | null;
    output?: string | null;
    finishReason?: string | null;
    latencyMs?: number | null;
    rejectedReason?: string | null;
  },
): Promise<void> {
  await admin.rpc('log_generation', {
    p_kind: params.kind,
    p_character_id: params.characterId,
    p_session_id: null,
    p_turn_id: null,
    p_system_prompt: params.systemPrompt ?? null,
    p_input: params.input ?? null,
    p_output: params.output ?? null,
    p_model: CHAT_MODEL,
    p_finish_reason: params.finishReason ?? null,
    p_latency_ms: params.latencyMs ?? null,
    p_rejected_reason: params.rejectedReason ?? null,
    p_user_id: null,
  });
}

Deno.serve(async (req) => {
  // First statement on purpose: verify_jwt only proves a project JWT is present.
  const denied = requireServiceRole(req);
  if (denied) return denied;

  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const admin = createClient(
    Deno.env.get('SUPABASE_URL')!,
    Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!,
  );

  // Load approved story versions, active characters, stories, and profiles.
  const [{ data: versions, error: vErr }, { data: chars, error: cErr }, { data: stories, error: sErr }] =
    await Promise.all([
      admin.from('story_versions').select('id, story_id').eq('status', 'approved'),
      admin.from('characters').select('id, story_id, slug, display_name, active').eq('active', true),
      admin.from('stories').select('id, title'),
    ]);

  if (vErr || cErr || sErr) {
    const msg = vErr?.message ?? cErr?.message ?? sErr?.message ?? 'load_failed';
    console.error('post-notes: failed loading cast metadata:', msg);
    return Response.json({ error: 'load_failed' }, { status: 500 });
  }

  const versionByStory = new Map<number, string>();
  for (const v of versions ?? []) {
    versionByStory.set(v.story_id, v.id);
  }
  const storyTitles = new Map<number, string>();
  for (const s of stories ?? []) {
    storyTitles.set(s.id, s.title);
  }

  const activeChars = chars ?? [];
  const versionIds = [...new Set(versionByStory.values())];
  const charIds = activeChars.map((c) => c.id);

  if (activeChars.length === 0 || versionIds.length === 0) {
    console.log('post-notes: no active characters or approved story versions; skipping');
    await logGen(admin, { kind: 'note', characterId: null, rejectedReason: 'empty_cast' });
    return Response.json({ ok: true, posted: 0 });
  }

  const { data: profiles, error: pErr } = await admin
    .from('character_profiles')
    .select(
      'character_id, version_id, identity_json, persona_json, speech_style_json, motivations_json, boundaries_json',
    )
    .in('character_id', charIds)
    .in('version_id', versionIds);

  if (pErr) {
    console.error('post-notes: failed loading profiles:', pErr.message);
    return Response.json({ error: 'load_failed' }, { status: 500 });
  }

  const profileMap = new Map<string, (typeof profiles)[number]>();
  for (const p of profiles ?? []) {
    profileMap.set(`${p.character_id}:${p.version_id}`, p);
  }

  const cast: WorldCharacter[] = [];
  for (const c of activeChars) {
    const versionId = versionByStory.get(c.story_id);
    if (!versionId) continue;
    const p = profileMap.get(`${c.id}:${versionId}`);
    if (!p) continue;
    cast.push({
      id: c.id,
      story_id: c.story_id,
      slug: c.slug,
      display_name: c.display_name,
      persona: {
        display_name: c.display_name,
        identity: (p.identity_json ?? {}) as Record<string, unknown>,
        persona: (p.persona_json ?? {}) as Record<string, unknown>,
        speech_style: (p.speech_style_json ?? {}) as Record<string, unknown>,
        motivations: (p.motivations_json ?? {}) as Record<string, unknown>,
        boundaries: (p.boundaries_json ?? {}) as Record<string, unknown>,
      },
    });
  }

  if (cast.length === 0) {
    console.log('post-notes: empty eligible cast after profile join; skipping');
    await logGen(admin, { kind: 'note', characterId: null, rejectedReason: 'empty_cast' });
    return Response.json({ ok: true, posted: 0 });
  }

  const castById = new Map(cast.map((c) => [c.id, c]));

  const [{ data: rawNotes }, { data: rawEvents }] = await Promise.all([
    admin
      .from('character_notes')
      .select('id, character_id, kind, body, song_title, artist, posted_at, event_id')
      .order('posted_at', { ascending: false })
      .limit(LOOKBACK_NOTES_LIMIT),
    admin
      .from('social_events')
      .select(
        'id, story_id, summary, status, tone, last_referenced_at, social_event_participants(character_id, role, knows, hiding, stance)',
      )
      .eq('status', 'ongoing')
      .order('last_referenced_at', { ascending: false })
      .limit(ONGOING_EVENTS_LIMIT),
  ]);

  const recentNotes: RecentWorldNote[] = (rawNotes ?? []).map((n) => ({
    id: n.id,
    character_id: n.character_id,
    character_name: castById.get(n.character_id)?.display_name,
    kind: n.kind === 'music' ? 'music' : 'text',
    body: n.body,
    song_title: n.song_title,
    artist: n.artist,
    posted_at: n.posted_at,
    event_id: n.event_id,
  }));

  const ongoingEvents: SocialEvent[] = (rawEvents ?? []).map((e) => ({
    id: e.id,
    story_id: e.story_id,
    summary: e.summary,
    status: e.status,
    tone: e.tone,
    last_referenced_at: e.last_referenced_at,
    participants: (e.social_event_participants ?? []) as SocialEventParticipant[],
  }));

  const now = new Date();
  const plan = planPostNotesRun({
    cast,
    recentNotes,
    ongoingEvents,
    options: { now },
  });

  if (!plan.shouldPost) {
    console.log(`post-notes: skipped (${plan.reason})`);
    return Response.json({ ok: true, posted: 0, skipped: plan.reason });
  }

  const character = plan.character;
  const storyId = character.story_id;
  const storyTitle = storyTitles.get(storyId) ?? `Story ${storyId}`;
  const validStoryCharIds = new Set(cast.filter((c) => c.story_id === storyId).map((c) => c.id));

  let activeEventId: string;
  let eventForPrompt: SocialEvent | {
    story_id: number;
    summary: string;
    status: 'ongoing' | 'resolved';
    tone: SocialEvent['tone'];
    participants: SocialEventParticipant[];
  };
  let participant: SocialEventParticipant | null = null;
  let replyToNote: RecentWorldNote | null = null;

  if (plan.mode === 'continue_event' && plan.event) {
    activeEventId = plan.event.id;
    eventForPrompt = plan.event;
    participant = plan.event.participants.find((p) => p.character_id === character.id) ?? null;
    replyToNote =
      recentNotes.find((n) => n.event_id === activeEventId && n.character_id !== character.id) ??
      null;
  } else {
    const evPrompt = buildCreateEventPrompt({
      storyId,
      storyTitle,
      leadCharacter: character,
      cast,
      recentEvents: ongoingEvents,
      recentNotes,
    });

    const evGen = await generateText({
      system: evPrompt.system,
      message: evPrompt.message,
      temperature: 0.9,
    });

    const parsedEv = parseSocialEventPayload(evGen.text, validStoryCharIds, storyId);
    await logGen(admin, {
      kind: 'note_event',
      characterId: character.id,
      systemPrompt: evPrompt.system,
      input: evPrompt.message,
      output: evGen.text,
      finishReason: evGen.finishReason,
      latencyMs: evGen.latencyMs,
      rejectedReason: parsedEv.ok ? null : parsedEv.error,
    });

    if (!parsedEv.ok) {
      console.error(`post-notes: event parse failed: ${parsedEv.error}`);
      return Response.json({ ok: true, posted: 0, skipped: 'event_parse_failed' });
    }

    const { data: insertedEv, error: evInsErr } = await admin
      .from('social_events')
      .insert({
        story_id: parsedEv.event.story_id,
        summary: parsedEv.event.summary,
        status: parsedEv.event.status,
        tone: parsedEv.event.tone,
        resolved_at: parsedEv.event.status === 'resolved' ? now.toISOString() : null,
        last_referenced_at: now.toISOString(),
      })
      .select('id')
      .single();

    if (evInsErr || !insertedEv) {
      console.error('post-notes: failed inserting social_event:', evInsErr?.message);
      return Response.json({ error: 'event_insert_failed' }, { status: 500 });
    }

    activeEventId = insertedEv.id;
    const partRows = parsedEv.event.participants.map((p) => ({
      event_id: activeEventId,
      character_id: p.character_id,
      role: p.role,
      knows: p.knows,
      hiding: p.hiding,
      stance: p.stance,
    }));

    const { error: partErr } = await admin.from('social_event_participants').insert(partRows);
    if (partErr) {
      console.error('post-notes: failed inserting participants:', partErr.message);
      return Response.json({ error: 'participants_insert_failed' }, { status: 500 });
    }

    eventForPrompt = parsedEv.event;
    participant =
      parsedEv.event.participants.find((p) => p.character_id === character.id) ?? null;
  }

  const recentSamples: RecentNoteSample[] = recentNotes.map((n) => ({
    kind: n.kind,
    body: n.body,
    song_title: n.song_title,
    artist: n.artist,
  }));

  let accepted: ValidatedNote | null = null;
  let resolvesEvent = false;
  let lastRejection: string | null = null;

  for (let attempt = 0; attempt < 2; attempt++) {
    const notePrompt = buildNotePrompt({
      character,
      storyId,
      event: eventForPrompt,
      participant,
      recentNotes,
      replyToNote,
      retryReason: lastRejection,
    });

    const gen = await generateText({
      system: notePrompt.system,
      message: notePrompt.message,
      temperature: attempt === 0 ? 0.9 : 0.7,
    });

    const parsed = parseGeneratedNotePayload(gen.text);
    if (!parsed.ok) {
      lastRejection = parsed.error;
      await logGen(admin, {
        kind: 'note',
        characterId: character.id,
        systemPrompt: notePrompt.system,
        input: notePrompt.message,
        output: gen.text,
        finishReason: gen.finishReason,
        latencyMs: gen.latencyMs,
        rejectedReason: lastRejection,
      });
      continue;
    }

    const quality = validateNoteQuality(parsed.note, recentSamples);
    if (!quality.ok) {
      lastRejection = quality.reasons.join(',');
      await logGen(admin, {
        kind: 'note',
        characterId: character.id,
        systemPrompt: notePrompt.system,
        input: notePrompt.message,
        output: gen.text,
        finishReason: gen.finishReason,
        latencyMs: gen.latencyMs,
        rejectedReason: lastRejection,
      });
      continue;
    }

    accepted = quality.note;
    resolvesEvent = parsed.resolvesEvent;
    await logGen(admin, {
      kind: 'note',
      characterId: character.id,
      systemPrompt: notePrompt.system,
      input: notePrompt.message,
      output: gen.text,
      finishReason: gen.finishReason,
      latencyMs: gen.latencyMs,
      rejectedReason: null,
    });
    break;
  }

  if (!accepted) {
    console.warn(`post-notes: note rejected after retry (${lastRejection})`);
    return Response.json({ ok: true, posted: 0, rejected: lastRejection });
  }

  const expiresAt = new Date(now.getTime() + 24 * 60 * 60 * 1000).toISOString();
  const insertRow: {
    character_id: string;
    kind: 'text' | 'music';
    body: string | null;
    song_title: string | null;
    artist: string | null;
    replies_to: string | null;
    event_id: string;
    posted_at: string;
    expires_at: string;
  } = accepted.kind === 'text'
    ? {
      character_id: character.id,
      kind: 'text',
      body: accepted.body,
      song_title: null,
      artist: null,
      replies_to: replyToNote?.id ?? null,
      event_id: activeEventId,
      posted_at: now.toISOString(),
      expires_at: expiresAt,
    }
    : {
      character_id: character.id,
      kind: 'music',
      body: null,
      song_title: accepted.song_title,
      artist: accepted.artist,
      replies_to: replyToNote?.id ?? null,
      event_id: activeEventId,
      posted_at: now.toISOString(),
      expires_at: expiresAt,
    };

  const { data: insertedNote, error: noteErr } = await admin
    .from('character_notes')
    .insert(insertRow)
    .select('id')
    .single();

  if (noteErr || !insertedNote) {
    console.error('post-notes: failed inserting character_note:', noteErr?.message);
    return Response.json({ error: 'note_insert_failed' }, { status: 500 });
  }

  if (plan.mode === 'continue_event') {
    await admin
      .from('social_events')
      .update({
        last_referenced_at: now.toISOString(),
        ...(resolvesEvent ? { status: 'resolved', resolved_at: now.toISOString() } : {}),
      })
      .eq('id', activeEventId);

    if (!participant) {
      await admin.from('social_event_participants').upsert({
        event_id: activeEventId,
        character_id: character.id,
        role: 'witness',
        knows: eventForPrompt.summary,
        hiding: null,
        stance: null,
      }, { onConflict: 'event_id,character_id', ignoreDuplicates: true });
    }
  }

  return Response.json({
    ok: true,
    posted: 1,
    mode: plan.mode,
    character_id: character.id,
    event_id: activeEventId,
    note_id: insertedNote.id,
  });
});
