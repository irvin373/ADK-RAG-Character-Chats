'use client';

import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import type { ChatCharacter, ChatScenario } from '@/domain/models';
import { deleteAccount, signOut } from '@/data/auth-service';
import { listCharacters, listScenarios, reportReply, startSession } from '@/data/chat-service';
import { useChats } from '@/data/chat-store';
import { useTheme } from './theme';
import { Avatar, ErrorNote, Modal, useAction } from './ui';

export const MAX_REPORT_REASON_CHARS = 500;

export function ConfirmDialog({
  title,
  body,
  confirmLabel,
  onConfirm,
  onClose,
}: {
  title: string;
  body: string;
  confirmLabel: string;
  onConfirm: () => Promise<unknown>;
  onClose: () => void;
}) {
  const { busy, error, run } = useAction();
  return (
    <Modal title={title} onClose={onClose}>
      <p className="text-secondary">{body}</p>
      <ErrorNote code={error} />
      <button type="button" className="btn-danger" disabled={busy} onClick={async () => (await run(onConfirm)) && onClose()}>
        {confirmLabel}
      </button>
    </Modal>
  );
}

export function CharacterPickerDialog({ onClose }: { onClose: () => void }) {
  const { open } = useChats();
  const { busy, error, run } = useAction();
  const [characters, setCharacters] = useState<ChatCharacter[] | null>(null);
  const [picked, setPicked] = useState<{ character: ChatCharacter; scenarios: ChatScenario[] } | null>(null);

  useEffect(() => {
    void run(async () => setCharacters(await listCharacters()));
    // Load once when the dialog opens.
  }, []);

  const start = (character: ChatCharacter, scenarioId: string | null) =>
    run(async () => {
      open(await startSession(character.id, scenarioId));
      onClose();
    });

  const pick = (character: ChatCharacter) =>
    run(async () => {
      const scenarios = await listScenarios(character.id);
      if (scenarios.length) setPicked({ character, scenarios });
      else {
        open(await startSession(character.id, null));
        onClose();
      }
    });

  return (
    <Modal title={picked ? `Talk with ${picked.character.display_name}` : 'Start a conversation'} onClose={onClose}>
      <ErrorNote code={error} />
      {busy && <p role="status" className="text-muted">Loading...</p>}
      {characters?.length === 0 && <p>No active characters are available right now.</p>}
      <ul className="flex flex-col gap-2">
        {!picked &&
          characters?.map((c) => (
            <li key={c.id}>
              <button type="button" className="btn-quiet flex w-full items-center gap-3" disabled={busy} onClick={() => void pick(c)}>
                <Avatar name={c.display_name} asset={c.portrait_asset} size="size-8" />
                {c.display_name}
              </button>
            </li>
          ))}
        {picked?.scenarios.map((s) => (
          <li key={s.id}>
            <button type="button" className="btn-quiet w-full text-left" disabled={busy} onClick={() => void start(picked.character, s.id)}>
              {s.title}
              {s.location && <span className="block text-xs text-muted">{s.location}</span>}
            </button>
          </li>
        ))}
        {picked && (
          <li>
            <button type="button" className="btn-primary w-full" disabled={busy} onClick={() => void start(picked.character, null)}>
              Continue without scenario
            </button>
          </li>
        )}
      </ul>
    </Modal>
  );
}

export function ReportReplyDialog({ sessionId, messageId, onClose }: { sessionId: string; messageId: string; onClose: () => void }) {
  const { busy, error, run } = useAction();
  const [reason, setReason] = useState('');
  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (await run(() => reportReply(sessionId, messageId, reason))) onClose();
  };
  return (
    <Modal title="Report this reply" onClose={onClose}>
      <form onSubmit={submit} className="flex flex-col gap-3">
        <label htmlFor="report-reason" className="text-sm text-secondary">
          Reason
        </label>
        <textarea id="report-reason" className="field" rows={4} maxLength={MAX_REPORT_REASON_CHARS} value={reason} onChange={(e) => setReason(e.target.value)} required />
        <span className="text-xs text-muted">
          {reason.length}/{MAX_REPORT_REASON_CHARS}
        </span>
        <ErrorNote code={error} />
        <button type="submit" className="btn-primary" disabled={busy || !reason.trim()}>
          Submit report
        </button>
      </form>
    </Modal>
  );
}

export function AccountDialog({ email, onClose }: { email: string; onClose: () => void }) {
  const { preference, set } = useTheme();
  const { busy, error, run } = useAction();
  const [confirming, setConfirming] = useState(false);

  return (
    <Modal title="Account" onClose={onClose}>
      <p>{email}</p>
      <fieldset className="flex gap-4">
        <legend className="mb-2 text-sm text-secondary">Theme</legend>
        {(['system', 'light', 'dark'] as const).map((option) => (
          <label key={option} className="flex items-center gap-1 capitalize">
            <input type="radio" name="theme" checked={preference === option} onChange={() => set(option)} />
            {option}
          </label>
        ))}
      </fieldset>
      <p className="text-xs text-muted">
        Your chats, memories, notes, and uploaded images stay private to your account. AI-generated content: characters
        are fictional AI personas.
      </p>
      <ErrorNote code={error} />
      <button type="button" className="btn-quiet" disabled={busy} onClick={() => void run(signOut)}>
        Sign Out
      </button>
      {confirming ? (
        <button type="button" className="btn-danger" disabled={busy} onClick={() => void run(deleteAccount)}>
          {busy ? 'Deleting account...' : 'Confirm permanent deletion'}
        </button>
      ) : (
        <button type="button" className="btn-danger" onClick={() => setConfirming(true)}>
          Delete Account
        </button>
      )}
    </Modal>
  );
}
