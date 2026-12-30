// SPDX-License-Identifier: AGPL-3.0-or-later
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { allTabs, choose, closeDialog, dialog, openPage, openPanel, openPart, type PageData, sample, openText, severalFilter } from "./page";

veridgerKind("INT");

const A = "STUDIO-ADR-0001";
const B = "STUDIO-ADR-0002";
const record = (id: string, status: string, supersededBy: string | null) => ({
  id, projectId: "STUDIO", number: Number(id.slice(-4)), title: `decision ${id}`, status, decidedAt: "2026-11-01T02:00:00Z", supersededBy, createdAt: `2026-10-2${id.slice(-1)}T02:00:00Z`, updatedAt: "2026-11-10T02:00:00Z",
});

/** The list of a superseded record and its successor, newest number first. */
async function list(): Promise<PageData> {
  const page = await sample("adrs");
  page.props.selectedStatus = ["all"];
  page.props.hasFilters = true;
  page.props.page = { ...(page.props.page as object), items: [record(B, "ACCEPTED", null), record(A, "SUPERSEDED", B)], matchingCount: 2 };
  return page;
}

async function detail(changes: Record<string, unknown>, props: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("adr");
  page.props.adr = { ...(page.props.adr as object), ...changes };
  Object.assign(page.props, props);
  return page;
}

const choices = async (targets: string[], state: string) => ({ ...((await sample("adr")).props.statusChoices as object), targets, state });
const hrefs = (inside: HTMLElement) => within(inside).queryAllByRole("link").map((link) => link.getAttribute("href"));
const part = (name: string) => within(screen.getByRole("main")).getByRole("region", { name });

test("on a desktop the decision records are one table whose rows link the record and, when superseded, its successor, in the order of the keyboard", veridgerCase("PG_LEDGER_MCP-TC-INT-7551", async () => {
  const { user } = await openPage(await list());

  expect(screen.getAllByRole("table")).toHaveLength(1);
  const table = screen.getByRole("table", { name: "Decision records (ADR)" });
  expect(hrefs(table)).toEqual([`/adrs/${B}`, `/adrs/${A}`, `/adrs/${B}`]);
  expect(table.querySelector("a a")).toBeNull();
  expect(within(table).getByRole("link", { name: `Superseded by ${B}` })).toBeDefined();
  expect(within(table).getByRole("columnheader", { name: "Registered" })).toBeDefined();
  for (const at of ["2026-10-21T02:00:00Z", "2026-10-22T02:00:00Z"]) expect(table.querySelectorAll(`time[datetime="${at}"]`)).toHaveLength(1);
  const links = within(table).getAllByRole("link");
  links[0]!.focus();
  for (const next of links.slice(1)) {
    await user.tab();
    expect(document.activeElement).toBe(next);
  }
}));

test("on a phone each decision record is one row that opens it and names its successor", veridgerCase("PG_LEDGER_MCP-TC-INT-10519", async () => {
  await openPage(await list(), { device: "phone" });

  const rows = within(screen.getByRole("list", { name: "Decision records (ADR)" })).getAllByRole("listitem");
  expect(rows.map((row) => hrefs(row))).toEqual([[`/adrs/${B}`], [`/adrs/${A}`]]);
  expect(rows[1]!.textContent).toContain(`Superseded by ${B}`);
}));

test("the menu names the decision records between the specifications and the history", veridgerCase("PG_LEDGER_MCP-TC-INT-10520", async () => {
  await openPage("adrs");

  const names = screen.getAllByRole("link").map((link) => link.textContent);
  expect(names.indexOf("Specs")).toBeGreaterThan(-1);
  expect(names.indexOf("Decisions (ADR)")).toBeGreaterThan(names.indexOf("Specs"));
  expect(names.indexOf("History")).toBeGreaterThan(names.indexOf("Decisions (ADR)"));
}));

test("choosing all records asks the server for them", veridgerCase("PG_LEDGER_MCP-TC-INT-10521", async () => {
  const { sent, user } = await openPage("adrs");

  await choose(user, severalFilter("Status"), "All statuses");

  await waitFor(() => expect(sent).toHaveLength(1));
  const asked = new URL(sent[0]!.url, "http://console.test");
  expect(asked.pathname).toBe("/adrs");
  expect(asked.searchParams.getAll("status")).toEqual(["all"]);
  expect(asked.searchParams.get("project")).toBe("STUDIO");
}));

