// Best-effort helpers for walking and clearing a user's chat-images folder.
// Layout is <userId>/<sessionId>/<file>; Storage list() is not recursive and
// is paginated, and folder entries come back with id === null.

export interface StorageEntry {
  name: string;
  id: string | null;
}
export type ListFn = (prefix: string, offset: number) => Promise<StorageEntry[]>;

export const PAGE_SIZE = 100;
export const REMOVE_BATCH = 1000;

// A failing page is logged and ends that folder; what was already collected is kept.
async function listAll(
  list: ListFn,
  prefix: string,
  log: (m: string) => void,
): Promise<StorageEntry[]> {
  const items: StorageEntry[] = [];
  try {
    for (let offset = 0;; offset += PAGE_SIZE) {
      const page = await list(prefix, offset);
      items.push(...page);
      if (page.length < PAGE_SIZE) break;
    }
  } catch (e) {
    log(`delete-account: listing "${prefix}" failed: ${e instanceof Error ? e.message : String(e)}`);
  }
  return items;
}

export async function collectImagePaths(
  list: ListFn,
  userId: string,
  log: (m: string) => void,
): Promise<string[]> {
  const paths: string[] = [];
  for (const entry of await listAll(list, userId, log)) {
    if (entry.id !== null) {
      paths.push(`${userId}/${entry.name}`);
      continue;
    }
    for (const file of await listAll(list, `${userId}/${entry.name}`, log)) {
      if (file.id !== null) paths.push(`${userId}/${entry.name}/${file.name}`);
    }
  }
  return paths;
}

// Attempts every batch; throws the first error afterwards.
export async function removeInBatches(
  remove: (batch: string[]) => Promise<void>,
  paths: string[],
  batchSize = REMOVE_BATCH,
): Promise<void> {
  let first: unknown;
  let failed = false;
  for (let i = 0; i < paths.length; i += batchSize) {
    try {
      await remove(paths.slice(i, i + batchSize));
    } catch (e) {
      if (!failed) {
        failed = true;
        first = e;
      }
    }
  }
  if (failed) throw first;
}
