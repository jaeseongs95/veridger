// SPDX-License-Identifier: AGPL-3.0-or-later
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { label } from "@/lib/labels";
import { choose, dialog, held, openPage, type PageData, sample, severalFilter, withProps } from "./page";

veridgerKind("INT");

const asked = (url: string) => new URL(url, "http://console.test");

async function withRows(name: string, items: unknown[]): Promise<PageData> {
  const page = await sample(name);
  page.props.page = { ...(page.props.page as object), items, matchingCount: items.length };
  return page;
}

const target = (id: string) => ({ entity: "issue", id, title: `target ${id}`, state: "OPEN", found: true });
const verification = (changes: Record<string, unknown>) => ({
  kind: "verification", at: "2026-12-27T22:00:00Z", id: "STUDIO-VER-0028", historyId: null, result: "PASS", retracted: false, actor: "codex:audit", items: 3, passed: 3, failed: 0, evidence: 1,
  targets: [target("STUDIO-I-0001")], toState: null, reason: null, ...changes,
});
const waiver = verification({ kind: "waiver", id: null, historyId: 5, result: null, toState: "COMPLETED", reason: "No bench today.", targets: [target("STUDIO-I-0002")] });

test("the verification list shows one time per row, marks the chosen result, narrows to the latest records and has no pager when empty", veridgerCase("PG_LEDGER_MCP-TC-INT-7673", async () => {
  const page = await withRows("verifications", [verification({ targets: [target("STUDIO-I-0001"), target("STUDIO-I-0003")] }), waiver]);
  page.props.filter = { ...(page.props.filter as object), show: "PASS" };
  const { sent, user } = await openPage(page);

  const lines = within(screen.getByRole("table")).getAllByRole("row").slice(1);
  expect(lines).toHaveLength(2);
  for (const line of lines) expect(line.querySelectorAll("time")).toHaveLength(1);
  expect(within(lines[0]!).getByRole("link", { name: "target STUDIO-I-0001" }).getAttribute("href")).toContain("/verifications/STUDIO-VER-0028?from=");
  expect(within(lines[0]!).getByRole("link", { name: "STUDIO-I-0001" })).toBeDefined();
  // a waiver has no page of its own: its title opens its reason
  expect(within(lines[1]!).queryByRole("link", { name: "target STUDIO-I-0002" })).toBeNull();
  await user.click(within(lines[1]!).getByRole("button", { name: "target STUDIO-I-0002" }));
  expect((await dialog("Waiver reason")).textContent).toContain("No bench today.");
  await user.keyboard("{Escape}");
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

  const chosen = screen.getAllByRole("link").filter((link) => link.getAttribute("aria-current") === "page" && /^(Any|Passed|Failed|Waived|Retracted)/.test(link.textContent!));
  expect(chosen).toHaveLength(1);
  expect(chosen[0]!.getAttribute("href")).toContain("show=PASS");
  const latest = screen.getByRole("button", { name: "Latest per target only" });
  expect(latest.getAttribute("aria-pressed")).toBe("false");
  await user.click(latest);
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).searchParams.get("latest")).toBe("true");

  await openPage(await withRows("verifications", []));
  expect(screen.queryByRole("navigation", { name: "Pages" })).toBeNull();
}));

test("a verification of eight targets shows the first and opens all of them in a dialog", veridgerCase("PG_LEDGER_MCP-TC-INT-10572", async () => {
  const targets = [1, 2, 3, 4, 5, 6, 7, 8].map((number) => target(`STUDIO-I-000${number}`));
  const { user } = await openPage(await withRows("verifications", [verification({ targets })]));

  await user.click(screen.getByRole("button", { name: "+7 more" }));

  const box = await dialog("Verification targets");
  expect(within(box).getAllByRole("listitem")).toHaveLength(8);
}));

test("the project list has its own column for the completion checks, and a row opens the quick links of its project", veridgerCase("PG_LEDGER_MCP-TC-INT-7674", async () => {
  const { sent, user } = await openPage("projects", { props: { verificationOff: ["HANDBOOK"] } });
  const line = () => screen.getByRole("link", { name: "사내 업무 안내서" }).closest("tr")!;
  const heads = screen.getAllByRole("columnheader").map((head) => head.textContent);
  const cell = within(line()).getAllByRole("cell")[heads.indexOf("Verification")]!;
  expect(cell.textContent).toBe("No");

  await user.click(within(line()).getByRole("button", { name: "More actions" }));
  expect(await screen.findByRole("menuitem", { name: "Require completion checks" })).toBeDefined();
  await user.click(screen.getByRole("menuitem", { name: "Quick links" }));

  const box = await dialog("Quick links");
  const addresses = within(box).getAllByRole("link").map((link) => link.getAttribute("href"));
  expect(addresses).toHaveLength(9);
  expect(addresses).toEqual(expect.arrayContaining(["/adrs?project=HANDBOOK", "/verifications?project=HANDBOOK"]));
  expect(sent).toHaveLength(0);
}));

