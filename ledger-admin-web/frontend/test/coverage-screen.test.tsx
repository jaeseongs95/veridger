// SPDX-License-Identifier: AGPL-3.0-or-later
// The record coverage: how far the test cases check the records, and what each count is made of.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage, openRow, sample, withProps } from "./page";

veridgerKind("UNIT");

const region = (name: string | RegExp) => screen.getByRole("region", { name });
const at = (link: HTMLElement) => new URL(link.getAttribute("href")!, "http://console.test");

const row = (id: string, standing: string, changes: Record<string, unknown> = {}) => ({
  kind: "TASK", id, title: `title of ${id}`, standing, regression: null, waiverReason: null, cases: 2, casesLeftOut: 0, droppedItems: 0, itemsWithoutCase: 0, recheck: 0, returnedResults: 0, ...changes,
});
const records = [row("T-1", "CONFIRMED"), row("T-2", "FAILED", { casesLeftOut: 1, itemsWithoutCase: 3, waiverReason: "No bench", regression: false, returnedResults: 2, recheck: 1, droppedItems: 1 })];
const kinds = [{ kind: "TASK", rows: records, counts: { CONFIRMED: 1, FAILED: 1 }, leftOut: 1, returnedResults: 2 }];
const named = (rows: { kind: string; id: string }[]) => rows.map(({ kind, id }) => ({ kind, id }));

async function coverage(props: Record<string, unknown> = {}) {
  const page = await sample("coverage");
  return withProps(page, { coverage: { kinds }, rows: named(records), ...props });
}

test("every count of the coverage opens what it counts, and the rows that need work come first", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8476", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    const { user } = await openPage(await coverage(), { device });

    const counts = region("By kind");
    expect(counts.textContent).toContain("Confirmed records 1 / 2");
    expect(at(within(counts).getByRole("link", { name: /Failed/ })).searchParams.get("standing")).toBe("FAILED");
    expect(at(within(counts).getByRole("link", { name: /Left out/ })).searchParams.get("list")).toBe("LEFT_OUT");
    expect(at(within(counts).getByRole("link", { name: /Results before a return/ })).searchParams.get("list")).toBe("RETURNED_RESULTS");
    const rows = within(region("Records")).getAllByRole("button", { name: /title of T-/ }).map((one) => one.textContent!.match(/title of T-\d/)![0]);
    expect(rows).toEqual(["title of T-2", "title of T-1"]);
    const failed = await openRow(user, /title of T-2/);
    for (const [name, list] of [[/^Cases/, "CASES"], [/not counted/, "CASES_LEFT_OUT"], [/from before the return/, "RETURNED_RESULTS"], [/item\(s\) without a case/, "ITEMS_WITHOUT_CASE"], [/item that changed/, "RECHECK"], [/taken out of the text/, "DROPPED_ITEMS"]] as const) {
      const address = at(within(failed).getByRole("link", { name }));
      expect(address.searchParams.get("list")).toBe(list);
      expect(address.searchParams.get("record")).toBe("T-2");
    }
    expect(failed.textContent).toContain("No case linked to the issue itself");
    expect(failed.textContent).toContain("Completed without tests: No bench");
  }
}));

test("the list behind a count names its cases with the commit of the last result, and can be closed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8477", async () => {
  const last = { caseId: "CASE-1", outcome: "PASS", runId: "RUN-1", runNo: 1, commit: "a5cbc5d04bea07e724f48d440b20abceeb86357d", publishedAt: "2026-12-27T23:00:00Z" };
  const { user, sent } = await openPage(await coverage({ listing: "CASES", listedRecord: "T-2", entries: [{ entity: "task", record: "T-2", caseId: "CASE-1", last, text: null, state: null }] }));

  const list = await screen.findByRole("dialog", { name: /^Cases that count — T-2/ });
  expect(within(list).getByRole("link", { name: "CASE-1" })).toBeDefined();
  expect(list.textContent).toContain("a5cbc5d04");
  await user.click(within(list).getByRole("button", { name: "Close" }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(new URL(sent[0]!.url, "http://console.test").searchParams.get("list"), "closing asks for the page without the list").toBeNull();
}));

test("an empty list and an empty narrowed table say that nothing is counted", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8478", async () => {
  await openPage(await coverage({ rows: [], standing: "FAILED", listing: "LEFT_OUT", entries: [] }));

  expect(screen.getByText("Nothing is in this list.")).toBeDefined();
  expect(screen.getByText("No record is counted here.")).toBeDefined();
  // the list lies over the page in a popup, so the page behind it is hidden from the reader until it closes
  expect(within(screen.getByRole("region", { name: "Records", hidden: true })).getByRole("link", { name: "Reset filters", hidden: true })).toBeDefined();
}));

test("a milestone that the project does not have stays chosen and is said so, and another one can be chosen", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8479", async () => {
  const { user, sent } = await openPage(await coverage({ milestone: "9.9.9", milestoneListed: false, coverage: null, rows: [] }));

  expect(screen.getByText("The project has no milestone 9.9.9. Choose another milestone.")).toBeDefined();
  const select = screen.getByRole("combobox", { name: "Milestone" }) as HTMLSelectElement;
  expect(select.value).toBe("9.9.9");
  await user.selectOptions(select, "");
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(new URL(sent[0]!.url, "http://console.test").searchParams.get("milestone") ?? "").toBe("");
}));

test("a record of a kind without a page of its own opens its counts with no link to a record", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8690", async () => {
  const rule = row("RULE-1", "FAILED", { kind: "RULE" });
  const { user } = await openPage(await coverage({ milestone: null, coverage: { kinds: [{ kind: "RULE", rows: [rule], counts: { FAILED: 1 }, leftOut: 0, returnedResults: 0 }] }, rows: named([rule]) }), { device: "phone" });

  const opened = await openRow(user, /title of RULE-1/);

  expect(within(opened).getByRole("link", { name: /^Cases/ })).toBeTruthy();
  expect(within(opened).queryByRole("link", { name: /^Open:/ })).toBeNull();
}));