test("a project without decision records says that agents create them, and a narrowed list offers to reset", veridgerCase("PG_LEDGER_MCP-TC-INT-10522", async () => {
  const page = await sample("adrs");
  const empty = { ...(page.props.page as object), items: [], matchingCount: 0 };
  await openPage(page, { props: { page: empty } });

  expect(screen.getByText(/ledger_adr_save/)).toBeDefined();
  expect(screen.queryByRole("table")).toBeNull();

  await openPage(page, { props: { page: empty, hasFilters: true } });
  expect(screen.getByText("No items match the current filters.")).toBeDefined();
  expect(screen.getByRole("link", { name: "Reset filters" }).getAttribute("href")).toBe("/adrs?project=STUDIO");
}));

test("the four parts, the chain, the related records and the recent changes of a decision record are all on its page", veridgerCase("PG_LEDGER_MCP-TC-INT-10414", async () => {
  const { user } = await openPage("adr");

  const expected = ["Context", "Decision", "Alternatives", "Consequences"];
  const tabs = within(screen.getByRole("main")).getAllByRole("tab").map((tab) => tab.firstChild!.textContent);
  expect(tabs.filter((name) => expected.includes(name!)), "one tab for each part, in this order").toEqual(expected);
  for (const name of expected) expect((await openText(user, name)).textContent!.length, name).toBeGreaterThan(0);
  // a record alone in its chain has no tab of it: its properties say so
  expect(screen.queryByRole("tab", { name: /^Supersede chain/ })).toBeNull();
  // each kind of related record has a tab of its own inside the part
  const related = await allTabs(user, await openPart(user, "Related records"));
  expect([...new Set(related.hrefs)].filter((address) => !address!.startsWith("/milestones"))).toEqual(["/issues/STUDIO-I-0005", "/specs/detail?id=STUDIO-S-0002"]);
  expect(hrefs(await openPart(user, "Changes"))).toContain(`/history?project=STUDIO&entity=adr&entityId=${A}`);
  const details = (await openPanel(user, "Details")).textContent;
  expect(details).toContain("Read only");
  expect(details).toContain("This record supersedes no record and nothing supersedes it.");
}));

test("a line break that was written into a text of a record is kept, and HTML in it is text", veridgerCase("PG_LEDGER_MCP-TC-INT-10523", async () => {
  await openPage(await detail({ context: "line one\nline <b>two</b>" }));

  const context = part("Context");
  expect(context.querySelector("br")).not.toBeNull();
  expect(context.querySelector("b")).toBeNull();
  expect(context.textContent).toContain("<b>two</b>");
}));

test("with the keyboard, a record in a long chain reaches the warning, the chain and the summary that unfolds it, and the record itself is current and no link", veridgerCase("PG_LEDGER_MCP-TC-INT-7553", async () => {
  const ids = [1, 2, 3, 4, 5, 6].map((number) => `STUDIO-ADR-000${number}`);
  const [r1, r2, r3, r4, r5, r6] = ids as [string, string, string, string, string, string];
  const entry = (id: string, depth: number) => ({ id, title: id, status: id === r6 ? "ACCEPTED" : "SUPERSEDED", decidedAt: null, depth });
  const entries = ids.map((id, index) => entry(id, index - 2));
  const { user } = await openPage(await detail(
    { id: r3, status: "SUPERSEDED", supersededBy: r4, supersedes: [], links: [], chain: { entries, current: r6, truncated: false } },
    { chainNear: entries.slice(0, 5), chainFolded: true, statusChoices: await choices([], "SUPERSEDED") },
  ));

  await openPart(user, "Supersede chain");
  const chain = part("Supersede chain");
  (document.activeElement as HTMLElement).blur();
  const near = within(within(chain).getAllByRole("list")[0]!).getAllByRole("listitem");
  expect(near.map((item) => item.querySelector("code, a")!.textContent)).toEqual([r1, r2, r3, r4, r5]);
  const current = near.filter((item) => item.getAttribute("aria-current") === "true");
  expect(current).toHaveLength(1);
  expect(current[0]!.textContent).toContain(r3);
  expect(within(current[0]!).queryByRole("link")).toBeNull();
  expect(screen.getByText(`This decision was superseded by ${r4}.`)).toBeDefined();

  const summary = within(chain).getByText("Show the whole chain").closest("summary")!;
  const reached: string[] = [];
  for (let step = 0; step < 200 && document.activeElement !== summary; step++) {
    await user.tab();
    const at = document.activeElement!;
    if (screen.getByRole("main").contains(at)) reached.push(at.getAttribute("href") ?? at.tagName);
  }
  expect(document.activeElement).toBe(summary);
  const to = (id: string) => `/adrs/${id}`;
  // the warning with its successor and the record in force, then the chain in reading order, then what unfolds it
  const onlyLinks = reached.filter((one) => one.startsWith("/adrs/") || one === "SUMMARY");
  expect(onlyLinks).toEqual([to(r4), to(r6), to(r1), to(r2), to(r4), to(r5), "SUMMARY"]);
  expect(reached).not.toContain(to(r3));

  await user.click(summary);
  const folded = summary.closest("details")!;
  expect(folded.open).toBe(true);
  expect(within(folded).getAllByRole("listitem").map((item) => item.querySelector("code, a")!.textContent)).toEqual(ids);
}));

