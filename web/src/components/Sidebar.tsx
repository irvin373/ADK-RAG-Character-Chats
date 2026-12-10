'use client';

import { useState } from 'react';
import type { ConversationSummary } from '@/domain/models';
import { useChats } from '@/data/chat-store';
import { formatRelativeConversationTime } from '@/lib/conversation-time';
import { ConfirmDialog } from './dialogs';
import { NotesRow } from './Notes';
import { useTheme } from './theme';
import { Avatar, ErrorNote } from './ui';

export function Sidebar({ onNewChat, onAccount }: { onNewChat: () => void; onAccount: () => void }) {
  const { conversations, error, activeId, open, remove, refresh } = useChats();
  const { toggle } = useTheme();
  const [deleting, setDeleting] = useState<ConversationSummary | null>(null);

  return (
    <>
      <header className="flex items-center gap-2 p-3">
        <h1 className="mr-auto text-xl font-semibold">Chats</h1>
        <button type="button" className="btn-quiet" onClick={toggle} aria-label="Switch light or dark theme">
          ◐
        </button>
        <button type="button" className="btn-quiet" onClick={onAccount}>
          Account
        </button>
      </header>
      <NotesRow />
      <div className="px-3 pb-2">
        <button type="button" className="btn-primary w-full" onClick={onNewChat}>
          Start a conversation
        </button>
      </div>
      <div className="px-3">
        <ErrorNote code={error}>
          <button type="button" className="underline" onClick={() => void refresh()}>
            Retry
          </button>
        </ErrorNote>
      </div>
      <ul className="flex-1 overflow-y-auto">
        {conversations.length === 0 && !error && <li className="p-4 text-center text-muted">No conversations yet</li>}
        {conversations.map((c) => (
          <li key={c.session_id} className={`flex items-center ${c.session_id === activeId ? 'bg-variant' : ''}`}>
            <button type="button" className="flex min-w-0 flex-1 items-center gap-3 p-3 text-left" onClick={() => open(c.session_id)}>
              <Avatar name={c.character_name} asset={c.portrait_asset} />
              <span className="min-w-0 flex-1">
                <span className="flex justify-between gap-2">
                  <span className="truncate font-medium">
                    {c.character_name}
                    {c.story_title && <span className="text-xs text-muted"> · {c.story_title}</span>}
                  </span>
                  <span className="shrink-0 text-xs text-muted">{formatRelativeConversationTime(c.last_message_at)}</span>
                </span>
                <span className={`block truncate text-sm ${c.unread_count ? 'font-semibold' : 'text-secondary'}`}>
                  {c.last_message}
                </span>
              </span>
              {c.unread_count > 0 && (
                <span className="rounded-full bg-accent px-2 text-xs text-on-accent" aria-label={`${c.unread_count} unread`}>
                  {c.unread_count}
                </span>
              )}
            </button>
            <button type="button" className="p-3 text-muted" aria-label={`Delete conversation with ${c.character_name}`} onClick={() => setDeleting(c)}>
              ✕
            </button>
          </li>
        ))}
      </ul>
      {deleting && (
        <ConfirmDialog
          title="Delete conversation?"
          body={`This permanently deletes your chat with ${deleting.character_name}, including its memories. It cannot be undone.`}
          confirmLabel="Delete"
          onConfirm={() => remove(deleting.session_id)}
          onClose={() => setDeleting(null)}
        />
      )}
    </>
  );
}
