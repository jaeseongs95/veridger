// SPDX-License-Identifier: AGPL-3.0-or-later
// The search that every page has, the parts of a record and what the lists have in common.
import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { FOUND_KEY, forgetFound } from "@/lib/found";
import { closeDialog, openPage, openPanel, openPart, sample, withProps } from "./page";

veridgerKind("UNIT");

const DEVICES = ["desktop", "tablet", "phone"] as const;

beforeEach(() => localStorage.clear());
afterEach(() => vi.restoreAllMocks());

const address = () => location.pathname + location.search + location.hash;

test.each(DEVICES)(
  "the search opens by its button, Ctrl+K and a slash, leads to a record or a page, remembers the record and says when it fails (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8455", async (device) => {
    const hit = { entity: "issue", id: "STUDIO-I-0002", title: "The export loses a second", state: "VERIFIED" };
    const asked = vi.spyOn(globalThis, "fetch").mockImplementation(async () => Response.json({ items: [hit], more: true }));
    const before = Array.from({ length: 6 }, (_, at) => ({ ...hit, id: `STUDIO-I-100${at}`, title: `Found before ${at}` }));
    const { user, sent, answer } = await openPage("issues", { device });
    localStorage.setItem("veridger.found", JSON.stringify(before));
    const issue = await sample("issue");
    answer(() => ({ page: issue }));

    await user.click(screen.getByRole("button", { name: new RegExp(`^${t("ui.find")}( |$)`) }));
    await screen.findByRole("dialog", { name: t("ui.find") });
    await closeDialog(user);
    const typing = screen.getByRole("textbox", { name: t("ui.findInList") });
    fireEvent.keyDown(typing, { key: "/" });
    expect(screen.queryByRole("dialog"), "a slash that is typed stays a slash").toBeNull();
    fireEvent.keyDown(typing, { key: "k", ctrlKey: true });
    await screen.findByRole("dialog", { name: t("ui.find") });
    await closeDialog(user);
    fireEvent.keyDown(document.body, { key: "/" });
    const box = within(await screen.findByRole("dialog", { name: t("ui.find") }));

    // the words come as one change of the field: the search waits after the last letter, so letters one by one can ask twice
    await user.click(box.getByRole("combobox", { name: t("ui.find") }));
    await user.paste("second");
    expect((await box.findByRole("option", { name: /The export loses a second/ })).textContent).toContain("STUDIO-I-0002");
    expect(box.getByRole("status").textContent).toBe(t("ui.find.more"));
    expect(asked).toHaveBeenCalledOnce();
    expect(String(asked.mock.calls[0]![0])).toBe("/api/search?q=second&project=STUDIO");
    await user.keyboard("{Enter}");
    await waitFor(() => expect(sent.at(-1)!.url).toContain("/issues/STUDIO-I-0002"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(JSON.parse(localStorage.getItem("veridger.found")!), "every record that was found stays").toHaveLength(7);

    asked.mockImplementation(async () => new Response(null, { status: 503 }));
    const logged = vi.spyOn(console, "error").mockImplementation(() => {});
    fireEvent.keyDown(document.body, { key: "k", ctrlKey: true });
    const again = within(await screen.findByRole("dialog", { name: t("ui.find") }));
    expect(again.getByRole("option", { name: /The export loses a second/ }), "found before").toBeTruthy();
    await user.type(again.getByRole("combobox", { name: t("ui.find") }), t("nav.tasks"));
    expect(await again.findByText(t("ui.find.failed"))).toBeTruthy();
    expect(logged).toHaveBeenCalledWith("the search failed", expect.any(Error));
    await user.click(again.getByRole("option", { name: new RegExp(t("nav.tasks")) }));
    await waitFor(() => expect(sent.at(-1)!.url).toContain("/tasks"));
  }),
);

test.each(DEVICES)(
  "a record shows its text first, its other parts in tabs that the address names, and its details, tests and milestones in popups (%s)",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8456", async (device) => {
    const issue = await sample("issue");
    const { user } = await openPage(issue, { device });
    // the first list of tabs is the page's; the texts of the record have tabs of their own inside its first part
    const chosen = () => within(screen.getAllByRole("tablist")[0]!).getByRole("tab", { selected: true }).textContent;
    const first = chosen();

    expect(screen.getAllByRole("tabpanel")[0]!.textContent).toContain("재현 순서");
    expect((await openPart(user, t("deliverables.title"))).textContent).toContain("저장 경로를 임시 파일로");
    expect(screen.queryByText("재현 순서:")).toBeNull();
    const part = address();
    expect(part).toContain("#");
    for (const name of [t("item.metadata"), t("testsCard.title"), t("milestones.title")]) {
      expect((await openPanel(user, name)).textContent!.length, name).toBeGreaterThan(name.length);
      await closeDialog(user);
      expect(chosen(), "a popup leaves the part that is shown").toContain(t("deliverables.title"));
    }

    await openPage({ ...issue, url: part }, { device });
    expect(chosen()).toContain(t("deliverables.title"));
    await openPage({ ...issue, url: part.split("#")[0]! }, { device });
    expect(chosen()).toBe(first);
  }),
);

test(
  "every list has the number in its first column, a row names its newest milestone and how many more, and files are seen and taken from the row",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8457", async () => {
    for (const [name, header] of [["issues", t("col.id")], ["specs", t("col.id")], ["tasks", t("col.id")], ["tests", t("col.id")], ["reviews", t("col.id")], ["adrs", t("col.id")], ["reviews", t("col.id")], ["adrs", t("col.id")], ["deliverables", "#"], ["history", "#"]] as const) {
      await openPage(name);
      const [table] = screen.getAllByRole("table");
      const headers = within(table!).getAllByRole("columnheader").filter((one) => !one.querySelector("input[type=checkbox]"));
      expect(headers[0]!.textContent, name).toContain(header);
    }

    const issues = await sample("issues");
    const page = issues.props.page as { items: object[] };
    await openPage(withProps(issues, { page: { ...page, items: [{ ...page.items[0], milestones: ["18.0.0", "17.4.0", "17.3.0"] }] } }));
    const row = screen.getByText(/^18\.0\.0/).closest("td")!;
    expect(row.textContent).toContain(t("tests.cases.milestonesMore", 2));
    expect(row.textContent).not.toContain("17.4.0");

    const issue = await sample("issue");
    const record = issue.props.issue as { deliverables: object[] };
    const deliverables = [{ ...record.deliverables[0], id: 1, attachmentId: "one" }, { ...record.deliverables[0], id: 2, attachmentId: "many" }];
    const attachedFiles = { one: [{ seq: 4, fileName: "a.log" }], many: [{ seq: 1, fileName: "a.log" }, { seq: 2, fileName: "b.log" }] };
    const { user } = await openPage(withProps(issue, { issue: { ...record, deliverables }, attachedFiles }));
    const part = within(await openPart(user, t("deliverables.title")));
    const to = (what: string) => part.getAllByRole("link", { name: new RegExp(`^${what}:`) }).map((link) => link.getAttribute("href"));
    expect(to(t("attachment.view"))).toEqual(["/attachments/many/details", "/attachments/one/view?seq=4"]);
    expect(to(t("history.attachment.download"))).toEqual(["/attachments/many/details?preview=false", "/attachments/one/download?seq=4"]);
  }),
);

test("the records that were found before can be forgotten", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWE07", () => {
  localStorage.setItem(FOUND_KEY, JSON.stringify([{ entity: "issue", id: "STUDIO-I-0001", title: "A title", state: "OPEN" }]));

  forgetFound();

  expect(localStorage.getItem(FOUND_KEY)).toBeNull();
}));
