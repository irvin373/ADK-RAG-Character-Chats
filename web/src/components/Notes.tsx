'use client';

import { useCallback, useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import type { CharacterNote, UserNote } from '@/domain/models';
import { startSession } from '@/data/chat-service';
import { useChats } from '@/data/chat-store';
import { deleteMyNote, liveCharacterNotes, myNote, postMyNote } from '@/data/notes-service';
import {
  formatCharacterNoteText,
  formatNoteExpiryCountdown,
  MAX_USER_NOTE_CHARS,
  NOTE_TONES,
  noteQuoteOrNull,
  validateUserNote,
} from '@/lib/note-reactions';
import { Avatar, ErrorNote, Modal, useAction } from './ui';

export function NotesRow() {
  const { conversations, refresh } = useChats();
  const [notes, setNotes] = useState<CharacterNote[]>([]);
  const [mine, setMine] = useState<UserNote | null>(null);
  const [viewing, setViewing] = useState<CharacterNote | 'mine' | null>(null);
  const { error, run } = useAction();

  const load = useCallback(
    () =>
      run(async () => {
        const [characterNotes, own] = await Promise.all([liveCharacterNotes(), myNote()]);
        setNotes(characterNotes);
        setMine(own);
      }),
    [],
  );

  // Reload with the conversation list: new chats unlock notes and replies arrive.
  useEffect(() => {
    void load();
  }, [load, conversations]);

  const close = () => setViewing(null);

  return (
    <div className="px-3 pb-2">
      <ul className="flex gap-3 overflow-x-auto py-1">
        <li>
          <button type="button" className="flex w-20 flex-col items-center gap-1 text-xs" onClick={() => setViewing('mine')}>
            <span className="grid h-11 w-20 place-items-center truncate rounded-xl bg-variant px-1">{mine?.body ?? '+'}</span>
            Your note
          </button>
        </li>
        {notes.map((note) => (
          <li key={note.id}>
            <button type="button" className="flex w-20 flex-col items-center gap-1 text-xs" onClick={() => setViewing(note)}>
              <Avatar name={note.character_name} asset={note.portrait_asset} />
              <span className="w-full truncate">{note.character_name}</span>
            </button>
          </li>
        ))}
      </ul>
      <ErrorNote code={error} />
      {viewing === 'mine' && (
        <MyNoteDialog
          note={mine}
          onClose={close}
          onChanged={async () => {
            await load();
            await refresh();
          }}
        />
      )}
      {viewing && viewing !== 'mine' && <CharacterNoteDialog note={viewing} onClose={close} />}
    </div>
  );
}

function MyNoteDialog({ note, onClose, onChanged }: { note: UserNote | null; onClose: () => void; onChanged: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  const [body, setBody] = useState('');
  const valid = validateUserNote(body);

  const act = async (action: () => Promise<unknown>) => {
    if (!(await run(action))) return;
    await onChanged();
    onClose();
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (valid.ok) void act(() => postMyNote(valid.body));
  };

  return (
    <Modal title="Your note" onClose={onClose}>
      {note && (
        <div className="rounded-xl bg-variant p-3">
          <p>{note.body}</p>
          <p className="text-xs text-muted">{formatNoteExpiryCountdown(note.expires_at)}</p>
          {note.answered && <p className="text-xs text-accent">Answered — check your chats for replies</p>}
          <button type="button" className="mt-2 text-sm text-danger underline" disabled={busy} onClick={() => void act(deleteMyNote)}>
            Delete note
          </button>
        </div>
      )}
      <form onSubmit={submit} className="flex flex-col gap-3">
        <label htmlFor="note-body" className="text-sm text-secondary">
          What's on your mind?
        </label>
        <input id="note-body" className="field" placeholder="Up to 100 characters..." value={body} onChange={(e) => setBody(e.target.value)} />
        <span className="text-xs text-muted">
          {[...body.trim()].length}/{MAX_USER_NOTE_CHARS}
        </span>
        {note && <p className="text-xs text-muted">Posting replaces your current note.</p>}
        <ErrorNote code={error} />
        <button type="submit" className="btn-primary" disabled={busy || !valid.ok}>
          {note ? 'Replace' : 'Post'}
        </button>
      </form>
    </Modal>
  );
}

function CharacterNoteDialog({ note, onClose }: { note: CharacterNote; onClose: () => void }) {
  const { open, threadFor } = useChats();
  const { busy, error, run } = useAction();
  const [reply, setReply] = useState('');
  const text = formatCharacterNoteText(note);
  const tone = note.tone ? NOTE_TONES[note.tone] : null;

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    const sent = await run(async () => {
      const sessionId = await startSession(note.character_id, null);
      const quote = noteQuoteOrNull(text);
      const message = reply.trim();
      if (!message) return open(sessionId, quote);
      // A quoted send needs a settled thread first (V3).
      const store = threadFor(sessionId);
      await store.load();
      if (!store.getState().isLoaded) throw new Error(store.getState().error ?? 'session_not_found');
      void store.send({ message, noteQuote: quote });
      open(sessionId);
    });
    if (sent) onClose();
  };

  return (
    <Modal title={note.character_name} onClose={onClose}>
      {tone && (
        <p className="text-xs" style={{ color: tone.accent }}>
          {tone.emoji} {tone.label}
        </p>
      )}
      <blockquote className="border-l-2 border-accent pl-3">{text}</blockquote>
      <form onSubmit={submit} className="flex flex-col gap-3">
        <label htmlFor="note-reply" className="text-sm text-secondary">
          Quick reply (optional)
        </label>
        <input id="note-reply" className="field" maxLength={2000} value={reply} onChange={(e) => setReply(e.target.value)} />
        <ErrorNote code={error} />
        <button type="submit" className="btn-primary" disabled={busy}>
          Reply in chat
        </button>
      </form>
    </Modal>
  );
}
