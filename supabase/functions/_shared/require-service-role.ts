// Gate for admin-only edge functions.
//
// `verify_jwt = true` in config.toml is NOT an authorization check. It proves
// the caller holds *a* valid JWT signed by this project - and the anon key is
// exactly that, shipped inside every copy of the app as
// EXPO_PUBLIC_SUPABASE_ANON_KEY. Anyone who extracts it passes verify_jwt.
//
// So any function that builds a service_role client and acts on it must also
// check *who* called. Without this, embed-canon's ?probe= returned the whole
// canon - spoilers and unreleased material - to an anon caller at ?ep=999,
// and seed-openings / run-evals were free provider-quota burners.
//
// The app never calls these. They are invoked from SQL with the vault's
// service_role_key, the same way the push cron is.

/** Constant-time compare. Length is not secret here, so an early length exit
 *  is fine; the byte loop is what must not short-circuit. */
function sameSecret(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

/** The `role` claim of a JWT, without verifying it - see why that is safe in
 *  requireServiceRole below. Returns null for anything that is not a JWT. */
function roleClaim(token: string): string | null {
  const parts = token.split('.');
  if (parts.length !== 3) return null;
  try {
    const pad = parts[1].replace(/-/g, '+').replace(/_/g, '/');
    const json = atob(pad + '='.repeat((4 - (pad.length % 4)) % 4));
    const role = JSON.parse(json)?.role;
    return typeof role === 'string' ? role : null;
  } catch {
    return null;
  }
}

/** Returns a 403 Response to return immediately, or null to proceed.
 *  Call it as the very first thing in the handler - before any branch that
 *  reads query params, touches the database, or calls a paid provider. */
export function requireServiceRole(req: Request): Response | null {
  const token = (req.headers.get('Authorization') ?? '').replace(/^Bearer\s+/i, '').trim();
  if (!token) return forbidden();

  // An exact match on the injected env var. Covers the newer non-JWT secret
  // key format, which carries no claims to read.
  const expected = Deno.env.get('SUPABASE_SERVICE_ROLE_KEY') ?? '';
  if (expected && sameSecret(token, expected)) return null;

  // Otherwise trust the role claim. This is safe precisely because the
  // gateway has already verified the signature against this project's JWT
  // secret before the request reaches us - a token claiming service_role that
  // was not signed with that secret never gets here. Reading the claim
  // unverified on its own would be worthless; after verify_jwt it is not.
  //
  // This path exists because the vault's service_role_key and the injected
  // SUPABASE_SERVICE_ROLE_KEY are not always the same string - a rotation
  // updates one and not the other - and an exact-match-only guard then locks
  // out the legitimate SQL callers while looking like it still works. That
  // happened: run-evals, invoked from SQL exactly as the push cron is,
  // came back 403.
  if (roleClaim(token) === 'service_role') return null;

  return forbidden();
}

/** Deliberately uninformative: a caller that is not the service role learns
 *  only that it was refused, not which part was wrong. */
function forbidden(): Response {
  return Response.json({ error: 'forbidden' }, { status: 403 });
}
