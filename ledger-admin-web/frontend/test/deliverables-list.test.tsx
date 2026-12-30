// SPDX-License-Identifier: AGPL-3.0-or-later
// The menu entry and the list of the deliverables.
import { screen, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage, type PageData, sample } from "./page";

veridgerKind("INT");

const rows = [
  { id: 7, target: "spec", targetId: "STUDIO-S-0001", projectId: "STUDIO", targetTitle: "A spec", kind: "document", summary: "Spec document", checkResult: null, attachmentId: null, by: "codex:x", at: "2026-11-20T10:00:00Z" },
  { id: 6, target: "issue", targetId: "STUDIO-I-0001", projectId: "STUDIO", targetTitle: "An issue", kind: "code_change", summary: "Fixed the <script>alert(1)</script> issue", checkResult: "passed", attachmentId: "1452c760-a57b-4ecc-aa38-4f012e3814e5", by: "codex:x", at: "2026-11-19T10:00:00Z" },
];

async function list(change: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("deliverables");
  const present = page.props.page as Record<string, unknown>;
  return { ...page, props: { ...page.props, page: { ...present, items: rows, matchingCount: rows.length, nextCursor: null, truncated: false }, ...change } };
}

const menu = () => screen.getByRole("navigation", { name: "Main navigation" });
const current = () => menu().querySelector('[aria-current="page"]')?.textContent;

test(
  "the menu has the deliverables before the history and marks them on their pages only",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7615", async () => {
    await openPage(await list());
    const names = within(menu()).getAllByRole("link").map((link) => link.textContent);
    expect(names.indexOf("Deliverables")).toBeGreaterThanOrEqual(0);
    expect(names.indexOf("Deliverables")).toBeLessThan(names.indexOf("History"));
    expect(current()).toBe("Deliverables");

    await openPage("deliverable");
    expect(current()).toBe("Deliverables");

    await openPage("history");
    expect(current()).toBe("History");

    await openPage(await list(), { app: { locale: "ko" } });
    expect(screen.getByRole("heading", { level: 1, name: "산출물" })).toBeDefined();
  }),
);

test("each row links its deliverable and its target and tells the check or that there is none", veridgerCase("PG_LEDGER_MCP-TC-INT-10539", async () => {
  await openPage(await list());
  const table = screen.getByRole("table", { name: "Deliverables" });
  const [, spec, issue] = within(table).getAllByRole("row");
  expect(within(spec!).getByRole("link", { name: "Spec document" }).getAttribute("href")).toContain("/deliverables/7?from=");
  expect(within(spec!).getAllByText("None"), "no check and no file").toHaveLength(2);
  expect(within(issue!).getByRole("link", { name: "STUDIO-I-0001" })).toBeDefined();
  expect(within(issue!).getByText("Passed")).toBeDefined();
  expect(table.querySelector("script")).toBeNull();
  const files = "/attachments/1452c760-a57b-4ecc-aa38-4f012e3814e5/details";
  expect(within(spec!).queryByRole("link", { name: /^(View|Download):/ })).toBeNull();
  expect(within(issue!).getByRole("link", { name: /^View:/ }).getAttribute("href")).toBe(files);
  expect(within(issue!).getByRole("link", { name: /^Download:/ }).getAttribute("href")).toBe(`${files}?preview=false`);
}));

test.each(["tablet", "phone"] as const)("the list opens a deliverable on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10540", async (device) => {
  await openPage(await list(), { device });
  expect(screen.getAllByRole("link", { name: /Spec document/ })[0]!.getAttribute("href")).toContain("/deliverables/7");
}));

test("a filtered list without a match offers to take the filters back", veridgerCase("PG_LEDGER_MCP-TC-INT-10541", async () => {
  await openPage(await list({ page: { items: [], truncated: false, nextCursor: null, matchingCount: 0 }, hasFilters: true, resetHref: "/deliverables?project=STUDIO" }));
  expect(screen.getByText("No items match the current filters.")).toBeDefined();
  expect(screen.getByRole("link", { name: "Reset filters" }).getAttribute("href")).toBe("/deliverables?project=STUDIO");
}));