test("stopping the completion checks of a project asks first and then sends the version that the list showed", veridgerCase("PG_LEDGER_MCP-TC-INT-10573", async () => {
  const { sent, user } = await openPage("projects");
  const line = screen.getByRole("link", { name: "사내 업무 안내서" }).closest("tr")!;

  await user.click(within(line).getByRole("button", { name: "More actions" }));
  await user.click(await screen.findByRole("menuitem", { name: "Stop requiring completion checks" }));
  expect(sent).toHaveLength(0);
  await user.click(within(await screen.findByRole("alertdialog")).getByRole("button", { name: "Stop requiring completion checks" }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]).toMatchObject({ method: "POST", form: { id: "HANDBOOK", version: "3", required: "false" } });
  expect(sent[0]!.url).toContain("/projects/verification");
}));

test("while OAuth is off its status keeps the steps that switch it on folded, the sections are links and empty lists have no pager", veridgerCase("PG_LEDGER_MCP-TC-INT-7676", async () => {
  const { user } = await openPage("oauth-status", { props: { oauthEnabled: false } });

  const summary = screen.getByText("How to switch OAuth on").closest("summary")!;
  const fold = summary.closest("details")!;
  expect(fold.open).toBe(false);
  await user.click(summary);
  expect(fold.open).toBe(true);
  expect(within(fold).getAllByRole("listitem")).toHaveLength(3);
  for (const section of [/^Clients/, /^Connections/]) expect(screen.getByRole("link", { name: section }).getAttribute("href")).toContain("/oauth");

  const page = await sample("oauth-clients");
  await openPage(page, { props: { oauthEnabled: false, clients: [], clientTotal: 0, liveClientCount: 0 } });
  expect(screen.getByText("No OAuth clients have been registered yet.")).toBeDefined();
  expect(screen.queryByRole("navigation", { name: "Pages" })).toBeNull();
}));

test.each(["issues", "specs", "tasks"])("the list of %s links each record by its title and says why it is empty", veridgerCase("PG_LEDGER_MCP-TC-INT-10574", async (name) => {
  const page = await sample(name);
  const items = (page.props.page as { items: { id: string; title: string }[] }).items;
  await openPage(page);

  const table = screen.getByRole("table");
  for (const item of items) {
    expect(within(table).getByRole("link", { name: item.title }).getAttribute("href")).toContain(item.id);
    expect(table.textContent).toContain(item.id);
  }

  await openPage(await withRows(name, []), { props: { hasFilters: false } });
  expect(screen.getByText("No rows.")).toBeDefined();
  await openPage(await withRows(name, []), { props: { hasFilters: true } });
  expect(screen.getByRole("link", { name: "Reset filters" }).getAttribute("href")).toBe(`/${name}?project=STUDIO`);
}));

test("a task whose id has the characters / # ? : is linked by exactly that id", veridgerCase("PG_LEDGER_MCP-TC-INT-10575", async () => {
  const page = await sample("tasks");
  const id = "AGS#9/x.y:z_1?a=b";
  const [first] = (page.props.page as { items: object[] }).items;
  await openPage(await withRows("tasks", [{ ...first, id, title: "odd id task" }]));

  const address = asked(screen.getByRole("link", { name: "odd id task" }).getAttribute("href")!);
  expect(address.pathname).toBe("/tasks/detail");
  expect(address.searchParams.get("id")).toBe(id);
}));

test("a choice of a filter is sent at once with the project", veridgerCase("PG_LEDGER_MCP-TC-INT-10576", async () => {
  const { sent, user } = await openPage("issues");

  await choose(user, severalFilter("Status"), label("issueStatus", "OPEN"));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).searchParams.get("status")).toBe("OPEN");
  expect(asked(sent[0]!.url).searchParams.get("project")).toBe("STUDIO");
}));

