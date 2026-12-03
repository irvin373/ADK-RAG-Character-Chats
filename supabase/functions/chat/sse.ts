// One server-sent event frame. Event names are a client contract:
// turn_started, segment_delta, mood, turn_completed, turn_error.
export function sse(event: string, data: unknown): string {
  return `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
}
