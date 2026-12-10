'use client';

import type { User } from '@supabase/supabase-js';
import { createContext, useCallback, useContext, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import type { ReactNode } from 'react';
import {
  applyFetchedConversations,
  initialConversations,
  removeConversation,
  zeroUnread,
} from '@/lib/recent-conversations-freshness';
import { deleteSession, markRead, recentConversations, threadApi } from './chat-service';
import { supabase } from './supabase-client';
import { createThreadStore } from './thread-store';
import type { ThreadStore } from './thread-store';

/** `user` is undefined while the stored session is being read. */
export function useAuth() {
  const [user, setUser] = useState<User | null | undefined>(undefined);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    try {
      const { data } = supabase().auth.onAuthStateChange((_event, session) => setUser(session?.user ?? null));
      return () => data.subscription.unsubscribe();
    } catch (e) {
      setError((e as Error).message);
    }
  }, []);
  return { user, error };
}

function useChatsValue() {
  const [state, setState] = useState(initialConversations);
  const [error, setError] = useState<string | null>(null);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [noteQuotes, setNoteQuotes] = useState<Record<string, string>>({});
  const stores = useRef(new Map<string, ThreadStore>());
  const activeRef = useRef(activeId);
  activeRef.current = activeId;

  const refresh = useCallback(async () => {
    try {
      const fetched = await recentConversations();
      setState((s) => applyFetchedConversations(s, fetched));
      setError(null);
    } catch (e) {
      setError((e as Error).message);
    }
  }, []);

  const read = useCallback(async (sessionId: string) => {
    setState((s) => zeroUnread(s, sessionId));
    // Unread counts are cosmetic; the next refresh corrects a failed mark.
    await markRead(sessionId).catch(() => {});
  }, []);

  /** One store per session, kept so a reply keeps streaming after switching chats. */
  const threadFor = useCallback(
    (sessionId: string) => {
      let store = stores.current.get(sessionId);
      if (!store) {
        const created = createThreadStore(sessionId, threadApi);
        let wasStreaming = false;
        created.subscribe(() => {
          const { isStreaming, failedTurn } = created.getState();
          if (wasStreaming && !isStreaming && !failedTurn) {
            const seen = activeRef.current === sessionId ? read(sessionId) : Promise.resolve();
            void seen.then(refresh);
          }
          wasStreaming = isStreaming;
        });
        stores.current.set(sessionId, created);
        store = created;
      }
      return store;
    },
    [read, refresh],
  );

  const open = useCallback((sessionId: string, noteQuote?: string | null) => {
    if (noteQuote) setNoteQuotes((q) => ({ ...q, [sessionId]: noteQuote }));
    setActiveId(sessionId);
  }, []);

  const clearNoteQuote = useCallback((sessionId: string) => {
    setNoteQuotes((q) => {
      const { [sessionId]: _removed, ...rest } = q;
      return rest;
    });
  }, []);

  /** Permanent: removes messages, turns and session memories (V7). */
  const remove = useCallback(async (sessionId: string) => {
    await deleteSession(sessionId);
    stores.current.delete(sessionId);
    setState((s) => removeConversation(s, sessionId));
    setActiveId((id) => (id === sessionId ? null : id));
  }, []);

  useEffect(() => {
    void refresh();
    const onVisible = () => {
      if (document.visibilityState === 'visible') void refresh();
    };
    document.addEventListener('visibilitychange', onVisible);
    return () => document.removeEventListener('visibilitychange', onVisible);
  }, [refresh]);

  return {
    conversations: state.conversations,
    error,
    refresh,
    read,
    remove,
    activeId,
    open,
    close: () => setActiveId(null),
    threadFor,
    noteQuotes,
    clearNoteQuote,
  };
}

const ChatsContext = createContext<ReturnType<typeof useChatsValue> | null>(null);

export function ChatsProvider({ children }: { children: ReactNode }) {
  return <ChatsContext.Provider value={useChatsValue()}>{children}</ChatsContext.Provider>;
}

export function useChats() {
  const value = useContext(ChatsContext);
  if (!value) throw new Error('useChats outside ChatsProvider');
  return value;
}

export function useThread(sessionId: string) {
  const { threadFor, read } = useChats();
  const store = threadFor(sessionId);
  const state = useSyncExternalStore(store.subscribe, store.getState, store.getState);

  useEffect(() => {
    // Refresh on open and when the tab comes back; the store skips it while streaming (V4).
    const sync = async () => {
      if (document.visibilityState !== 'visible') return;
      await store.load();
      if (!store.getState().error) await read(sessionId);
    };
    void sync();
    document.addEventListener('visibilitychange', sync);
    return () => document.removeEventListener('visibilitychange', sync);
  }, [store, sessionId, read]);

  return { state, store };
}
