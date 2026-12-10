'use client';

import { useEffect, useState } from 'react';
import { debugPrompt } from '@/data/chat-service';
import type { DebugPrompt } from '@/data/chat-service';
import { ErrorNote, Modal } from './ui';

export function DebugPromptDialog({ messageId, onClose }: { messageId: string; onClose: () => void }) {
  const [prompt, setPrompt] = useState<DebugPrompt | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    debugPrompt(messageId).then(setPrompt, (e: Error) => setError(e.message));
  }, [messageId]);

  return (
    <Modal title="Prompt sent to the model" onClose={onClose}>
      <ErrorNote code={error} />
      {!prompt && !error && <p className="text-muted">Loading...</p>}
      {prompt && (
        <>
          <p className="text-xs text-secondary">
            {prompt.model} · {prompt.latency_ms} ms · {prompt.finish_reason ?? 'no finish reason'}
          </p>
          <Section title="Message" text={prompt.input} open />
          <Section title="System prompt (persona, canon, memories)" text={prompt.system_prompt} />
          <Section title="Raw reply" text={prompt.output} />
          <p className="text-xs text-muted">Earlier messages sent as history are not logged.</p>
        </>
      )}
    </Modal>
  );
}

function Section({ title, text, open }: { title: string; text: string | null; open?: boolean }) {
  return (
    <details open={open}>
      <summary className="cursor-pointer text-sm font-semibold">{title}</summary>
      <pre className="mt-2 max-h-80 overflow-auto rounded-xl bg-variant p-3 text-xs break-words whitespace-pre-wrap">{text}</pre>
    </details>
  );
}
