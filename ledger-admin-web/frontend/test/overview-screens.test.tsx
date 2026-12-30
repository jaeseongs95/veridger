// SPDX-License-Identifier: AGPL-3.0-or-later
// The overview, and the ways from it and from the lists to the records.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { dialog, headAction, openPage, sample } from "./page";

veridgerKind("UNIT");

const links = () => screen.getAllByRole("link").map((link) => link.getAttribute("href") ?? "");
const counts = async () => (await sample("overview")).props.console as Record<string, unknown>;

test.each(["desktop", "tablet", "phone"] as const)("the %s overview shows the active milestones and the items that need attention, and the counts per state in the popup of the work breakdown, each with its way on", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8525", async (device) => {
  const { user } = await openPage("overview", { device });
  expect(screen.getByRole("link", { name: "2.1.0" }).getAttribute("href")).toContain("milestoneId=studio-ms-5");
  expect(links().some((href) => href.startsWith("/tasks/detail?id=STUDIO-T-0005"))).toBe(true);
  expect(links().some((href) => href.includes("attentionKind=DONE_NOT_VERIFIED"))).toBe(true);
  expect(links(), "the counts per state wait behind their button").not.toContain("/issues?project=STUDIO&status=OPEN");

  await headAction(user, "Work breakdown");
  const box = await dialog("Work breakdown");
  const inside = () => within(box).getAllByRole("link").map((link) => link.getAttribute("href") ?? "");
  expect(inside()).toContain("/issues?project=STUDIO&status=OPEN");
  await user.click(within(box).getByRole("tab", { name: /^Specifications/ }));
  expect(inside()).toContain("/specs?project=STUDIO&status=DRAFT");
  await user.click(within(box).getByRole("tab", { name: /^Tasks/ }));
  expect(inside()).toContain("/tasks?project=STUDIO&state=BLOCKED");
}));

test("an attention row leads to the page of its record: an issue by its address, a task and a specification by their id", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8526", async () => {
  const [first] = (await counts()).attentionItems as Record<string, unknown>[];
  const rows = [
    { ...first, entity: "issue", id: "STUDIO-I-0001", title: "An issue" },
    { ...first, entity: "task", id: "STUDIO-T-0001", title: "A task" },
    { ...first, entity: "spec", id: "STUDIO-S-0001", title: "A spec" },
  ];
  await openPage("overview", { props: { console: { ...(await counts()), attentionItems: rows } } });
  expect(links()).toEqual(expect.arrayContaining(["/issues/STUDIO-I-0001", "/tasks/detail?id=STUDIO-T-0001", "/specs/detail?id=STUDIO-S-0001"]));
}));

test("the chosen attention kind is marked, named, and offers the whole queue again and the full list", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8527", async () => {
  await openPage("overview", { props: { selectedAttentionKind: "DONE_NOT_VERIFIED", selectedAttentionAllHref: "/tasks?project=STUDIO&attention=DONE_NOT_VERIFIED" } });
  expect(screen.getByRole("link", { name: /^Completed, not verified/ }).getAttribute("aria-current")).toBe("true");
  const all = screen.getByRole("link", { name: "All" });
  expect(all.getAttribute("href"), "the tab of the whole queue leads back to it").toBe("/?project=STUDIO");
  expect(all.getAttribute("aria-current")).toBeNull();
  expect(screen.getByRole("link", { name: "Open full list page" }).getAttribute("href")).toBe("/tasks?project=STUDIO&attention=DONE_NOT_VERIFIED");
}));

test("the overview says when nothing needs attention, when the ledger has no item and when there is no project", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8528", async () => {
  await openPage("overview", { props: { console: { ...(await counts()), attentionItems: [], activeAttentionCounts: [] } } });
  expect(screen.getByText("All clear — nothing needs immediate action.")).toBeTruthy();
  await openPage("overview", { props: { console: { ...(await counts()), totalItems: 0 } } });
  expect(screen.getByText("No ledger items yet")).toBeTruthy();
  const overview = (await sample("overview")).props.overview as object;
  await openPage("overview", { props: { overview: { ...overview, projects: [] } } });
  expect(screen.getByText("No projects yet")).toBeTruthy();
  expect(screen.getByRole("link", { name: "Create project" }).getAttribute("href")).toBe("/projects");
}));

