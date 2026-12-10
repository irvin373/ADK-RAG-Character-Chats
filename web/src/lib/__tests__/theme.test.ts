import { describe, expect, it } from 'vitest';
import { parseThemePreference, toggleTheme } from '@/lib/theme';

describe('theme', () => {
  it('treats anything unknown as system', () => {
    expect([parseThemePreference('dark'), parseThemePreference(null), parseThemePreference('x')]).toEqual([
      'dark',
      'system',
      'system',
    ]);
  });

  it('toggles against the OS and drops the override when back to it', () => {
    expect(toggleTheme('system', true)).toBe('light');
    expect(toggleTheme('light', true)).toBe('system');
    expect(toggleTheme('system', false)).toBe('dark');
    expect(toggleTheme('dark', false)).toBe('system');
  });
});
