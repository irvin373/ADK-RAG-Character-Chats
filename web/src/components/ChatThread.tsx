'use client';

import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { FormEvent, KeyboardEvent } from 'react';
import type { UploadedImage } from '@/domain/models';
import { signedImageUrl, uploadImage } from '@/data/chat-service';
import { useChats, useThread } from '@/data/chat-store';
import type { ThreadState, ThreadStore } from '@/data/thread-store';
import { buildChatRows } from '@/lib/chat-rows';
import type { ChatRow } from '@/lib/chat-rows';
import { DebugPromptDialog } from './DebugPromptDialog';
import { ReportReplyDialog } from './dialogs';
import { Avatar, ErrorNote, useAction } from './ui';

const MAX_INPUT_CHARS = 2000;
// The prompt viewer exists only in development builds.
const DEBUG_UI = process.env.NODE_ENV !== 'production';

export function ChatThread({ sessionId }: { sessionId: string }) {
  const { conversations, close, noteQuotes } = useChats();
  const { state, store } = useThread(sessionId);
  const [reporting, setReporting] = useState<string | null>(null);
  const [debugging, setDebugging] = useState<string | null>(null);
  const scroller = useRef<HTMLDivElement>(null);
  const pinned = useRef(true);
  const opened = useRef(false);
  const conversation = conversations.find((c) => c.session_id === sessionId);
  const name = conversation?.character_name ?? 'Character';

  const rows = buildChatRows(state.messages, { lastReadAt: state.session?.last_read_at });
  const streaming = state.isStreaming ? store.streamingSegments() : [];

  // A new, empty chat asks the character to speak first (V3).
  useEffect(() => {
    if (opened.current || noteQuotes[sessionId]) return;
    // Read the live state: the refresh started by useThread may not be rendered yet.
    const live = store.getState();
    if (!live.isLoaded || live.isRefreshing || live.isStreaming || live.failedTurn) return;
    if (live.messages.length) return;
    opened.current = true;
    void store.send({ message: '', opening: true });
  }, [state, store, sessionId, noteQuotes]);

  // Follow new content unless the reader scrolled up.
  useLayoutEffect(() => {
    const el = scroller.current;
    if (el && pinned.current) el.scrollTop = el.scrollHeight;
  }, [state.messages, state.streamingText, state.isStreaming]);

  // The last row of each confirmed reply carries its report button (V2).
  const reportRows = new Map<string, string>();
  for (const row of rows) {
    if (row.kind !== 'day' && row.message.role === 'assistant' && row.message.serverId && !row.message.isPending) {
      reportRows.set(row.message.serverId, row.rowKey);
    }
  }

  return (
    <>
      <header className="flex items-center gap-3 border-b border-divider p-3">
        <button type="button" className="btn-quiet md:hidden" onClick={close} aria-label="Back to chats">
          ←
        </button>
        <Avatar name={name} asset={conversation?.portrait_asset} />
        <h2 className="mr-auto truncate font-semibold">{name}</h2>
        {state.session && (
          <span className="flex items-center gap-2 text-sm text-secondary">
            <span aria-hidden className="size-2 rounded-full" style={{ background: state.session.mood_dot }} />
            {state.mood === state.session.mood ? state.session.mood_label : state.mood}
          </span>
        )}
      </header>

      <div
        ref={scroller}
        className="flex-1 overflow-y-auto p-4"
        onScroll={(e) => {
          const el = e.currentTarget;
          pinned.current = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
        }}
      >
        {!state.isLoaded && !state.error && <p className="text-center text-muted">Loading...</p>}
        <div role="log" className="flex flex-col gap-1">
          {rows.map((row) => (
            <Row
              key={row.rowKey}
              row={row}
              onReport={
                row.kind !== 'day' && row.message.serverId && reportRows.get(row.message.serverId) === row.rowKey
                  ? () => setReporting(row.message.serverId)
                  : undefined
              }
              onDebug={
                DEBUG_UI && row.kind !== 'day' && row.message.serverId && reportRows.get(row.message.serverId) === row.rowKey
                  ? () => setDebugging(row.message.serverId)
                  : undefined
              }
            />
          ))}
          {streaming.map((segment, i) =>
            segment.type === 'narration' ? (
              <p key={i} className="my-1 text-center text-sm italic text-narration">
                {segment.text}
              </p>
            ) : (
              <p key={i} className="max-w-[80%] self-start rounded-2xl border border-assistant-border bg-assistant px-4 py-2 whitespace-pre-wrap">
                {segment.text}
              </p>
            ),
          )}
          {state.isStreaming && !streaming.length && (
            <p className="flex gap-1 self-start rounded-2xl bg-assistant px-4 py-3" aria-label={`${name} is typing`}>
              {[0, 1, 2].map((i) => (
                <span key={i} className="typing-dot size-2 rounded-full bg-secondary" style={{ animationDelay: `${i * 0.2}s` }} />
              ))}
            </p>
          )}
        </div>
      </div>

      <div className="flex flex-col gap-2 px-3">
        <ErrorNote code={state.failedTurn?.error}>
          <button type="button" className="underline" onClick={() => void store.retry()}>
            Retry
          </button>
        </ErrorNote>
        <ErrorNote code={state.error}>
          <button type="button" className="underline" onClick={() => void store.load()}>
            Reload
          </button>
        </ErrorNote>
      </div>
      <Composer sessionId={sessionId} name={name} state={state} store={store} />
      {reporting && <ReportReplyDialog sessionId={sessionId} messageId={reporting} onClose={() => setReporting(null)} />}
      {debugging && <DebugPromptDialog messageId={debugging} onClose={() => setDebugging(null)} />}
    </>
  );
}

