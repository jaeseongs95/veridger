// SPDX-License-Identifier: AGPL-3.0-or-later
// The questions, the selection and the forms of the milestone list.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import { dialog, openPage, sample } from "./page";

veridgerKind("INT");

type Milestone = Record<string, unknown> & { id: string; name: string };

async function milestone(id: string, name: string, changed: Record<string, unknown> = {}): Promise<Milestone> {
  const [first] = (await sample("milestones")).props.milestones as Milestone[];
  return {
    ...first!, id, name, description: "", status: "ACTIVE", readinessState: "EMPTY", version: 0, closedUnverified: 0, done: 0, remaining: 0, total: 0,
    openIssues: 0, openTasks: 0, openSpecs: 0, testsUnmet: 0, items: 0, verifiedItems: 0, reportedItems: 0, unworkedItems: 0,
    testsTotal: 0, testsPassed: 0, uncheckedRecords: 0, ...changed,
  };
}
const ready = (id: string, name: string, changed: Record<string, unknown> = {}) => milestone(id, name, { readinessState: "READY_TO_CLOSE", done: 1, total: 1, ...changed });
const blocked = (id: string, name: string) => milestone(id, name, { readinessState: "BLOCKED", remaining: 1, total: 1, openTasks: 1 });

const open = (milestones: Milestone[], more: Record<string, unknown> = {}) => openPage("milestones", { props: { milestones, statusTab: "ACTIVE", ...more } });
type Opened = Awaited<ReturnType<typeof open>>;

const box = (name: string) => screen.getByRole("checkbox", { name: `Select milestone ${name}` }) as HTMLInputElement;
const checked = () => (screen.getAllByRole("checkbox", { name: /^Select milestone / }) as HTMLInputElement[]).filter((one) => one.checked).map((one) => one.getAttribute("aria-label")!.slice("Select milestone ".length));
const button = (name: string) => screen.getByRole("button", { name });
/** The name of a button or a choice that tells how many milestones it takes; the names here have no sign of a pattern. */
const counted = (name: string) => new RegExp(`^${name} \\(\\d+\\)$`);
/** A button of a selection. */
const bulk = (name: string) => screen.getByRole("button", { name: counted(name) });
const gone = () => waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
const all = (value: string | string[] | undefined) => (value === undefined ? [] : Array.isArray(value) ? value : [value]);
const field = (form: Record<string, string | string[]>, name: string) => all(form[name] ?? form[`${name}[]`] ?? form[`${name}[0]`]);

async function quickSelect(page: Opened, name: string): Promise<void> {
  await page.user.click(button("Select"));
  await page.user.click(await screen.findByRole("menuitem", { name: counted(name) }));
}

async function rowAction(page: Opened, name: string, action: string): Promise<void> {
  const row = box(name).closest("tr")!;
  await page.user.click(within(row).getByRole("button", { name: "More actions" }));
  await page.user.click(await screen.findByRole("menuitem", { name: action }));
}

test(
  "the bulk dialog groups the selection by readiness and offers no way to send while a milestone with open work is in it, telling why; without that one it sends every identifier with its version and no force",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7749", async () => {
    const empties = await Promise.all(["e-empty-1", "e-empty-2", "e-empty-3"].map((name) => milestone(name, name)));
    const rows = [await ready("r", "r-ready"), ...empties, await blocked("b", "b-blocked")];
    const page = await open(rows);

    await page.user.click(box("e-empty-1"));
    await quickSelect(page, "All ready to close");
    expect(checked()).toEqual(["r-ready"]);
    expect(screen.getByText("1 selected")).toBeTruthy();
    await page.user.click(bulk("Close…"));
    let asked = await dialog("Close 1 milestones?");
    expect(within(asked).getByText("Ready to close: 1")).toBeTruthy();
    expect(within(asked).getByText("r-ready")).toBeTruthy();
    expect(within(asked).queryByText(/^Empty:/)).toBeNull();
    expect(within(asked).getByRole("button", { name: "Close 1" })).toBeTruthy();
    await page.user.click(within(asked).getByRole("button", { name: "Cancel" }));
    await gone();

    await page.user.click(button("Clear selection"));
    for (const name of ["e-empty-1", "e-empty-2", "e-empty-3", "b-blocked"]) await page.user.click(box(name));
    await page.user.click(bulk("Close…"));
    asked = await dialog("These milestones cannot be closed yet");
    expect(within(asked).getByText(/^A milestone closes only when all of its items are done\./)).toBeTruthy();
    for (const name of ["e-empty-1", "e-empty-2", "e-empty-3"]) expect(within(asked).getByText(`${name} — nothing is linked`)).toBeTruthy();
    expect(within(asked).getByText("b-blocked — 1 not done")).toBeTruthy();
    expect(within(asked).queryByText(/^Ready to close:/)).toBeNull();
    expect(within(asked).queryByRole("button", { name: /^Close \d/ })).toBeNull();
    expect(within(asked).queryByRole("checkbox")).toBeNull();
    await page.user.click(within(asked).getAllByRole("button", { name: "Close" }).at(-1)!);
    await gone();
    expect(page.sent).toHaveLength(0);

    await page.user.click(box("b-blocked"));
    await page.user.click(bulk("Close…"));
    asked = await dialog("Close 3 milestones?");
    await page.user.click(within(asked).getByRole("button", { name: "Close 3" }));
    await waitFor(() => expect(page.sent).toHaveLength(1));
    const [sent] = page.sent;
    expect(sent!.method).toBe("POST");
    expect(sent!.url).toContain("/milestones/status/bulk");
    expect(field(sent!.form, "status")).toEqual(["CLOSED"]);
    expect(field(sent!.form, "project")).toEqual(["STUDIO"]);
    expect(field(sent!.form, "milestoneIds")).toEqual(["e-empty-1", "e-empty-2", "e-empty-3"]);
    expect(field(sent!.form, "versions")).toEqual(["0", "0", "0"]);
    expect(Object.keys(sent!.form).some((name) => name.startsWith("force"))).toBe(false);
  }),
);