test("a superseded record says that it has no other state, offers no change of it and keeps its details", veridgerCase("PG_LEDGER_MCP-TC-INT-10410", async () => {
  const { user } = await openPage(await detail({ status: "SUPERSEDED", supersededBy: B }, { statusChoices: await choices([], "SUPERSEDED") }));

  expect(screen.queryByRole("button", { name: "Change state" })).toBeNull();
  const details = await openPanel(user, "Details");
  expect(details.textContent).toContain("This record has no other state to move to.");
  expect(details.textContent).toContain(A);
  await closeDialog(user);
  expect(screen.getByRole("link", { name: `View ${B}` }).getAttribute("href")).toBe(`/adrs/${B}`);
}));

test("a change that is refused because the record has no state any more says why on the page, once", veridgerCase("PG_LEDGER_MCP-TC-INT-10524", async () => {
  const page = await detail({ status: "PROPOSED", version: 1 }, { statusChoices: { ...(await choices(["ACCEPTED"], "PROPOSED")), version: 1 } });
  const { answer, user } = await openPage(page);
  const after = { ...page.props, statusChoices: await choices([], "SUPERSEDED"), statusFormFailed: true, formErrorDetail: "The record was superseded." };
  answer(() => ({ status: 409, page: { ...page, props: after } }));

  await user.click(screen.getByRole("button", { name: "Change state" }));
  const box = await dialog("Change the state");
  await user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), "ACCEPTED");
  await user.type(within(box).getByRole("textbox", { name: "Reason" }), "the owner decided this at the console");
  await user.click(within(box).getByRole("button", { name: "Change state" }));

  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  await waitFor(() => expect(screen.getAllByRole("alert").map((alert) => alert.textContent)).toEqual(["The record was superseded."]));
  expect(screen.queryByRole("button", { name: "Change state" })).toBeNull();
}));

test("the owner decides a proposed record: the dialog sends the state, the reason and the version, and keeps the reason when refused", veridgerCase("PG_LEDGER_MCP-TC-INT-10525", async () => {
  const page = await detail({ status: "PROPOSED", version: 1 }, { statusChoices: { ...(await choices(["ACCEPTED", "REJECTED"], "PROPOSED")), version: 1 } });
  const { sent, answer, user } = await openPage(page);
  answer(() => ({ status: 409, page: { ...page, props: { ...page.props, statusFormFailed: true, formErrorDetail: "The record changed meanwhile." } } }));

  await user.click(screen.getByRole("button", { name: "Change state" }));
  const box = await dialog("Change the state");
  const to = within(box).getByRole("combobox", { name: "New state" });
  expect(within(to).getAllByRole("option").map((option) => (option as HTMLOptionElement).value)).toEqual(["", "ACCEPTED", "REJECTED"]);
  await user.selectOptions(to, "ACCEPTED");
  const reason = within(box).getByRole("textbox", { name: "Reason" }) as HTMLTextAreaElement;
  await user.type(reason, "the owner decided this at the console");
  await user.click(within(box).getByRole("button", { name: "Change state" }));

  expect((await within(box).findByRole("alert")).textContent).toContain("The record changed meanwhile.");
  expect(reason.value).toBe("the owner decided this at the console");
  expect(sent[0]).toMatchObject({ method: "POST", form: { to: "ACCEPTED", version: "1", reason: "the owner decided this at the console", operationKey: page.props.statusOperationKey } });
  expect(sent[0]!.url).toContain(`/adrs/${A}/status`);
}));