test("on a phone the filters of a list are applied together from their sheet", veridgerCase("PG_LEDGER_MCP-TC-INT-10577", async () => {
  const { sent, user } = await openPage("tasks", { device: "phone" });

  await user.click(screen.getByRole("button", { name: "Filters" }));
  const box = await dialog("Filters");
  await choose(user, severalFilter("State", within(box)), label("taskState", "BLOCKED"));
  // the owner is chosen among the sessions by name
  await choose(user, severalFilter("Owner", within(box)), "정산 서비스");
  await user.click(within(box).getByRole("button", { name: "Apply" }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).searchParams.get("state")).toBe("BLOCKED");
  expect(asked(sent[0]!.url).searchParams.get("owner")).toBe("codex:019a7c33-8e21-7b40-a1f0-4c2de9b7f8aa");
}));

test("a range of dates is sent with its kind and the zone of the browser", veridgerCase("PG_LEDGER_MCP-TC-INT-10578", async () => {
  const { sent, user } = await openPage("specs");

  await user.click(screen.getByRole("button", { name: "Date range" }));
  const box = await screen.findByRole("dialog");
  await user.type(within(box).getByLabelText("Start date"), "2026-11-01");
  await user.click(within(box).getByRole("button", { name: "Apply" }));

  await waitFor(() => expect(sent).toHaveLength(1));
  const address = asked(sent[0]!.url);
  expect(address.searchParams.get("dateFrom")).toBe("2026-11-01");
  expect(address.searchParams.get("dateField")).toBe("created");
  expect(address.searchParams.get("dateZone")).toBeTruthy();
}));

test("the pager stops at the first and at the last page, offers the sizes and has a way to the content", veridgerCase("PG_LEDGER_MCP-TC-INT-10579", async () => {
  const paging = (previousHref: string | null, nextHref: string | null) => ({ paging: { limit: 50, number: previousHref ? 2 : 1, previousHref, nextHref } });
  const first = withProps(await sample("tasks"), paging(null, "/tasks?project=STUDIO&cursor=next"));
  const { sent, user, answer } = await openPage(first);
  // as the server does, the answer has the address and the size that were asked for
  answer((request) => ({ page: { ...withProps(first, { paging: { ...paging(null, "/tasks?project=STUDIO&cursor=next").paging, limit: 25 } }), url: request.url } }));

  expect(screen.getByRole("link", { name: "Skip to the content" }).getAttribute("href")).toBe("#main");
  expect((screen.getByRole("button", { name: "Previous" }) as HTMLButtonElement).disabled).toBe(true);
  expect(screen.getByRole("link", { name: "Next" }).getAttribute("href")).toBe("/tasks?project=STUDIO&cursor=next");
  await user.selectOptions(screen.getByRole("combobox", { name: "Rows per page" }), "25");
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).searchParams.get("limit")).toBe("25");

  await openPage("tasks", { props: paging("/tasks?project=STUDIO", null) });
  expect((screen.getByRole("button", { name: "Next" }) as HTMLButtonElement).disabled).toBe(true);
  expect(screen.getByRole("link", { name: "Previous" }).getAttribute("href")).toBe("/tasks?project=STUDIO");
}));

test("a time of a list keeps the instant that the server gave", veridgerCase("PG_LEDGER_MCP-TC-INT-10580", async () => {
  const page = await sample("issues");
  const [first] = (page.props.page as { items: { updatedAt: string }[] }).items;
  await openPage(page);

  expect(document.querySelector(`time[datetime="${first!.updatedAt}"]`)).not.toBeNull();
}));

test.each(["issues", "specs", "tasks"])("without a project the list of %s leads to the projects", veridgerCase("PG_LEDGER_MCP-TC-INT-10581", async (name) => {
  const page = await sample(name);
  await openPage(page, { props: { choice: { ...(page.props.choice as object), selected: null } } });

  expect(screen.queryByRole("table")).toBeNull();
  expect(screen.getAllByRole("link", { name: "Projects" }).map((link) => link.getAttribute("href"))).toContain("/projects");
}));

