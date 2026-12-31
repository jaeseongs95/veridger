// SPDX-License-Identifier: AGPL-3.0-or-later
// The page of one milestone: its tabs, its records and its forms.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { dialog, openPage, sample, takeAction } from "./page";

veridgerKind("UNIT");

const links = () => screen.getAllByRole("link").map((link) => link.getAttribute("href") ?? "");
const milestoneOf = async (name: string) => (await sample(name)).props.milestone as Record<string, unknown>;
type Opened = Awaited<ReturnType<typeof openPage>>;

async function menu(page: Opened, action: string): Promise<void> {
  const shown = screen.queryByRole("button", { name: action });
  if (shown) return page.user.click(shown);
  await page.user.click(screen.getAllByRole("button", { name: "More actions" })[0]!);
  await page.user.click(await screen.findByRole("menuitem", { name: action }));
}

test.each(["desktop", "tablet", "phone"] as const)("the %s page of a milestone shows its name, what is left, its tabs and its records", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8591", async (device) => {
  await openPage("ms-issues", { device });
  expect(screen.getByRole("heading", { level: 1, name: "2.0.0" })).toBeTruthy();
  expect(screen.getByRole("heading", { name: "Left before closing: items 32, tests 6" })).toBeTruthy();
  expect(links()).toContain("/issues/STUDIO-I-0004");
  expect(links().some((href) => href.includes("kind=task"))).toBe(true);
  expect(screen.getByText("Check before release")).toBeTruthy();
}));

test("the views and the search of a tab are offered with their numbers", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8592", async () => {
  await openPage("ms-issues");
  const view = screen.getByRole("combobox", { name: "Show" }) as HTMLSelectElement;
  expect([...view.options].map((one) => one.text)).toEqual(["Not verified", "All 25"]);
}));

test("a test case is unlinked from the milestone only after it was confirmed, with its own key and the conditions of the page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8613", async () => {
  const page = await openPage("ms-cases", { props: { unlinkCaseKey: "unlink-key-1" } });
  const row = screen.getAllByRole("row").find((one) => one.textContent!.includes("STUDIO-TC-CLI-0001"))!;
  await takeAction(page.user, row, "Unlink…");
  const asked = await screen.findByRole("alertdialog", { name: "Unlink STUDIO-TC-CLI-0001?" });
  expect(page.sent).toHaveLength(0);
  await page.user.click(within(asked).getByRole("button", { name: "Unlink" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  expect(page.sent[0]!.url).toContain("/milestones/workspace/cases/unlink");
  expect(page.sent[0]!.form).toMatchObject({ itemId: "STUDIO-TC-CLI-0001", operationKey: "unlink-key-1", milestoneId: "studio-ms-3", project: "STUDIO", kind: "test_case" });
}));

test("every Korean view of the test cases is named with its count", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8593", async () => {
  await openPage("ms-cases", { app: { locale: "ko" }, props: { views: [{ token: "dropped", count: 0 }], view: "dropped", droppedCases: [] } });
  expect(screen.getByRole("option", { name: "충족 전에 빠짐 0" })).toBeTruthy();
}));

test("a record is unlinked only after it was confirmed, with the identifier and the conditions of the page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8594", async () => {
  const page = await openPage("ms-issues");
  const row = screen.getByText("STUDIO-I-0004").closest("tr")!;
  await takeAction(page.user, row, "Unlink…");
  const asked = await screen.findByRole("alertdialog", { name: "Unlink STUDIO-I-0004?" });
  expect(page.sent).toHaveLength(0);
  await page.user.click(within(asked).getByRole("button", { name: "Unlink" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  expect(page.sent[0]!.form).toMatchObject({ itemId: "STUDIO-I-0004", remove: "true", milestoneId: "studio-ms-3", project: "STUDIO" });
}));

test("a link that was refused keeps the chosen record and says why in the dialog", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8595", async () => {
  const found = vi.spyOn(globalThis, "fetch").mockResolvedValue(new Response(JSON.stringify([{ id: "STUDIO-I-0901", title: "Free", state: "OPEN", linked: false }])));
  const page = await openPage("ms-issues");
  const refused = await sample("ms-issues");
  Object.assign(refused.props, { formErrorDetail: "There is no such record." });
  page.answer(() => ({ status: 404, page: refused }));
  await menu(page, "Link an existing Issue…");
  const form = await dialog("Link an existing Issue");
  await page.user.type(within(form).getByRole("searchbox"), "free");
  const choice = (await within(form).findByRole("radio")) as HTMLInputElement;
  await page.user.click(choice);
  await page.user.click(within(form).getByRole("button", { name: "Link" }));
  expect((await within(form).findByRole("alert")).textContent).toContain("There is no such record.");
  expect(choice.checked).toBe(true);
  found.mockRestore();
}));

