// SPDX-License-Identifier: AGPL-3.0-or-later
// What the kept pages on the disk promise, against a small stand-in for IndexedDB, which jsdom does not have.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { clearDisk, closeDisk, generation, readDisk, writeDisk } from "@/lib/page-disk";

veridgerKind("UNIT");

/** Stores in memory. A request ends in a later microtask, and its transaction once none is left. */
function standIn() {
  const stores: Record<string, Map<unknown, unknown>> = { pages: new Map(), meta: new Map() };
  let broken = 0;
  const database = {
    objectStoreNames: { contains: (name: string) => name in stores },
    close() {},
    transaction() {
      if (broken > 0) {
        broken -= 1;
        throw new Error("the connection is closed");
      }
      const transaction: { oncomplete?: () => void; onabort?: () => void; objectStore: (name: string) => object } = {
        objectStore: (name) => {
          const store = stores[name]!;
          return {
            get: (key: unknown) => request(() => store.get(key)),
            put: (value: unknown, key: unknown) => request(() => store.set(key, value)),
            delete: (key: unknown) => request(() => store.delete(key)),
            clear: () => request(() => store.clear()),
            getAll: () => request(() => [...store.values()]),
            getAllKeys: () => request(() => [...store.keys()]),
          };
        },
      };
      setImmediate(() => transaction.oncomplete?.());
      return transaction;
    },
  };
  function request(work: () => unknown) {
    const asked: { onsuccess?: () => void; result?: unknown } = {};
    queueMicrotask(() => {
      asked.result = work();
      asked.onsuccess?.();
    });
    return asked;
  }
  return {
    open: () => request(() => database),
    break: (times: number) => void (broken = times),
    pages: stores["pages"]!,
  };
}

let disk: ReturnType<typeof standIn>;

beforeEach(() => {
  disk = standIn();
  Object.defineProperty(globalThis, "indexedDB", { configurable: true, value: disk });
});

afterEach(() => {
  closeDisk();
  Reflect.deleteProperty(globalThis, "indexedDB");
});

test("a page is written only when nothing was cleared since it was asked for", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8916", async () => {
  await writeDisk("/first", { page: 1 }, generation());
  expect(await readDisk(() => true)).toEqual([["/first", { page: 1 }]]);

  const asked = generation();
  await asked;
  await clearDisk();
  await writeDisk("/late", { page: 2 }, asked);

  expect(await readDisk(() => true)).toEqual([]);
}));

test("what is not wanted any more is deleted as it is read", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8917", async () => {
  await writeDisk("/old", { old: true }, generation());

  expect(await readDisk(() => false)).toEqual([]);
  expect(disk.pages.size).toBe(0);
}));

test("a broken connection is opened again, and one that stays broken is tried again the next time", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8918", async () => {
  const logged = vi.spyOn(console, "error").mockImplementation(() => {});
  disk.break(1);
  expect(await generation()).toBe(0);
  expect(logged).toHaveBeenCalledTimes(1);

  disk.break(2);
  expect(await generation()).toBeNull();
  expect(await generation()).toBe(0);
}));

test("after a clearing that failed, nothing is read until one succeeds", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8919", async () => {
  vi.spyOn(console, "error").mockImplementation(() => {});
  await writeDisk("/secret", { page: 1 }, generation());
  disk.break(2);
  await clearDisk();

  expect(await readDisk(() => true)).toEqual([]);
  await clearDisk();
  await writeDisk("/next", { page: 2 }, generation());
  expect(await readDisk(() => true)).toEqual([["/next", { page: 2 }]]);
}));
