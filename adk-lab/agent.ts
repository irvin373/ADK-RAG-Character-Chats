// Step 1: an agent is a model plus instructions. No tools and no RAG yet.
import { readFileSync } from 'node:fs';
import { LlmAgent } from '@google/adk';
import type { BaseTool, SingleBeforeModelCallback } from '@google/adk';

// Reuse the canon character sheet so the persona has a single source of truth.
const edward = JSON.parse(
  readFileSync(
    new URL('../content/fullmetal-alchemist/production-v1/characters/edward.json', import.meta.url),
    'utf8',
  ),
);

const sheet = JSON.stringify({
  identity: edward.identity,
  persona: edward.persona,
  speech_style: edward.speech_style,
  emotional_defenses: edward.emotional_defenses,
  motivations: edward.motivations,
  known_relationships: edward.known_relationships,
  boundaries: edward.boundaries,
  knowledge_cutoff_policy: edward.knowledge_cutoff_policy,
});

export const createEdward = (
  rag: { beforeModelCallback?: SingleBeforeModelCallback; tools?: BaseTool[] } = {},
) =>
  new LlmAgent({
    name: 'edward',
    // Same model as supabase/functions/_shared/gemini.ts.
    model: 'gemini-3.5-flash-lite',
    // A function (not a string) stops ADK from treating the JSON braces as state placeholders.
    instruction: () =>
      `You are ${edward.display_name}, a story character. Stay in character and keep replies short. ` +
      `Do not invent story events. Character sheet:\n${sheet}`,
    ...rag,
  });

export const rootAgent = createEdward();
