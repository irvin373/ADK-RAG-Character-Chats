// supabase/functions/debug-prompt/index.ts
//
// Local debugging only: set DEBUG_PROMPTS=true in the functions env file.

import { createClient } from 'jsr:@supabase/supabase-js@2';
import { debugPrompt } from './handler.ts';

Deno.serve(async (req) => {
  if (req.method !== 'POST') {
    return Response.json({ error: 'method_not_allowed' }, { status: 405 });
  }

  const url = Deno.env.get('SUPABASE_URL')!;
  // ai_generations has no policies: only the service role can read it.
  const admin = createClient(url, Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!);
  const asUser = createClient(url, Deno.env.get('SUPABASE_ANON_KEY')!, {
    global: { headers: { Authorization: req.headers.get('Authorization') ?? '' } },
  });

  const { data: auth } = await asUser.auth.getUser();
  const body = await req.json().catch(() => null);

  try {
    const result = await debugPrompt(body, {
      enabled: Deno.env.get('DEBUG_PROMPTS') === 'true',
      userId: auth?.user?.id ?? null,
      async findOwnReply(messageId) {
        const { data, error } = await asUser
          .from('chat_messages')
          .select('turn_id')
          .eq('id', messageId)
          .eq('role', 'assistant')
          .maybeSingle();
        if (error) throw error;
        return data?.turn_id ? { turnId: data.turn_id } : null;
      },
      async findGeneration(turnId, userId) {
        const { data, error } = await admin
          .from('ai_generations')
          .select('system_prompt, input, output, model, finish_reason, latency_ms')
          .eq('turn_id', turnId)
          .eq('user_id', userId)
          .order('created_at', { ascending: false })
          .limit(1)
          .maybeSingle();
        if (error) throw error;
        return data;
      },
    });
    return Response.json(result.body, { status: result.status });
  } catch (e) {
    console.error('debug-prompt failed', e instanceof Error ? e.message : e);
    return Response.json({ error: 'server_error' }, { status: 500 });
  }
});