test("a server that is down is told as an alert with the reason", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8529", async () => {
  const overview = (await sample("overview")).props.overview as object;
  await openPage("overview", { props: { overview: { ...overview, mcp: { state: "DOWN", reason: "TIMEOUT" } } } });
  expect(screen.getByRole("alert").textContent).toContain("the server did not answer in time");
}));

test("a filtered list with no row offers the address that resets it", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8530", async () => {
  const list = (await sample("issues")).props.page as object;
  await openPage("issues", { props: { page: { ...list, items: [], matchingCount: 0, truncated: false, nextCursor: null }, hasFilters: true, resetHref: "/issues?project=STUDIO" } });
  expect(links()).toContain("/issues?project=STUDIO");
}));

test("the history leads to the record of a row, names the milestones it was written with and shows its changes in a dialog", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8531", async () => {
  const page = await openPage("history");
  const history = await sample("history");
  const hrefs = history.props.itemHrefs as Record<string, string>;
  const records = (history.props.page as { items: { id: number }[] }).items.map(({ id }) => hrefs[id]).filter((address) => address !== undefined);
  expect(records.length).toBeGreaterThan(0);
  expect(links()).toEqual(expect.arrayContaining(records));
  const [row] = (history.props.page as { items: { reason: string; id: number }[] }).items;
  await page.user.click(screen.getAllByRole("button", { name: row!.reason })[0]!);
  const shown = await dialog();
  expect(within(shown).getByRole("button", { name: "Copy JSON" })).toBeTruthy();
}));

test("the sorted column of a list says in which direction it is sorted", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8532", async () => {
  await openPage("issues");
  expect(screen.getAllByRole("columnheader").some((header) => header.getAttribute("aria-sort") === "descending")).toBe(true);
}));

test("the filter of a list shows the task it is narrowed to and can be taken back", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8533", async () => {
  const filter = (await sample("issues")).props.filter as object;
  await openPage("issues", { props: { filter: { ...filter, taskId: "STUDIO-T-0001" } } });
  expect((screen.getByRole("textbox", { name: "Task ID" }) as HTMLInputElement).value).toBe("STUDIO-T-0001");
  expect(screen.getByRole("button", { name: "Reset filters" })).toBeTruthy();
}));

test("a new project is typed in a dialog, and a refused one keeps what was typed and marks the wrong fields", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8534", async () => {
  const page = await openPage("projects");
  expect(screen.queryByRole("textbox", { name: /Project id/ })).toBeNull();
  const refused = await sample("projects");
  Object.assign(refused.props, { formErrorDetail: "The id is not allowed.", fieldErrors: { id: "Use capital letters.", code: "Use upper case." } });
  page.answer(() => ({ status: 400, page: refused }));
  await page.user.click(screen.getByRole("button", { name: "Add a project" }));
  const form = await dialog();
  const id = within(form).getByRole("textbox", { name: /Project id/ }) as HTMLInputElement;
  await page.user.type(id, "bad id");
  await page.user.type(within(form).getByRole("textbox", { name: /^Code/ }), "lowercase");
  await page.user.click(within(form).getByRole("button", { name: "Add" }));
  await waitFor(() => expect(id.getAttribute("aria-invalid")).toBe("true"));
  expect(id.value).toBe("bad id");
  expect(within(form).getByRole("alert").textContent).toContain("The id is not allowed.");
  expect(page.sent[0]!.form).toMatchObject({ id: "bad id", code: "lowercase" });
}));

test("a new common code and a new permission are each asked for in a dialog", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8535", async () => {
  for (const [name, button] of [["codes", "Add a common code"], ["grants", "Give permission"]] as const) {
    const page = await openPage(name);
    expect(screen.queryByRole("dialog")).toBeNull();
    await page.user.click(screen.getByRole("button", { name: button }));
    expect(await dialog()).toBeTruthy();
  }
}));

test("an error page tells the status, the code and the sentence of the server, and leads back to the start", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8536", async () => {
  await openPage("error-404");
  expect(screen.getByRole("alert").textContent).toContain("없는 페이지입니다.");
  expect(screen.getByText("404 · NOT_FOUND")).toBeTruthy();
  expect(screen.getByRole("link", { name: "Back to the start" }).getAttribute("href")).toBe("/");
}));