test(
  "the edit dialog of a milestone sends the version that the list shows of that milestone",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10110", async () => {
    const page = await open([await milestone("other", "other"), await milestone("changed", "changed", { version: 1, description: "a description" })]);
    const filled: string[] = [];
    for (const name of ["changed", "other", "changed"]) {
      await rowAction(page, name, "Edit");
      const form = await dialog("Edit milestone");
      filled.push((within(form).getByRole("textbox", { name: /Milestone name/ }) as HTMLInputElement).value);
      if (filled.length < 3) {
        await page.user.click(within(form).getByRole("button", { name: "Close" }));
        await gone();
      }
    }
    expect(filled).toEqual(["changed", "other", "changed"]);

    await page.user.click(within(await dialog("Edit milestone")).getByRole("button", { name: "Save" }));
    await waitFor(() => expect(page.sent).toHaveLength(1));
    expect(page.sent[0]!.url).toContain("/milestones/edit");
    expect(page.sent[0]!.form).toMatchObject({ milestoneId: "changed", version: "1", name: "changed", description: "a description" });
  }),
);

test(
  "the quick selection checks every milestone that it names, more than fifty as well, and the count follows a box that is unchecked",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7750", async () => {
    const rows = await Promise.all(Array.from({ length: 60 }, (_, index) => milestone(`m${index}`, `empty-${index}`)));
    const page = await open(rows);
    await page.user.click(box("empty-0"));
    await quickSelect(page, "All empty ones");
    expect(screen.getByText("60 selected")).toBeTruthy();
    // the list shows 25 rows at a time; every page has all of its rows checked
    const seen: string[] = [...checked()];
    expect(seen).toHaveLength(25);
    for (let turn = 0; turn < 2; turn++) {
      await page.user.click(screen.getByRole("button", { name: "Next" }));
      seen.push(...checked());
    }
    expect(new Set(seen).size).toBe(60);
    await page.user.click(box("empty-55"));
    expect(screen.getByText("59 selected")).toBeTruthy();
  }),
);

test(
  "closing one milestone that is not ready asks first, says why it cannot be closed and sends nothing, also the second time; a ready milestone is closed at once",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7751", async () => {
    const page = await open([await blocked("b", "b-blocked"), await ready("r", "r-ready")]);
    for (let round = 0; round < 2; round++) {
      await rowAction(page, "b-blocked", "Close…");
      const asked = await dialog("Milestone b-blocked cannot be closed yet");
      expect(within(asked).getByText("Items not verified and tests not passed: 1")).toBeTruthy();
      expect(within(asked).getByText("A milestone closes only when all of its items are done.")).toBeTruthy();
      // nothing can be sent, so the dialog is only closed; the count leads to what is left
      expect(within(asked).getAllByRole("button").map((one) => one.textContent)).toEqual(["", "Close"]);
      expect(within(asked).getAllByRole("link").length, "a count leads to the rows that are left").toBeGreaterThan(0);
      await page.user.click(within(asked).getAllByRole("button", { name: "Close" }).at(-1)!);
      await gone();
    }
    expect(page.sent).toHaveLength(0);

    await rowAction(page, "r-ready", "Close…");
    await waitFor(() => expect(page.sent).toHaveLength(1));
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(page.sent[0]!.url).toContain("/milestones/status");
    expect(page.sent[0]!.form).toMatchObject({ milestoneId: "r", version: "0", status: "CLOSED" });
    expect(Object.keys(page.sent[0]!.form)).not.toContain("force");
  }),
);

