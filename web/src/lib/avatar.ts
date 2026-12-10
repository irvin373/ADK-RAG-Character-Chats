// Demo-only images bundled in `public/avatars`, keyed by character display name.
const BUNDLED: Record<string, string> = {
  'Alphonse Elric': '/avatars/alphonse.png',
  'Edward Elric': '/avatars/edward.png',
};

/** Image to show for a character, or null to show the initial. */
export const avatarSrc = (name: string, asset?: string | null): string | null =>
  asset?.startsWith('http') ? asset : (BUNDLED[name] ?? null);
