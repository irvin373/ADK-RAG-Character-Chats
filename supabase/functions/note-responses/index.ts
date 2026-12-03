// supabase/functions/note-responses/index.ts
//
// Triggers 0..2 in-character DM replies to a user's live note (V8, V9, AC5, C13, R17).

import { createClient } from 'jsr:@supabase/supabase-js@2';
import type { Evidence, Memory } from '../_shared/chat-prompt.ts';
import { embedOne, generateStream, lastFinishReason } from '../_shared/gemini.ts';
import {
  type EligibleCharacter,
  handleNoteResponses,
  type SocialContextRow,
  type UserNoteRow,
} from './handler.ts';

Deno.serve(async (req) => {
  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const url = Deno.env.get('SUPABASE_URL')!;
  const admin = createClient(url, Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!);
  const asUser = createClient(url, Deno.env.get('SUPABASE_ANON_KEY')!, {
    global: { headers: { Authorization: req.headers.get('Authorization') ?? '' } },
  });

  let rawBody: unknown = undefined;
  const text = await req.text();
  if (text.trim().length > 0) {
    try {
      rawBody = JSON.parse(text);
    } catch {
      return Response.json({ error: 'bad_request' }, { status: 400 });
    }
  }

  const result = await handleNoteResponses(
    {
      async getUser() {
        const { data: auth, error } = await asUser.auth.getUser();
        if (error && error.status !== undefined && error.status >= 500) {
          return { userId: null, authUnavailable: true };
        }
        return { userId: auth?.user?.id ?? null };
      },

      async userExists(userId) {
        const { data, error } = await admin.auth.admin.getUserById(userId);
        if (error) {
          if (error.status === 404 || error.message.toLowerCase().includes('not found')) {
            return false;
          }
          // Transient auth admin errors should not silently masquerade as deleted.
          return true;
        }
        return Boolean(data?.user);
      },

      async getNoteById(noteId) {
        const { data } = await admin
          .from('user_notes')
          .select('id, user_id, body, expires_at, responses_at')
          .eq('id', noteId)
          .maybeSingle();
        return (data as UserNoteRow | null) ?? null;
      },

      async getNewestLiveNote(userId, nowIso) {
        const { data } = await admin
          .from('user_notes')
          .select('id, user_id, body, expires_at, responses_at')
          .eq('user_id', userId)
          .gt('expires_at', nowIso)
          .order('posted_at', { ascending: false })
          .limit(1)
          .maybeSingle();
        return (data as UserNoteRow | null) ?? null;
      },

      async markNoteAnswered(noteId) {
        const { data, error } = await admin.rpc('mark_note_answered', { p_note_id: noteId });
        if (error) throw error;
        return Boolean(data);
      },

      async loadEligibleCharacters(userId) {
        const { data: sessions, error: sessErr } = await admin
          .from('chat_sessions')
          .select('character_id, updated_at')
          .eq('user_id', userId)
          .order('updated_at', { ascending: false });
        if (sessErr) throw sessErr;

        const latestByChar = new Map<string, string>();
        for (const s of sessions ?? []) {
          if (!latestByChar.has(s.character_id)) {
            latestByChar.set(s.character_id, s.updated_at);
          }
        }
        const charIds = [...latestByChar.keys()];
        if (charIds.length === 0) return [];

        const { data: chars, error: charErr } = await admin
          .from('characters')
          .select('id, story_id, slug, display_name')
          .in('id', charIds)
          .eq('active', true);
        if (charErr) throw charErr;
        if (!chars || chars.length === 0) return [];

        const storyIds = [...new Set(chars.map((c) => c.story_id))];
        const { data: versions, error: verErr } = await admin
          .from('story_versions')
          .select('id, story_id')
          .in('story_id', storyIds)
          .eq('status', 'approved');
        if (verErr) throw verErr;

        const versionByStory = new Map<number, string>();
        for (const v of versions ?? []) {
          versionByStory.set(v.story_id, v.id);
        }
        const versionIds = [...new Set(versionByStory.values())];
        if (versionIds.length === 0) return [];

        const { data: profiles, error: profErr } = await admin
          .from('character_profiles')
          .select(
            'character_id, version_id, identity_json, persona_json, speech_style_json, motivations_json, boundaries_json',
          )
          .in('character_id', chars.map((c) => c.id))
          .in('version_id', versionIds);
        if (profErr) throw profErr;

        const profileMap = new Map<string, (typeof profiles)[number]>();
        for (const p of profiles ?? []) {
          profileMap.set(`${p.character_id}:${p.version_id}`, p);
        }

        const out: EligibleCharacter[] = [];
        for (const c of chars) {
          const versionId = versionByStory.get(c.story_id);
          if (!versionId) continue;
          const p = profileMap.get(`${c.id}:${versionId}`);
          if (!p) continue;
          out.push({
            character_id: c.id,
            slug: c.slug,
            display_name: c.display_name,
            last_interaction_at: latestByChar.get(c.id) ?? null,
            version_id: versionId,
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
        return out;
      },

      async embedQuery(query) {
        return await embedOne(query, 'RETRIEVAL_QUERY');
      },

      async searchCanon(args) {
        const { data, error } = await admin.rpc('search_canon', args);
        if (error) throw error;
        return (data ?? []) as Evidence[];
      },

      async searchUserMemories(args) {
        const { data, error } = await admin.rpc('search_user_memories', args);
        if (error) throw error;
        return (data ?? []) as Memory[];
      },

      async getSocialContext(characterId) {
        const { data } = await admin.rpc('character_social_context', {
          p_character_id: characterId,
        });
        const row = Array.isArray(data) ? data[0] : data;
        return (row as SocialContextRow | null) ?? null;
      },

      async generateReply(opts) {
        const startedAt = Date.now();
        let full = '';
        for await (
          const delta of generateStream({
            system: opts.system,
            history: [],
            message: opts.message,
          })
        ) {
          full += delta;
        }
        return {
          text: full,
          finishReason: lastFinishReason.value || null,
          latencyMs: Date.now() - startedAt,
        };
      },

      async ensureChatSession(userId, characterId) {
        const { data, error } = await admin.rpc('ensure_chat_session', {
          p_user_id: userId,
          p_character_id: characterId,
        });
        if (error || typeof data !== 'string') {
          throw error ?? new Error('ensure_chat_session_failed');
        }
        return data;
      },

      async insertAssistantMessage(row) {
        const { error } = await admin.from('chat_messages').insert(row);
        if (error) throw error;
      },

      async updateSessionAfterReply({ session_id, updated_at, mood }) {
        const patch: { updated_at: string; mood?: string } = { updated_at };
        if (mood) patch.mood = mood;
        const { error } = await admin.from('chat_sessions').update(patch).eq('id', session_id);
        if (error) throw error;
      },

      async logGeneration(args) {
        await admin.rpc('log_generation', args);
      },

      log(message) {
        console.log(message);
      },
    },
    rawBody,
  );

  return Response.json(result.body, { status: result.status });
});