test(
  "closing a ready milestone with items that were closed without verification asks first and tells their number, and still can be sent; a selection tells the sum, and activating tells nothing",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9757", async () => {
    const rows = [
      await ready("u1", "u-first", { closedUnverified: 1 }),
      await ready("u2", "u-second", { closedUnverified: 1 }),
      await ready("r", "r-ready"),
      await ready("c", "u-closed", { closedUnverified: 1, status: "CLOSED" }),
    ];
    const page = await open(rows, { statusTab: "ALL" });
    expect(screen.getAllByText("Not an issue, merged or cancelled 1")).toHaveLength(3);

    const told = () => within(screen.getByRole("dialog")).queryByText(/of the done items were closed as not an issue/)?.textContent ?? null;
    const cancel = async () => {
      await page.user.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Cancel" }));
      await gone();
    };
    await rowAction(page, "u-first", "Close…");
    await dialog("Close milestone u-first?");
    expect(told()).toMatch(/^1 of the done items/);
    expect(within(screen.getByRole("dialog")).getAllByRole("button").map((one) => one.textContent)).toContain("Close milestone");
    expect(page.sent).toHaveLength(0);
    await cancel();

    for (const name of ["u-first", "u-second", "r-ready"]) await page.user.click(box(name));
    await page.user.click(bulk("Close…"));
    await dialog("Close 3 milestones?");
    expect(told()).toMatch(/^2 of the done items/);
    await cancel();

    await page.user.click(button("Clear selection"));
    await page.user.click(box("u-closed"));
    await page.user.click(bulk("Activate again"));
    await dialog("Activate 1 milestones?");
    expect(told()).toBeNull();
    await cancel();

    await page.user.click(button("Clear selection"));
    await page.user.click(box("r-ready"));
    await page.user.click(bulk("Close…"));
    await dialog("Close 1 milestones?");
    expect(told()).toBeNull();
  }),
);

test(
  "closing or archiving one empty milestone asks first, saying that nothing is linked, and sends nothing; a selection names the empty one; a ready milestone is archived at once",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7752", async () => {
    const page = await open([await milestone("e", "e-empty"), await ready("r", "r-ready")]);
    const cancel = async () => {
      await page.user.click(within(screen.getByRole("dialog")).getByRole("button", { name: "Cancel" }));
      await gone();
    };
    for (const [action, title, submit] of [
      ["Close…", "Close milestone e-empty?", "Close milestone"],
      ["Archive…", "Archive milestone e-empty?", "Archive"],
    ] as const) {
      await rowAction(page, "e-empty", action);
      const asked = await dialog(title);
      expect(within(asked).getByText("No issues, tasks or specs are linked.")).toBeTruthy();
      expect(within(asked).getAllByRole("button").map((one) => one.textContent)).toContain(submit);
      await cancel();
    }
    for (const name of ["e-empty", "r-ready"]) await page.user.click(box(name));
    await page.user.click(bulk("Archive…"));
    expect(within(await dialog("Archive 2 milestones?")).getByText("e-empty — nothing is linked")).toBeTruthy();
    await cancel();
    await page.user.click(button("Clear selection"));
    await page.user.click(box("r-ready"));
    await page.user.click(bulk("Archive…"));
    const asked = await dialog("Archive 1 milestones?");
    expect(within(asked).getByText("r-ready")).toBeTruthy();
    expect(within(asked).getByRole("button", { name: "Archive 1" })).toBeTruthy();
    await cancel();
    expect(page.sent).toHaveLength(0);

    await rowAction(page, "r-ready", "Archive…");
    await waitFor(() => expect(page.sent).toHaveLength(1));
    expect(page.sent[0]!.url).toContain("/milestones/status");
    expect(page.sent[0]!.form).toMatchObject({ milestoneId: "r", version: "0", status: "ARCHIVED" });
  }),
);

test(
  "after a status change, of one milestone and of a selection, the page keeps its place and the result is announced by the live region, which keeps its node",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7753", async () => {
    const rows = await Promise.all(["z-1", "z-2", "z-3"].map((name) => milestone(name, name, { status: "ARCHIVED" })));
    for (const several of [false, true]) {
      const page = await open(rows, { statusTab: "ALL" });
      const shown = await sample("milestones");
      shown.props.milestones = rows;
      shown.props.flashKey = several ? "milestones.bulkStatusSaved.ACTIVE" : "milestones.statusSaved";
      shown.props.flashArgs = several ? [2] : [];
      page.answer(() => ({ page: shown }));
      const region = screen.getAllByRole("status").find((one) => one.textContent === "")!;
      expect(region).toBeTruthy();
      const scroll = vi.spyOn(window, "scrollTo");
      if (several) {
        for (const name of ["z-1", "z-2"]) await page.user.click(box(name));
        await page.user.click(bulk("Activate again"));
        await page.user.click(within(await dialog("Activate 2 milestones?")).getByRole("button", { name: "Activate 2" }));
      } else {
        await rowAction(page, "z-3", "Activate again");
      }
      await waitFor(() => expect(region.textContent).toBe(several ? "Activated 2 milestones." : "Milestone status updated."));
      expect(region.isConnected).toBe(true);
      expect(scroll).not.toHaveBeenCalledWith(0, 0);
      scroll.mockRestore();
    }
  }),
);

test(
  "the quick selection of the ready ones leaves out a milestone that is closed already",
  veridgerCase("PG_LEDGER_MCP-TC-INT-NEWE10", async () => {
    const rows = [await ready("r", "r-ready"), await ready("c", "c-closed", { status: "CLOSED" })];
    const page = await open(rows, { statusTab: "ALL" });

    await quickSelect(page, "All ready to close");

    expect(checked()).toEqual(["r-ready"]);
  }),
);
