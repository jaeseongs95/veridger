// SPDX-License-Identifier: AGPL-3.0-or-later
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { dialog, openPage, openPart, openRow, type PageData, sample } from "./page";

veridgerKind("INT");

const row = (changes: Record<string, unknown>) => ({
  id: 241, at: "2026-12-29T02:00:00Z", authorId: "claude:3f2a9c71-5b1e-4c8e-9d42-7ab0c1e55d10", entity: "issue", entityId: "STUDIO-I-0060", op: "TRANSITION", fromState: "OPEN", toState: "RESOLVED",
  changes: { text: '{"status": ["OPEN", "RESOLVED"]}' }, beforeData: null, reason: "reported as resolved", evidenceUri: null, attachmentId: null, ownerKey: null, ...changes,
});

/** The history with these rows; the server names no page of its own for them. */
async function history(rows: ReturnType<typeof row>[], props: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("history");
  page.props.page = { ...(page.props.page as object), items: rows, matchingCount: rows.length };
  page.props.itemHrefs = {};
  page.props.itemProjects = Object.fromEntries(rows.map((one) => [one.id, "STUDIO"]));
  page.props.paging = { limit: 50, number: 1, previousHref: null, nextHref: null };
  Object.assign(page.props, props);
  return page;
}

const lineOf = (number: number) => screen.getByText(new RegExp(`^#${number}\\b`)).closest("tr")!;
const links = () => screen.queryAllByRole("link").map((link) => link.getAttribute("href"));

test("each change links the record that it changed, by the id of that record, and shows the number of the change apart from it", veridgerCase("PG_LEDGER_MCP-TC-INT-9763", async () => {
  const records = [
    [11, "issue", "STUDIO-I-0001", "/issues/STUDIO-I-0001"],
    [12, "spec", "STUDIO-S-0001", "/specs/detail?id=STUDIO-S-0001"],
    [13, "task", "STUDIO-T-0001", "/tasks/detail?id=STUDIO-T-0001"],
    [14, "adr", "STUDIO-ADR-0001", "/adrs/STUDIO-ADR-0001"],
  ] as const;
  await openPage(await history(records.map(([id, entity, entityId]) => row({ id, entity, entityId }))));

  for (const [number, , id, address] of records) {
    const line = lineOf(number);
    expect(within(line).getByRole("link", { name: new RegExp(`^#${number}\\s*${id}$`) }).getAttribute("href")).toBe(address);
  }
}));