test("a new item is created in a dialog and posted with the operation key of the page", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8596", async () => {
  const page = await openPage("ms-tasks");
  await page.user.click(screen.getByRole("button", { name: "Create Task" }));
  const form = await dialog("Create Task");
  for (const box of within(form).getAllByRole("textbox")) await page.user.type(box, "x");
  await page.user.click(within(form).getByRole("button", { name: "Create Task" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  expect(page.sent[0]!.url).toContain("/milestones/workspace/items");
  expect(page.sent[0]!.form).toMatchObject({ kind: "task", title: "x", purpose: "x", successCondition: "x", reason: "x", milestoneId: "studio-ms-3" });
  expect(page.sent[0]!.form.operationKey).toBeTruthy();
}));

test("the edit dialog sends the version of the milestone", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8597", async () => {
  const page = await openPage("ms-issues");
  await menu(page, "Edit");
  await page.user.click(within(await dialog("Edit milestone")).getByRole("button", { name: "Save" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  expect(page.sent[0]!.url).toContain("/milestones/workspace/edit");
  expect(page.sent[0]!.form).toMatchObject({ version: "2", name: "2.0.0", milestoneId: "studio-ms-3" });
}));

test("closing a milestone with open work is only explained: there is no way to send it, forced or not", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8598", async () => {
  const page = await openPage("ms-issues");
  await menu(page, "Close…");
  const asked = await dialog("Milestone 2.0.0 cannot be closed yet");
  expect(within(asked).getByText("A milestone closes only when all of its items are done.")).toBeTruthy();
  expect(within(asked).getAllByRole("button").map((one) => one.textContent)).toEqual(["", "Close"]);
  expect(within(asked).queryByRole("checkbox")).toBeNull();
  expect(page.sent).toHaveLength(0);
}));

test("a closed milestone says that nothing can be added, offers to activate it and still to unlink", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8599", async () => {
  const page = await openPage("ms-issues", { props: { milestone: { ...(await milestoneOf("ms-issues")), status: "CLOSED" } } });
  expect(screen.getByText("Nothing can be created in or linked to a closed or archived milestone. Items can still be unlinked.")).toBeTruthy();
  expect(screen.queryByRole("button", { name: "Create Issue" })).toBeNull();
  await menu(page, "Activate again");
  await waitFor(() => expect(page.sent).toHaveLength(1));
  expect(page.sent[0]!.url).toContain("/milestones/workspace/status");
  expect(page.sent[0]!.form).toMatchObject({ status: "ACTIVE", version: "2" });
}));

test("a tab without rows says why and offers the way to the rows there are", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8600", async () => {
  await openPage("ms-issues", { props: { items: [], views: [{ token: "open", count: 0 }, { token: "all", count: 3 }] } });
  expect(screen.getByText("Nothing is left.")).toBeTruthy();
  expect(screen.getByRole("link", { name: "Show all 3" }).getAttribute("href")).toContain("view=all");
  await openPage("ms-issues", { props: { items: [], q: "zzz" } });
  expect(screen.getByRole("link", { name: "Clear the conditions" })).toBeTruthy();
  await openPage("ms-issues", { props: { items: [], views: [{ token: "open", count: 0 }, { token: "all", count: 0 }] } });
  expect(screen.getByText("Nothing is linked.")).toBeTruthy();
  await openPage("ms-runs", { props: { runs: [] } });
  expect(screen.getByText("No test runs yet.")).toBeTruthy();
}));

test("the runs lead to their page with the address of the tab, and the code coverage is told", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8601", async () => {
  await openPage("ms-runs");
  const run = links().find((href) => href.startsWith("/tests/runs/STUDIO-TR-0013?from="))!;
  expect(decodeURIComponent(run)).toContain("kind=test_run");
  const coverage = screen.getByRole("region", { name: "Code coverage" });
  expect(coverage.textContent).toMatch(/Lines \d+\.\d% \(/);
}));

test("all active cases are linked, and those of another milestone brought in, each after its dialog and with its own key", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8602", async () => {
  const page = await openPage("ms-cases");
  await menu(page, "Link all active cases…");
  await page.user.click(within(await dialog("Link all active cases")).getByRole("button", { name: "Link" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  expect(page.sent[0]!.url).toContain("/milestones/workspace/cases/link-all");

  const again = await openPage("ms-cases");
  await menu(again, "Bring in from another milestone…");
  await again.user.click(within(await dialog("Bring in from another milestone")).getByRole("button", { name: "Bring in" }));
  await waitFor(() => expect(again.sent).toHaveLength(1));
  expect(again.sent[0]!.url).toContain("/milestones/workspace/cases/carry-over");
  expect(again.sent[0]!.form.fromMilestoneId).toBe("studio-ms-5");
}));

test("the cases taken out before they were met are counted, and listed with who took them out and why", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8603", async () => {
  await openPage("ms-cases", { props: { dropped: 2 } });
  expect(screen.getByRole("link", { name: "Show them" }).getAttribute("href")).toContain("view=dropped");
  const droppedCases = [{ caseId: "STUDIO-TC-CLI-0001", title: "Kept name", drops: [{ ownerKind: "MILESTONE", ownerId: "studio-ms-3", droppedBy: "owner", droppedAt: "2026-12-01T00:00:00Z", reason: "Moved to the next one" }] }];
  await openPage("ms-cases", { props: { view: "dropped", droppedCases } });
  const list = screen.getByRole("list", { name: "Taken out before met" });
  expect(within(list).getByText("Moved to the next one")).toBeTruthy();
  expect(within(list).getByText("This milestone")).toBeTruthy();
}));

test("the tab of the specifications leads to the page of each", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8604", async () => {
  await openPage("ms-specs");
  expect(links().some((href) => href.startsWith("/specs/detail?id="))).toBe(true);
}));
