// Port of android ConversationTime.kt, in the browser's local time zone.

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const DAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'];

/** Calendar days between two local dates; UTC math avoids daylight saving gaps. */
function daysAgo(date: Date, now: Date): number {
  const utc = (d: Date) => Date.UTC(d.getFullYear(), d.getMonth(), d.getDate());
  return Math.round((utc(now) - utc(date)) / 86_400_000);
}

export function formatRelativeConversationTime(timestamp: string, now = new Date()): string {
  const date = new Date(timestamp);
  const diff = now.getTime() - date.getTime();
  if (diff < 60_000) return 'now';
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)}m`;

  const days = daysAgo(date, now);
  if (days === 0) return `${Math.max(1, Math.floor(diff / 3_600_000))}h`;
  if (days === 1) return 'Yesterday';
  if (days <= 6 && diff < 7 * 86_400_000) return DAYS[date.getDay()].slice(0, 3);
  const monthDay = `${MONTHS[date.getMonth()]} ${date.getDate()}`;
  return date.getFullYear() === now.getFullYear() ? monthDay : `${monthDay}, ${date.getFullYear()}`;
}

export function formatThreadDayStamp(timestamp: string, now = new Date()): string {
  const date = new Date(timestamp);
  const days = daysAgo(date, now);
  if (days === 0) return 'Today';
  if (days === 1) return 'Yesterday';
  if (days > 1 && days <= 6) return DAYS[date.getDay()];
  const monthDay = `${MONTHS[date.getMonth()]} ${date.getDate()}`;
  return date.getFullYear() === now.getFullYear()
    ? `${DAYS[date.getDay()].slice(0, 3)}, ${monthDay}`
    : `${monthDay}, ${date.getFullYear()}`;
}
