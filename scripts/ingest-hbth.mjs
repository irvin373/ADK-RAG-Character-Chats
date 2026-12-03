#!/usr/bin/env node
// Parses the Hired by the Heir outline DOCX into reviewable draft canon JSON.
//
// Deterministic only: segmentation, speaker attribution and source spans come
// from the document's own structure, never from a model. Atomic facts are left
// for editorial review - nothing here becomes approved canon automatically.
//
//   node scripts/ingest-hbth.mjs --docx <path> [--out <dir>] [--check]

import { createHash } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { execFileSync } from 'node:child_process';
import { pathToFileURL } from 'node:url';

export const EXPECTED_EPISODES = 4;
export const EXPECTED_SCENES = 14;
export const SCENES_PER_EPISODE = [4, 4, 3, 3];

// From the approved spec's canonical seed index. These are the editorial
// summaries; the script supplies text, spans and dialogue around them.
const EVENT_SEED = {
  E01_S01: 'Throne Hall summons; King Argonus impatient; Bradis orders Vikar to find Agon',
  E01_S02: "Vikar finds Agon with a duke's daughter in corridor; Vikar suppresses jealousy",
  E01_S03: 'Agon follows Vikar; Vikar snaps and inadvertently reveals betrothal announcement',
  E01_S04: 'Argonus announces Royal Engagement Ball in three days; Agon must choose future queen',
  E02_S01: 'Agon confronts Argonus and Helena; demands the right to choose bride',
  E02_S02: 'Agon summons Vikar to childhood forest hideout via wisp-fire note',
  E02_S03: 'Agon proposes Vikar pose as bride; Vikar confesses ten years of love and leaves',
  E02_S04: "Enchanted red rose and apology arrive at Vikar's window, signed 'Yours, Agon'",
  E03_S01: 'Academy courtyard; Agon sends communication-stone messages; Vikar avoids him',
  E03_S02: 'Abandoned Academy restroom; Agon confronts Vikar and asks about rose',
  E03_S03: "Vikar agrees to fake-bride plan conditional on Agon's exclusivity; Agon agrees",
  E04_S01: 'King announces Evelyn Lockhart as chosen bride; House Lockhart western granaries',
  E04_S02: 'Agon falsely claims secret intimacy with Vikar to derail marriage; Bradis and Argonus react',
  E04_S03: 'Guards bring Vikar to study; King repeats allegation; Agon silently asks Vikar to save him',
};

const sha256 = (s) => createHash('sha256').update(s, 'utf8').digest('hex');

/** DOCX paragraphs in order, via unzip + XML text extraction. */
export function readParagraphs(docxPath) {
  const xml = execFileSync('unzip', ['-p', docxPath, 'word/document.xml'], {
    encoding: 'utf8',
    maxBuffer: 64 * 1024 * 1024,
  });
  const paras = xml.match(/<w:p[ >][\s\S]*?<\/w:p>/g) ?? [];
  return paras.map((p) => {
    const runs = [...p.matchAll(/<w:t[^>]*>([\s\S]*?)<\/w:t>/g)].map((m) => m[1]).join('');
    return decodeEntities(runs.replace(/<[^>]+>/g, '')).trim();
  });
}

function decodeEntities(s) {
  return s
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');
}

const EPISODE_RE = /^EPISODE\s+(\d+)\s*:\s*(.+)$/i;
const SCENE_RE = /^SCENE\s+(\d+)\s*\.\s*(.+)$/i;
const MARKER_RE = /^\[[A-Z ]+\]$/;
const OS_RE = /^\[([A-Z]+)\s+(OS|VO)\]\s*(.+)$/;
// "VIKAR (parenthetical) line" or "BRADIS Find him." - name is leading caps.
// The optional second word needs 2+ letters: a single capital is the pronoun
// "I" starting the line, and allowing it swallowed "AGON I don't..." into the
// speaker as "AGON I". Real two-word speakers are KING ARGONUS, QUEEN HELENA.
const DIALOGUE_RE = /^([A-Z][A-Z'’]*(?:\s+[A-Z][A-Z'’]+)?)\s+(?:\(([^)]*)\)\s*)?(.+)$/;

/** Classifies one paragraph by the document's own conventions. */
export function classify(text) {
  if (MARKER_RE.test(text)) return { kind: 'marker', text };
  const os = text.match(OS_RE);
  if (os) return { kind: 'inner_monologue', speaker: os[1], text: os[3] };
  const d = text.match(DIALOGUE_RE);
  // A dialogue line's remainder must not itself look like prose starting
  // mid-sentence; requiring the name be short keeps action lines out.
  if (d && d[1].length <= 20 && !/^(THE|A|AN|IN|AT|HE|SHE|IT)$/.test(d[1])) {
    return { kind: 'dialogue', speaker: d[1], parenthetical: d[2] ?? null, text: d[3] };
  }
  return { kind: 'action', text };
}

export function segment(paragraphs) {
  const episodes = [];
  let ep = null;
  let scene = null;

  paragraphs.forEach((text, index) => {
    if (!text) return;
    const e = text.match(EPISODE_RE);
    if (e) {
      ep = { number: Number(e[1]), title: e[2].trim(), scenes: [], logline: '' };
      episodes.push(ep);
      scene = null;
      return;
    }
    const s = text.match(SCENE_RE);
    if (s && ep) {
      scene = {
        number: Number(s[1]),
        title: s[2].trim(),
        paragraphStart: index,
        paragraphEnd: index,
        lines: [],
      };
      ep.scenes.push(scene);
      return;
    }
    if (!ep) return;
    if (!scene) {
      // Between the episode heading and scene 1: the logline block.
      if (!MARKER_RE.test(text)) ep.logline += (ep.logline ? ' ' : '') + text;
      return;
    }
    scene.paragraphEnd = index;
    scene.lines.push({ index, ...classify(text) });
  });

  return episodes;
}