test("a recent range of dates is applied by its one button, and the sheet of a phone resets every filter at once", veridgerCase("PG_LEDGER_MCP-TC-INT-10647", async () => {
  // the range is counted from today: a fixed day, so that no midnight can pass between the expectation and the press
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(new Date(2026, 10, 15, 12));
  const start = "2026-11-09";
  let page = await openPage("tasks");
  await page.user.click(screen.getByRole("button", { name: "Date range" }));
  await page.user.click(await screen.findByRole("button", { name: "Last 7 days" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  const range = asked(page.sent[0]!.url).searchParams;
  expect([range.get("dateFrom"), range.get("dateTo")]).toEqual([start, null]);
  expect(range.get("dateZone")).toBeTruthy();

  const tasks = await sample("tasks");
  page = await openPage(withProps(tasks, { filter: { ...(tasks.props.filter as object), state: "BLOCKED", attention: "TASK_UNKNOWN" } }), { device: "phone" });
  await page.user.click(screen.getByRole("button", { name: /^Filters/ }));
  await page.user.click(within(await dialog("Filters")).getByRole("button", { name: "Reset filters" }));
  await waitFor(() => expect(page.sent).toHaveLength(1));
  const reset = asked(page.sent[0]!.url).searchParams;
  expect([reset.get("state"), reset.get("attention"), reset.get("project")]).toEqual([null, null, "STUDIO"]);
}));

/** The tasks or issues of a phone with the sheet of the filters, against a server whose answers stay on their way. */
async function filtersOnTheirWay(name: string, props: Record<string, unknown> = {}) {
  const page = await openPage(name, { device: "phone", props });
  const answer = held();
  page.answer(() => answer.reply);
  const sheet = async () => {
    await page.user.click(screen.getByRole("button", { name: /^Filters/ }));
    return dialog("Filters");
  };
  const apply = async (box: HTMLElement, sent: number) => {
    await page.user.click(within(box).getByRole("button", { name: "Apply" }));
    await waitFor(() => expect(page.sent).toHaveLength(sent));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    return asked(page.sent[sent - 1]!.url).searchParams;
  };
  return { ...page, sheet, apply };
}

test("on a phone a range of dates that is on its way stays when the sheet is opened again for another filter", veridgerCase("PG_LEDGER_MCP-TC-INT-NEWE01", async () => {
  const { user, sheet, apply } = await filtersOnTheirWay("issues");

  let box = await sheet();
  await user.type(within(box).getByLabelText("Start date"), "2026-11-01");
  const first = await apply(box, 1);
  box = await sheet();
  expect((within(box).getByLabelText("Start date") as HTMLInputElement).value).toBe("2026-11-01");
  await choose(user, severalFilter("Status", within(box)), label("issueStatus", "OPEN"));
  const second = await apply(box, 2);

  expect(second.getAll("status")).toEqual(["OPEN"]);
  for (const name of ["dateField", "dateFrom", "dateZone"]) expect(second.get(name), name).toBe(first.get(name));
  expect(second.get("dateFrom")).toBe("2026-11-01");
}));

test("on a phone a choice of several values adds to the one that is on its way", veridgerCase("PG_LEDGER_MCP-TC-INT-NEWE02", async () => {
  const { user, sheet, apply } = await filtersOnTheirWay("issues");

  let box = await sheet();
  await choose(user, severalFilter("Status", within(box)), label("issueStatus", "OPEN"));
  await apply(box, 1);
  box = await sheet();
  await choose(user, severalFilter("Status", within(box)), label("issueStatus", "VERIFIED"));
  const second = await apply(box, 2);

  expect(second.getAll("status").toSorted()).toEqual(["OPEN", "VERIFIED"]);
}));

test("on a phone a date that the person empties is taken out of the filters", veridgerCase("PG_LEDGER_MCP-TC-INT-NEWE03", async () => {
  const issues = await sample("issues");
  const { user, sheet, apply } = await filtersOnTheirWay("issues", { dates: { ...(issues.props.dates as object), dateFrom: "2026-11-01", dateField: "created" } });

  const box = await sheet();
  await user.clear(within(box).getByLabelText("Start date"));
  const sent = await apply(box, 1);

  expect([sent.get("dateFrom"), sent.get("dateField"), sent.get("dateZone")]).toEqual([null, null, null]);
}));

test("the popover of dates of a desktop does not undo a reset that is on its way", veridgerCase("PG_LEDGER_MCP-TC-INT-NEWE04", async () => {
  const issues = await sample("issues");
  const { user, sent, answer } = await openPage("issues", { props: { dates: { ...(issues.props.dates as object), dateFrom: "2026-11-01", dateField: "created" } } });
  const reply = held();
  answer(() => reply.reply);

  await user.click(screen.getByRole("button", { name: "Reset filters" }));
  await waitFor(() => expect(sent).toHaveLength(1));
  await user.click(screen.getByRole("button", { name: /^2026-11-01/ }));
  const popover = await screen.findByRole("dialog", { name: "Date range" });
  expect((within(popover).getByLabelText("Start date") as HTMLInputElement).value).toBe("");
  await user.click(within(popover).getByRole("button", { name: "Apply" }));
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

  expect(sent).toHaveLength(1);
}));
