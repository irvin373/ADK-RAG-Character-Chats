import { describe, expect, it } from 'vitest';
import { formatRelativeConversationTime, formatThreadDayStamp } from '@/lib/conversation-time';

// Local-time constructors keep these independent of the runner's time zone.
const now = new Date(2026, 11, 4, 15, 0, 0); // Friday
const at = (month: number, day: number, hour = 12, minute = 0, year = 2026) =>
  new Date(year, month, day, hour, minute).toISOString();

describe('formatRelativeConversationTime', () => {
  it.each([
    [new Date(now.getTime() - 30_000).toISOString(), 'now'],
    [at(11, 4, 14, 15), '45m'],
    [at(11, 4, 9), '6h'],
    [at(11, 3, 23), 'Yesterday'],
    [at(11, 1), 'Tue'],
    [at(10, 20), 'Nov 20'],
    [at(0, 5, 12, 0, 2025), 'Jan 5, 2025'],
  ])('%s -> %s', (timestamp, expected) => {
    expect(formatRelativeConversationTime(timestamp, now)).toBe(expected);
  });
});

describe('formatThreadDayStamp', () => {
  it.each([
    [at(11, 4), 'Today'],
    [at(11, 3), 'Yesterday'],
    [at(11, 1), 'Tuesday'],
    [at(10, 20), 'Fri, Nov 20'],
    [at(0, 5, 12, 0, 2025), 'Jan 5, 2025'],
  ])('%s -> %s', (timestamp, expected) => {
    expect(formatThreadDayStamp(timestamp, now)).toBe(expected);
  });
});
