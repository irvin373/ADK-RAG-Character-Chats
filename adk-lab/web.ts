// Web chat: one runner per RAG mode, built on first use.
import { AsyncLocalStorage } from 'node:async_hooks';
import { InMemoryRunner, isFinalResponse } from '@google/adk';
import { createEdward } from './agent.ts';
import { createWebServer } from './server.ts';
import type { Mode, TurnInput, TurnResult } from './server.ts';
import { buildRag } from './setup.ts';

const appName = 'adk-lab';
const userId = 'local-user';
const port = Number(process.env.PORT || 8787);

// Collects the [rag] / [tool] lines of the turn that produced them.
const turnLogs = new AsyncLocalStorage<string[]>();
const runners = new Map<Mode, InMemoryRunner>();

async function runnerFor(mode: Mode) {
  let runner = runners.get(mode);
  if (!runner) {
    const rag = await buildRag(mode, (line) => turnLogs.getStore()?.push(line));
    runner = new InMemoryRunner({ agent: createEdward(rag), appName });
    runners.set(mode, runner);
  }
  return runner;
}

async function chat({ message, mode, sessionId }: TurnInput): Promise<TurnResult> {
  const runner = await runnerFor(mode);
  const id = sessionId ?? (await runner.sessionService.createSession({ appName, userId })).id;
  const logs: string[] = [];
  let reply = '';

  await turnLogs.run(logs, async () => {
    const events = runner.runAsync({
      userId,
      sessionId: id,
      newMessage: { role: 'user', parts: [{ text: message }] },
    });
    for await (const event of events) {
      if (event.errorCode) throw new Error(`${event.errorCode}: ${event.errorMessage}`);
      if (isFinalResponse(event)) {
        reply += event.content?.parts?.map((part) => part.text ?? '').join('') ?? '';
      }
    }
  });
  return { sessionId: id, reply, logs };
}

createWebServer(chat).listen(port, '127.0.0.1', () => console.log(`http://127.0.0.1:${port}`));