test("a change of a deliverable links the record that the deliverable belongs to", veridgerCase("PG_LEDGER_MCP-TC-INT-10557", async () => {
  await openPage(await history([row({ id: 74, entity: "deliverable", entityId: "task:STUDIO-T-0034@7", op: "CREATE", fromState: null, toState: null })]));

  expect(within(lineOf(74)).getByRole("link", { name: /^#74\s*STUDIO-T-0034$/ }).getAttribute("href")).toBe("/tasks/detail?id=STUDIO-T-0034");
}));

test.each([["en", "Target"], ["ko", "대상"]])("in %s the history names the project of a change and titles the columns of the number and of the kind", veridgerCase("PG_LEDGER_MCP-TC-INT-10558", async (locale, kind) => {
  const page = await history([row({})], { filter: { project: null, entity: "issue", entityId: "STUDIO-I-0060", op: null, authorId: null, milestone: null } });
  await openPage(page, { app: { locale } });

  expect(screen.getByRole("columnheader", { name: "#" })).toBeDefined();
  expect(screen.getByRole("columnheader", { name: kind })).toBeDefined();
  expect(within(lineOf(241)).getByRole("link", { name: "스튜디오 편집기" }).getAttribute("href")).toBe("/history?project=STUDIO");
}));

/** Opens the change of one history row in its panel. */
async function opened(changes: Record<string, unknown>) {
  const { user } = await openPage(await history([row(changes)]));
  await user.click(screen.getByRole("button", { name: "reported as resolved" }));
  return { user, box: await dialog(/^#241/) };
}

test("an http or https evidence address is a link, on the history and on an observed case", veridgerCase("PG_LEDGER_MCP-TC-INT-7820", async () => {
  for (const address of ["https://x.example/e", "http://x.example/e"]) {
    const { box } = await opened({ evidenceUri: address });
    expect(within(box).getByRole("link", { name: address }).getAttribute("href")).toBe(address);

    const page = await openPage(await observed(address));
    await openPart(page.user, "Observed cases");
    expect(within(await openRow(page.user, /^seen/)).getByRole("link", { name: address }).getAttribute("href")).toBe(address);
  }
}));

test("an evidence address of any other scheme stays text and never becomes a link", veridgerCase("PG_LEDGER_MCP-TC-INT-7821", async () => {
  for (const address of ["javascript:alert(1)", "data:text/html,x", "file:///etc/passwd"]) {
    const { box } = await opened({ evidenceUri: address });
    expect(within(box).getByText(address).closest("a")).toBeNull();

    const page = await openPage(await observed(address));
    await openPart(page.user, "Observed cases");
    expect(within(await openRow(page.user, /^seen/)).getByText(address).closest("a")).toBeNull();
    expect(links()).not.toContain(address);
  }
}));

/** The page of an issue with one observed case that has this evidence. */
async function observed(evidence: string): Promise<PageData> {
  const page = await sample("issue");
  page.props.issue = {
    ...(page.props.issue as object),
    cases: [{ observation: "seen", by: "codex:audit", at: "2026-11-16T00:00:00Z", observedAt: "2026-11-16T00:00:00Z", evidence, attachmentId: null }],
  };
  return page;
}

test("the panel of a change shows each field before and after, copies the change and leads to the record", veridgerCase("PG_LEDGER_MCP-TC-INT-10559", async () => {
  const { user, box } = await opened({ changes: { text: '{"status": ["OPEN", "RESOLVED"], "title": ["Old title", "New title"]}' }, beforeData: { text: "not a document" } });

  // the change of the state stands once, in the words of the screens; another field has its name, before and after
  expect(box.textContent).toContain("Open");
  expect(box.textContent).toContain("Resolved");
  expect(within(box).queryByText("Status")).toBeNull();
  expect(within(box).getByText("Title")).toBeDefined();
  expect(box.textContent).toMatch(/Before\s*Old title/);
  expect(box.textContent).toMatch(/After\s*New title/);
  expect(box.textContent).toContain("not a document");
  expect(within(box).getByRole("link", { name: "Open STUDIO-I-0060" }).getAttribute("href")).toBe("/issues/STUDIO-I-0060");
  await user.click(within(box).getByRole("button", { name: "Copy JSON" }));
  expect(await navigator.clipboard.readText()).toBe('{"status": ["OPEN", "RESOLVED"], "title": ["Old title", "New title"]}');
  await user.keyboard("{Escape}");
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
}));

test("a history without rows says so, and a narrowed one offers to reset and keeps the project", veridgerCase("PG_LEDGER_MCP-TC-INT-10560", async () => {
  await openPage(await history([], { hasFilters: false }));
  expect(screen.getByText("No rows.")).toBeDefined();
  expect(screen.queryByRole("link", { name: "Reset filters" })).toBeNull();

  await openPage(await history([], { hasFilters: true, resetHref: "/history?project=STUDIO" }));
  expect(screen.getByText("No items match the current filters.")).toBeDefined();
  expect(screen.getByRole("link", { name: "Reset filters" }).getAttribute("href")).toBe("/history?project=STUDIO");
}));

test("the history is narrowed by the id of a record, also by one of 109 characters", veridgerCase("PG_LEDGER_MCP-TC-INT-10561", async () => {
  const id = `ags:${"x".repeat(105)}`;
  const { sent, user } = await openPage("history");

  await user.type(screen.getByRole("textbox", { name: "Entity id" }), `${id}{Enter}`);

  await waitFor(() => expect(sent).toHaveLength(1));
  const asked = new URL(sent[0]!.url, "http://console.test");
  expect(asked.pathname).toBe("/history");
  expect(asked.searchParams.get("entityId")).toBe(id);
  expect(asked.searchParams.get("project")).toBe("STUDIO");
}));

test("on a phone a change is a row that opens its panel", veridgerCase("PG_LEDGER_MCP-TC-INT-10562", async () => {
  const { user } = await openPage(await history([row({})]), { device: "phone" });

  const list = screen.getByRole("list", { name: "History" });
  expect(list.textContent).toContain("#241");
  await user.click(within(list).getByRole("button", { name: /reported as resolved/ }));
  expect(await dialog(/^#241/)).toBeDefined();
}));
