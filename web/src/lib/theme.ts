export type ThemePreference = 'system' | 'light' | 'dark';

export const THEME_STORAGE_KEY = 'theme';

export function parseThemePreference(value: string | null | undefined): ThemePreference {
  return value === 'light' || value === 'dark' ? value : 'system';
}

/** Header toggle: flip what is on screen; matching the OS removes the override. */
export function toggleTheme(preference: ThemePreference, osPrefersDark: boolean): ThemePreference {
  const showingDark = preference === 'system' ? osPrefersDark : preference === 'dark';
  const next = showingDark ? 'light' : 'dark';
  return next === (osPrefersDark ? 'dark' : 'light') ? 'system' : next;
}
