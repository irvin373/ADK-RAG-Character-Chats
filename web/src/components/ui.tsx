'use client';

import { useEffect, useId, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { avatarSrc } from '@/lib/avatar';
import { errorMessage } from '@/lib/chat-errors';

export function Modal({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  const titleId = useId();

  useEffect(() => {
    const dialog = ref.current!;
    if (!dialog.open) dialog.showModal();
    if ('closedBy' in HTMLDialogElement.prototype) return;
    // Light dismiss for browsers without closedby.
    const onClick = (event: MouseEvent) => {
      if (event.target !== dialog) return;
      const r = dialog.getBoundingClientRect();
      const inside =
        event.clientX >= r.left && event.clientX <= r.right && event.clientY >= r.top && event.clientY <= r.bottom;
      if (!inside) dialog.close();
    };
    dialog.addEventListener('click', onClick);
    return () => dialog.removeEventListener('click', onClick);
  }, []);

  return (
    <dialog ref={ref} aria-labelledby={titleId} onClose={onClose} {...{ closedby: 'any' }}>
      <div className="flex flex-col gap-4 p-5">
        <div className="flex items-center justify-between gap-3">
          <h2 id={titleId} className="text-lg font-semibold">
            {title}
          </h2>
          <button type="button" className="btn-quiet" onClick={() => ref.current?.close()}>
            Close
          </button>
        </div>
        {children}
      </div>
    </dialog>
  );
}

export function Avatar({ name, asset, size = 'size-11' }: { name: string; asset?: string | null; size?: string }) {
  const base = `${size} shrink-0 rounded-full`;
  const src = avatarSrc(name, asset);
  if (src) return <img src={src} alt="" className={`${base} object-cover`} />;
  return (
    <span aria-hidden className={`${base} grid place-items-center bg-variant font-semibold text-accent`}>
      {name.trim().charAt(0).toUpperCase()}
    </span>
  );
}

export function ErrorNote({ code, children }: { code: string | null | undefined; children?: ReactNode }) {
  if (!code) return null;
  return (
    <div role="alert" className="flex items-center justify-between gap-3 rounded-xl border border-danger-border bg-danger-bg px-3 py-2 text-sm text-danger">
      <span>{errorMessage(code)}</span>
      {children}
    </div>
  );
}

/** Runs one async action at a time and keeps its error. */
export function useAction() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const run = async (action: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      return true;
    } catch (e) {
      setError((e as Error).message);
      return false;
    } finally {
      setBusy(false);
    }
  };
  return { busy, error, run };
}