export function verify(episodes) {
  const problems = [];
  if (episodes.length !== EXPECTED_EPISODES) {
    problems.push(`expected ${EXPECTED_EPISODES} episodes, parsed ${episodes.length}`);
  }
  const total = episodes.reduce((n, e) => n + e.scenes.length, 0);
  if (total !== EXPECTED_SCENES) {
    problems.push(`expected ${EXPECTED_SCENES} scenes, parsed ${total}`);
  }
  episodes.forEach((e, i) => {
    const want = SCENES_PER_EPISODE[i];
    if (want !== undefined && e.scenes.length !== want) {
      problems.push(`episode ${e.number}: expected ${want} scenes, parsed ${e.scenes.length}`);
    }
  });
  return problems;
}

export const eventId = (ep, sc) => `E${String(ep).padStart(2, '0')}_S${String(sc).padStart(2, '0')}`;

export function buildEvent(episode, scene, paragraphs) {
  const id = eventId(episode.number, scene.number);
  const body = paragraphs.slice(scene.paragraphStart, scene.paragraphEnd + 1).join('\n');
  const speakers = [...new Set(scene.lines.filter((l) => l.speaker).map((l) => l.speaker))];

  return {
    id,
    episode: episode.number,
    scene: scene.number,
    title: scene.title,
    summary: EVENT_SEED[id] ?? '',
    participants: speakers,
    location: scene.title,
    chronology_order: 0, // assigned below, across the whole document
    unlock_episode: episode.number,
    source_spans: [
      {
        episode: episode.number,
        scene: scene.number,
        paragraph_start: scene.paragraphStart,
        paragraph_end: scene.paragraphEnd,
        text_hash: sha256(body),
      },
    ],
    dialogue: scene.lines
      .filter((l) => l.kind === 'dialogue' || l.kind === 'inner_monologue')
      .map((l) => ({
        paragraph: l.index,
        speaker: l.speaker,
        kind: l.kind,
        parenthetical: l.parenthetical ?? null,
        quote_text: l.text,
      })),
    narration: scene.lines.filter((l) => l.kind === 'action').map((l) => ({
      paragraph: l.index,
      text: l.text,
    })),
    // Left for editorial review. Nothing is published from this script.
    atomic_facts: [],
    character_perspectives: [],
    status: 'draft',
    review_notes: EVENT_SEED[id]
      ? []
      : ['No approved summary for this id - confirm the scene mapping before review.'],
  };
}

function main() {
  const args = process.argv.slice(2);
  const arg = (name, fallback) => {
    const i = args.indexOf(name);
    return i >= 0 ? args[i + 1] : fallback;
  };
  const check = args.includes('--check');
  const docx = arg('--docx');
  const outDir = arg('--out', 'content/hired-by-the-heir/production-v1');

  if (!docx) {
    console.error('usage: node scripts/ingest-hbth.mjs --docx <path> [--out <dir>] [--check]');
    process.exit(2);
  }

  const bytes = readFileSync(docx);
  const docHash = createHash('sha256').update(bytes).digest('hex');
  const paragraphs = readParagraphs(docx);
  const episodes = segment(paragraphs);

  const problems = verify(episodes);
  if (problems.length > 0) {
    console.error('Parse does not match the approved shape:');
    for (const p of problems) console.error(`  - ${p}`);
    process.exit(1);
  }

  const events = [];
  let order = 0;
  for (const episode of episodes) {
    for (const scene of episode.scenes) {
      const e = buildEvent(episode, scene, paragraphs);
      e.chronology_order = ++order;
      events.push(e);
    }
  }

  console.log(`  document    ${docx}`);
  console.log(`  sha256      ${docHash.slice(0, 16)}...`);
  console.log(`  paragraphs  ${paragraphs.length}`);
  console.log(`  episodes    ${episodes.length}  scenes ${events.length}`);
  const dialogue = events.reduce((n, e) => n + e.dialogue.length, 0);
  const narration = events.reduce((n, e) => n + e.narration.length, 0);
  console.log(`  dialogue    ${dialogue} lines, narration ${narration} paragraphs`);
  const missing = events.filter((e) => !e.summary).map((e) => e.id);
  if (missing.length > 0) console.log(`  NO SUMMARY  ${missing.join(', ')}`);

  if (check) {
    console.log('\n  --check: nothing written.');
    for (const e of events) {
      console.log(`    ${e.id}  ep${e.episode}.${e.scene}  ${e.dialogue.length} lines  ${e.title}`);
    }
    return;
  }

  mkdirSync(join(outDir, 'events'), { recursive: true });
  for (const e of events) {
    writeFileSync(join(outDir, 'events', `${e.id}.json`), JSON.stringify(e, null, 2) + '\n');
  }

  const manifest = {
    series_slug: 'hired-by-the-heir',
    version_label: 'production-v1',
    status: 'draft',
    source_document: {
      filename: docx.split('/').pop(),
      sha256: docHash,
      source_type: 'docx',
    },
    counts: { episodes: episodes.length, scenes: events.length, dialogue, narration },
    episodes: episodes.map((e) => ({
      number: e.number,
      title: e.title,
      logline: e.logline,
      scenes: e.scenes.length,
    })),
    generated_at: new Date().toISOString(),
    generator: 'scripts/ingest-hbth.mjs',
  };
  writeFileSync(join(outDir, 'manifest.json'), JSON.stringify(manifest, null, 2) + '\n');

  console.log(`\n  wrote ${events.length} draft events + manifest.json to ${outDir}`);
  console.log('  all records are status=draft - review before publishing.');
}

const invokedDirectly =
  process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href;
if (invokedDirectly) main();
