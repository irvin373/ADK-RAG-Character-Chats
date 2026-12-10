import { describe, expect, it } from 'vitest';
import { avatarSrc } from '../avatar';

describe('avatarSrc', () => {
  it('uses the bundled image for Alphonse', () => {
    expect(avatarSrc('Alphonse Elric', null)).toBe('/avatars/alphonse.png');
  });

  it('uses the bundled image for Edward', () => {
    expect(avatarSrc('Edward Elric', null)).toBe('/avatars/edward.png');
  });

  it('prefers a portrait URL from the database', () => {
    expect(avatarSrc('Alphonse Elric', 'https://example.test/a.png')).toBe('https://example.test/a.png');
  });

  it('falls back to the initial for characters without an image', () => {
    expect(avatarSrc('Roy Mustang', null)).toBeNull();
    expect(avatarSrc('Roy Mustang', 'mustang.png')).toBeNull();
  });
});
