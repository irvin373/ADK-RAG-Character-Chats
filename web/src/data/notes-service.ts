import type { CharacterNote, UserNote } from '@/domain/models';
import { callApi, supabase, unwrap } from './supabase-client';

export async function liveCharacterNotes() {
  return unwrap(await supabase().rpc('live_character_notes')) as CharacterNote[];
}

export async function myNote(): Promise<UserNote | null> {
  const data = unwrap(await supabase().rpc('my_note'));
  return ((Array.isArray(data) ? data[0] : data) as UserNote | null) ?? null;
}

export async function postMyNote(body: string) {
  const noteId = unwrap(await supabase().rpc('post_my_note', { p_body: body })) as string;
  // Asks the characters to react. The note is already posted, so a failure here is not fatal.
  void callApi('note-responses', { note_id: noteId }).catch(() => {});
}

export async function deleteMyNote() {
  unwrap(await supabase().rpc('delete_my_note'));
}
