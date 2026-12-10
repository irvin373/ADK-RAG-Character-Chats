'use client';

import { useSyncExternalStore } from 'react';
import { parseThemePreference, THEME_STORAGE_KEY, toggleTheme } from '@/lib/theme';
import type { ThemePreference } from '@/lib/theme';

const listeners = new Set<() => void>();

const read = (): ThemePreference => {
  try {
    return parseThemePreference(localStorage.getItem(THEME_STORAGE_KEY));
  } catch {
    return 'system';
  }
};

function apply(preference: ThemePreference) {
  const meta = document.querySelector<HTMLMetaElement>('meta[name="color-scheme"]');
  if (meta) meta.content = preference === 'system' ? 'light dark' : preference;
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  const sync = () => apply(read()); // another tab changed it
  window.addEventListener('storage', sync);
  return () => {
    listeners.delete(listener);
    window.removeEventListener('storage', sync);
  };
}

export function useTheme() {
  const preference = useSyncExternalStore(subscribe, read, () => 'system' as const);
  const set = (next: ThemePreference) => {
    try {
      if (next === 'system') localStorage.removeItem(THEME_STORAGE_KEY);
      else localStorage.setItem(THEME_STORAGE_KEY, next);
    } catch {
      // Storage blocked: the choice lasts for this page only.
    }
    apply(next);
  };
  const toggle = () => set(toggleTheme(preference, matchMedia('(prefers-color-scheme: dark)').matches));
  return { preference, set, toggle };
}
