import { describe, expect, it } from 'vitest';
import { errorMessage } from '../chat-errors';

describe('errorMessage', () => {
  it('maps known server codes to the Android wording', () => {
    expect(errorMessage('daily_chat_limit_reached')).toBe('Daily chat limit reached. Try again tomorrow.');
    expect(errorMessage('not_authenticated')).toBe('Please sign in to continue.');
    expect(errorMessage('http_401')).toBe('Please sign in to continue.');
    expect(errorMessage('image_too_large')).toBe('Image exceeds the 6 MB or 4096 px limit.');
    expect(errorMessage('stream_interrupted')).toBe('Reply failed. Tap to retry.');
  });

  it('explains an unreachable function', () => {
    expect(errorMessage('upstream_unavailable')).toBe('Chat service unreachable. Is the edge function running?');
  });

  it('explains why a debug prompt is unavailable', () => {
    expect(errorMessage('debug_disabled')).toBe(
      'Prompt debugging is off. Set DEBUG_PROMPTS=true and restart the edge functions.',
    );
    expect(errorMessage('prompt_not_logged')).toBe('No prompt was logged for this reply.');
  });

  it('keeps unknown text readable', () => {
    expect(errorMessage('Invalid login credentials')).toBe('Invalid login credentials');
  });
});
