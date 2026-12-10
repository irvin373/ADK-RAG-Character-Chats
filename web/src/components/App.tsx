'use client';

import { useState } from 'react';
import { ChatsProvider, useAuth, useChats } from '@/data/chat-store';
import { ChatThread } from './ChatThread';
import { AccountDialog, CharacterPickerDialog } from './dialogs';
import { Sidebar } from './Sidebar';
import { SignInView } from './SignInView';
import { ErrorNote } from './ui';

export function App() {
  const { user, error } = useAuth();
  if (error) {
    return (
      <main className="mx-auto max-w-md p-6">
        <h1 className="mb-3 text-xl font-semibold">Meetup setup required</h1>
        <ErrorNote code={error} />
      </main>
    );
  }
  if (user === undefined) return <p className="p-6 text-muted">Loading...</p>;
  if (!user) return <SignInView />;
  // Keyed by user so no conversation state survives an account switch.
  return (
    <ChatsProvider key={user.id}>
      <Workspace email={user.email ?? ''} />
    </ChatsProvider>
  );
}

function Workspace({ email }: { email: string }) {
  const { activeId } = useChats();
  const [dialog, setDialog] = useState<'picker' | 'account' | null>(null);
  const close = () => setDialog(null);

  return (
    <main className="flex h-dvh">
      <div className={`${activeId ? 'hidden md:flex' : 'flex'} w-full flex-col border-r border-divider bg-surface md:w-80`}>
        <Sidebar onNewChat={() => setDialog('picker')} onAccount={() => setDialog('account')} />
      </div>
      <div className={`${activeId ? 'flex' : 'hidden md:flex'} min-w-0 flex-1 flex-col`}>
        {activeId ? (
          <ChatThread key={activeId} sessionId={activeId} />
        ) : (
          <p className="m-auto max-w-xs p-6 text-center text-muted">
            Start a conversation with a character to unlock their live notes and build shared memories.
          </p>
        )}
      </div>
      {dialog === 'picker' && <CharacterPickerDialog onClose={close} />}
      {dialog === 'account' && <AccountDialog email={email} onClose={close} />}
    </main>
  );
}
