// SPDX-License-Identifier: AGPL-3.0-or-later
// The kept pages on the disk of the browser (IndexedDB). Without it, as in some private windows, they live as long as the document.
// Every clearing raises a generation number in the database; a page is written only if that number is still the one from when the
// page was asked for, checked in the same transaction, so that no other tab's clearing is overtaken.

const DATABASE = "veridger-pages";
const PAGES = "pages";
const META = "meta";
const GENERATION = "generation";

let opened: Promise<IDBDatabase> | null = null;
/** A clearing failed: what is on the disk may be what should be gone, so it is not used until a clearing succeeds. */
let distrusted = false;

const refused = (error: DOMException | null) => error ?? new Error("the browser refused its database");

const settled = <T>(request: IDBRequest<T>) =>
  new Promise<T>((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(refused(request.error));
  });

function database(): Promise<IDBDatabase> {
  opened ??= new Promise((resolve, reject) => {
    const request = indexedDB.open(DATABASE, 2);
    request.onupgradeneeded = () => {
      for (const name of [PAGES, META]) if (!request.result.objectStoreNames.contains(name)) request.result.createObjectStore(name);
    };
    request.onsuccess = () => {
      const found = request.result;
      found.onclose = () => (opened = null);
      found.onversionchange = () => {
        found.close();
        opened = null;
      };
      resolve(found);
    };
    request.onerror = () => reject(refused(request.error));
  });
  return opened;
}

/** One transaction over both stores. A connection that broke is opened again and the work is done once more. */
async function run<T>(mode: IDBTransactionMode, work: (pages: IDBObjectStore, meta: IDBObjectStore) => Promise<T>): Promise<{ value: T } | null> {
  if (typeof indexedDB === "undefined") return null;
  for (let attempt = 1; attempt <= 2; attempt += 1) {
    try {
      const transaction = (await database()).transaction([PAGES, META], mode);
      const done = new Promise<void>((resolve, reject) => {
        transaction.oncomplete = () => resolve();
        transaction.onabort = () => reject(refused(transaction.error));
      });
      // together: whichever fails first is told, and the other one is not left without a handler
      const [value] = await Promise.all([work(transaction.objectStore(PAGES), transaction.objectStore(META)), done]);
      return { value };
    } catch (failure) {
      opened = null;
      console.error(attempt === 1 ? "the kept pages are opened again" : "the pages could not be kept on the disk", failure);
    }
  }
  return null;
}

const generationIn = async (meta: IDBObjectStore) => ((await settled(meta.get(GENERATION))) as number | undefined) ?? 0;

export async function generation(): Promise<number | null> {
  return (await run("readonly", (_, meta) => generationIn(meta)))?.value ?? null;
}

export async function clearDisk(): Promise<void> {
  if (typeof indexedDB === "undefined") return;
  const cleared = await run("readwrite", async (pages, meta) => {
    const next = (await generationIn(meta)) + 1;
    await Promise.all([settled(meta.put(next, GENERATION)), settled(pages.clear())]);
  });
  distrusted = !cleared;
}

export async function writeDisk(url: string, entry: object, expected: Promise<number | null>): Promise<void> {
  const asked = await expected;
  if (asked === null || distrusted) return;
  await run("readwrite", async (pages, meta) => {
    if ((await generationIn(meta)) === asked) await settled(pages.put(entry, url));
  });
}

export async function removeFromDisk(url: string): Promise<void> {
  await run("readwrite", (pages) => settled(pages.delete(url)));
}

/** What is on the disk and still wanted, by address; the rest is deleted. */
export async function readDisk<T>(wanted: (entry: T) => boolean): Promise<[string, T][]> {
  if (distrusted) return [];
  const found = await run("readwrite", async (pages) => {
    const [keys, entries] = await Promise.all([settled(pages.getAllKeys()), settled(pages.getAll() as IDBRequest<T[]>)]);
    const kept: [string, T][] = [];
    const gone: Promise<unknown>[] = [];
    entries.forEach((entry, index) => {
      const url = String(keys[index]);
      if (wanted(entry)) kept.push([url, entry]);
      else gone.push(settled(pages.delete(url)));
    });
    await Promise.all(gone);
    return kept;
  });
  return found?.value ?? [];
}

export function closeDisk(): void {
  void opened?.then((found) => found.close()).catch((failure) => console.error("the kept pages were not open", failure));
  opened = null;
  distrusted = false;
}
