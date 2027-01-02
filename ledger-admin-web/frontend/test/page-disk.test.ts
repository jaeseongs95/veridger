// SPDX-License-Identifier: AGPL-3.0-or-later
// What the kept pages on the disk promise, against a small stand-in for IndexedDB, which jsdom does not have.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { clearDisk, closeDisk, generation, KEPT_PAGES, MAX_AGE_MS, readDisk, writeDisk } from "@/lib/page-disk";
import { standIn } from "./idb";

veridgerKind("UNIT");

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

test("the disk holds no more than the number that is kept, and lets the oldest go", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD01", async () => {
  const now = Date.now();
  for (let index = 0; index <= KEPT_PAGES; index += 1) await writeDisk(`/p${index}`, { at: now - KEPT_PAGES + index }, generation());

  expect(disk.pages.size).toBe(KEPT_PAGES);
  expect(disk.pages.has("/p0")).toBe(false);
  expect(disk.pages.has(`/p${KEPT_PAGES}`)).toBe(true);
}));

test("a write takes out what is older than a sign-in session can live", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD02", async () => {
  await writeDisk("/old", { at: Date.now() - MAX_AGE_MS }, generation());
  await writeDisk("/new", { at: Date.now() }, generation());

  expect([...disk.pages.keys()]).toEqual(["/new"]);
}));

test("a database that another tab holds is not waited for, and its late connection is closed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWD03", async () => {
  vi.spyOn(console, "error").mockImplementation(() => {});
  disk.hold();

  expect(await generation()).toBeNull();
  await writeDisk("/page", { at: Date.now() }, generation());
  expect(await readDisk(() => true)).toEqual([]);
  await clearDisk();

  disk.release();
  expect(disk.closed()).toBe(1);
  // the clearing did not happen, so nothing is read before one does
  expect(await readDisk(() => true)).toEqual([]);
  await clearDisk();
  await writeDisk("/page", { at: Date.now() }, generation());
  expect((await readDisk(() => true)).map(([url]) => url)).toEqual(["/page"]);
}));
