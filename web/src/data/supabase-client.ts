import { createClient } from '@supabase/supabase-js';
import type { SupabaseClient } from '@supabase/supabase-js';

let client: SupabaseClient | undefined;

/** Browser client with the anon key only; row security does the rest (A2). */
export function supabase(): SupabaseClient {
  if (!client) {
    const url = process.env.NEXT_PUBLIC_SUPABASE_URL;
    const anonKey = process.env.NEXT_PUBLIC_SUPABASE_ANON_KEY;
    if (!url || !anonKey) {
      throw new Error('Set NEXT_PUBLIC_SUPABASE_URL and NEXT_PUBLIC_SUPABASE_ANON_KEY in web/.env.local');
    }
    client = createClient(url, anonKey);
  }
  return client;
}

export function unwrap<T>({ data, error }: { data: T; error: { message: string } | null }): T {
  if (error) throw new Error(error.message);
  return data;
}

export async function accessToken(): Promise<string> {
  const { data } = await supabase().auth.getSession();
  if (!data.session) throw new Error('not_authenticated');
  return data.session.access_token;
}

/** Calls one of the same-origin proxy routes with the user's token. */
export async function callApi(name: string, body: unknown): Promise<Response> {
  const res = await fetch(`/api/${name}`, {
    method: 'POST',
    headers: { authorization: `Bearer ${await accessToken()}`, 'content-type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!res.ok) {
    const error = await res.json().catch(() => null);
    throw new Error(error?.error ?? `http_${res.status}`);
  }
  return res;
}
