import { callApi, supabase } from './supabase-client';

function check({ error }: { error: { message: string } | null }) {
  if (error) throw new Error(error.message);
}

export async function signIn(email: string, password: string) {
  check(await supabase().auth.signInWithPassword({ email, password }));
}

/** Returns false when the project requires email confirmation first. */
export async function signUp(email: string, password: string): Promise<boolean> {
  const result = await supabase().auth.signUp({ email, password });
  check(result);
  return result.data.session !== null;
}

export async function signInWithGoogle() {
  check(
    await supabase().auth.signInWithOAuth({ provider: 'google', options: { redirectTo: location.origin } }),
  );
}

export async function signOut() {
  check(await supabase().auth.signOut());
}

export async function deleteAccount() {
  await callApi('delete-account', {});
  // The user no longer exists, so only the local session has to be cleared.
  await supabase().auth.signOut({ scope: 'local' });
}

/** The demo account is offered only against a local Supabase, never a hosted project. */
export const demoAvailable = /^https?:\/\/(127\.0\.0\.1|localhost)(:\d+)?\/?$/.test(
  process.env.NEXT_PUBLIC_SUPABASE_URL ?? '',
);

const DEMO = { email: 'demo@meetup.local', password: 'meetup-demo-local-only' };

export async function enterDemo() {
  try {
    await signIn(DEMO.email, DEMO.password);
  } catch {
    if (!(await signUp(DEMO.email, DEMO.password))) throw new Error('Demo account needs email confirmation turned off.');
  }
}
