// The runner executes the agent; the session holds the conversation history.
import { createInterface } from 'node:readline/promises';
import { InMemoryRunner, isFinalResponse } from '@google/adk';
import { createEdward } from './agent.ts';
import { buildRag } from './setup.ts';

const appName = 'adk-lab';
const userId = 'local-user';

// RAG=callback (default), RAG=tool or RAG=off.
const agent = createEdward(await buildRag(process.env.RAG || 'callback'));
const runner = new InMemoryRunner({ agent, appName });
// In memory only: the history is lost when the process exits.
const session = await runner.sessionService.createSession({ appName, userId });

const rl = createInterface({ input: process.stdin, output: process.stdout, prompt: 'you> ' });
rl.prompt();

for await (const line of rl) {
  const text = line.trim();
  if (text) {
    try {
      const events = runner.runAsync({
        userId,
        sessionId: session.id,
        newMessage: { role: 'user', parts: [{ text }] },
      });
      // One turn produces a stream of events; print only errors and the final reply.
      for await (const event of events) {
        if (event.errorCode) {
          console.error(`error ${event.errorCode}: ${event.errorMessage}`);
        } else if (isFinalResponse(event)) {
          const reply = event.content?.parts?.map((part) => part.text ?? '').join('');
          if (reply) console.log(`edward> ${reply}`);
        }
      }
    } catch (error) {
      console.error(error instanceof Error ? error.message : error);
    }
  }
  rl.prompt();
}