function Row({ row, onReport, onDebug }: { row: ChatRow; onReport?: () => void; onDebug?: () => void }) {
  if (row.kind === 'day') return <p className="my-3 text-center text-xs text-muted">{row.label}</p>;
  const mine = row.message.role === 'user';
  const side = mine ? 'self-end' : 'self-start';

  const content = () => {
    switch (row.kind) {
      case 'note':
        return <p className={`${side} max-w-[80%] border-l-2 border-accent pl-2 text-sm text-secondary`}>{row.quote}</p>;
      case 'image':
        return <Photo path={row.path} className={side} />;
      case 'narration':
        return <p className="my-1 text-center text-sm italic text-narration">{row.text}</p>;
      case 'emoji':
        return <p className={`${side} text-5xl`}>{row.text}</p>;
      case 'seen':
        return <p className="self-end text-xs text-muted">Seen</p>;
      case 'bubble':
        return (
          <p
            className={`${side} max-w-[80%] rounded-2xl px-4 py-2 break-words whitespace-pre-wrap ${
              mine ? 'bg-user text-user-text' : 'border border-assistant-border bg-assistant'
            } ${row.message.isPending ? 'opacity-60' : ''} ${row.isFirstInGroup ? 'mt-2' : ''}`}
          >
            {row.text}
          </p>
        );
    }
  };

  return (
    <>
      {content()}
      {onReport && (
        <span className="flex items-center gap-3 self-start">
          <button type="button" className="text-xs text-muted underline" onClick={onReport}>
            Report this reply
          </button>
          {onDebug && (
            <button type="button" className="text-sm" onClick={onDebug} aria-label="Show the prompt sent for this reply" title="Show prompt">
              🐞
            </button>
          )}
        </span>
      )}
    </>
  );
}

function Photo({ path, className }: { path: string; className: string }) {
  const [url, setUrl] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    setFailed(false);
    signedImageUrl(path).then(setUrl, () => setFailed(true));
  }, [path, attempt]);

  if (failed) {
    return (
      <button type="button" className={`btn-quiet ${className}`} onClick={() => setAttempt((n) => n + 1)}>
        Tap to reload photo
      </button>
    );
  }
  if (!url) return <span className={`${className} size-40 rounded-2xl bg-variant`} />;
  return <img src={url} alt="Attached photo" className={`${className} max-h-72 max-w-[70%] rounded-2xl`} onError={() => setFailed(true)} />;
}

function Composer({
  sessionId,
  name,
  state,
  store,
}: {
  sessionId: string;
  name: string;
  state: ThreadState;
  store: ThreadStore;
}) {
  const { noteQuotes, clearNoteQuote } = useChats();
  const { busy, error, run } = useAction();
  const [text, setText] = useState('');
  const [image, setImage] = useState<UploadedImage | null>(null);
  const quote = noteQuotes[sessionId];
  const blocked = busy || state.isStreaming || (!!quote && (!state.isLoaded || state.isRefreshing));
  const canSend = !blocked && (!!text.trim() || !!image);

  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (!canSend) return;
    void store.send({ message: text, noteQuote: quote, attachment: image });
    setText('');
    setImage(null);
    if (quote) clearNoteQuote(sessionId);
  };

  // Enter sends, Shift+Enter breaks the line; ignore Enter while an IME is composing.
  const onKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key !== 'Enter' || event.shiftKey) return;
    event.preventDefault();
    if (event.nativeEvent.isComposing || event.keyCode === 229) return;
    event.currentTarget.form?.requestSubmit();
  };

  return (
    <form onSubmit={submit} className="flex flex-col gap-2 p-3">
      <ErrorNote code={error} />
      {quote && (
        <div className="flex items-center gap-2 border-l-2 border-accent pl-2 text-sm text-secondary">
          <span className="mr-auto">Replying to note: {quote}</span>
          <button type="button" aria-label="Remove note quote" onClick={() => clearNoteQuote(sessionId)}>
            ✕
          </button>
        </div>
      )}
      {image && (
        <div className="flex items-center gap-2 text-sm text-secondary">
          <span>Photo attached</span>
          <button type="button" aria-label="Remove photo" onClick={() => setImage(null)}>
            ✕
          </button>
        </div>
      )}
      <div className="flex items-end gap-2">
        <label className="btn-quiet cursor-pointer">
          <span aria-hidden>📷</span>
          <span className="sr-only">Attach photo</span>
          <input
            type="file"
            className="sr-only"
            accept="image/jpeg,image/png,image/webp"
            disabled={busy}
            onChange={(e) => {
              const file = e.target.files?.[0];
              e.target.value = '';
              if (file) void run(async () => setImage(await uploadImage(sessionId, file)));
            }}
          />
        </label>
        <label htmlFor="message" className="sr-only">
          Message {name}
        </label>
        <textarea
          id="message"
          className="field composer-input"
          rows={1}
          maxLength={MAX_INPUT_CHARS}
          placeholder={`Message ${name}...`}
          value={text}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={onKeyDown}
        />
        <button type="submit" className="btn-primary" disabled={!canSend}>
          Send
        </button>
      </div>
    </form>
  );
}
