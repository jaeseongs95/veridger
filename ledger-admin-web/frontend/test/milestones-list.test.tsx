// SPDX-License-Identifier: AGPL-3.0-or-later
// The milestone list: its tabs, rows, forms and refusals.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { dialog, openPage, sample, settled } from "./page";

veridgerKind("UNIT");

const rowOf = (name: string) => screen.getByRole("checkbox", { name: `Select milestone ${name}` }).closest("tr")!;

test(
  "the list links every milestone to its page and offers the tabs of the states with their numbers",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8517", async () => {
    await openPage("milestones");
    const tabs = screen.getByRole("navigation", { name: "Milestone status" });
    for (const status of ["ACTIVE", "CLOSED", "ARCHIVED", "ALL"]) {
      expect(
        within(tabs)
          .getAllByRole("link")
          .some((link) => link.getAttribute("href")!.includes(`status=${status}`)),
      ).toBe(true);
    }
    expect(screen.getAllByRole("link", { name: /^2\.0\.0/ })[0]!.getAttribute("href")).toContain("milestoneId=studio-ms-3");
  }),
);

test(
  "a status change from the row of each milestone posts the identifier of that milestone",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8518", async () => {
    const data = await sample("milestones");
    const rows = data.props.milestones as { id: string; name: string; status: string }[];
    // both ways of the change are in the sample, so each of the two below is checked
    expect(new Set(rows.map((one) => one.status === "ACTIVE"))).toEqual(new Set([true, false]));
    for (const one of rows) {
      const page = await openPage(data);
      await page.user.click(within(rowOf(one.name)).getByRole("button", { name: "More actions" }));
      await page.user.click(await screen.findByRole("menuitem", { name: one.status === "ACTIVE" ? "Close…" : "Activate again" }));
      if (one.status === "ACTIVE") {
        // a milestone with open work is only explained
        await dialog(/cannot be closed yet/);
        expect(page.sent).toHaveLength(0);
      } else {
        await waitFor(() => expect(page.sent).toHaveLength(1));
        expect(page.sent[0]!.form.milestoneId).toBe(one.id);
      }
    }
  }),
);

test(
  "a new milestone is typed into a dialog and posted with the project and the tab",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8519", async () => {
    const page = await openPage("milestones");
    expect(screen.queryByRole("textbox", { name: /Milestone name/ })).toBeNull();
    await page.user.click(screen.getByRole("button", { name: "Add a milestone" }));
    const form = await dialog("Add a milestone");
    await page.user.type(within(form).getByRole("textbox", { name: /Milestone name/ }), "3.0.0");
    await page.user.type(within(form).getByRole("textbox", { name: /Description/ }), "Next");
    await page.user.click(within(form).getByRole("button", { name: "Save" }));
    await waitFor(() => expect(page.sent).toHaveLength(1));
    expect(page.sent[0]!.url).toContain("/milestones");
    expect(page.sent[0]!.form).toMatchObject({ project: "STUDIO", tab: "ALL", name: "3.0.0", description: "Next" });
  }),
);

test(
  "an edit refused because the content changed keeps what was typed and the version it was opened with, says so and offers the present content",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8520", async () => {
    const page = await openPage("milestones");
    const newer = await sample("milestones");
    const rows = newer.props.milestones as { version: number }[];
    for (const one of rows) one.version = 9;
    Object.assign(newer.props, {
      formErrorDetail: "The content changed after you opened this page, so nothing was saved.",
      formOutdated: true,
    });
    page.answer(() => ({ status: 409, page: newer }));

    await page.user.click(within(rowOf("2.0.0")).getByRole("button", { name: "More actions" }));
    await page.user.click(await screen.findByRole("menuitem", { name: "Edit" }));
    const form = await dialog("Edit milestone");
    const name = within(form).getByRole("textbox", { name: /Milestone name/ }) as HTMLInputElement;
    await page.user.clear(name);
    await page.user.type(name, "Autumn");
    await page.user.click(within(form).getByRole("button", { name: "Save" }));

    expect((await within(form).findByRole("alert")).textContent).toContain("so nothing was saved.");
    expect(within(form).getByRole("button", { name: "Load the present content" })).toBeTruthy();
    expect(name.value).toBe("Autumn");
    await settled();
    await page.user.click(within(form).getByRole("button", { name: "Save" }));
    await waitFor(() => expect(page.sent).toHaveLength(2));
    expect(page.sent[1]!.form.version).toBe("2");
  }),
);

test(
  "a selection that was refused stays selected",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8521", async () => {
    await openPage("milestones", { props: { chosenMilestones: ["studio-ms-3:2"] } });
    expect((screen.getByRole("checkbox", { name: "Select milestone 2.0.0" }) as HTMLInputElement).checked).toBe(true);
  }),
);

test.each([
  ["Archived 2 milestones.", "milestones.bulkStatusSaved.ARCHIVED", [2]],
  ["Closed 3 milestones.", "milestones.bulkStatusSaved.CLOSED", [3]],
  ["Activated 1 milestone (1 already active).", "milestones.bulkStatusPartial.ACTIVE", [1, 1]],
  ["Archived 1 milestone (2 already archived).", "milestones.bulkStatusPartial.ARCHIVED", [1, 2]],
  ["Archived 2 milestones (1 already archived).", "milestones.bulkStatusPartial.ARCHIVED", [2, 1]],
] as const)(
  "the result of a bulk change counts its milestones in the right number: %s",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8522", async (text, key, args) => {
    await openPage("milestones", { props: { flashKey: key, flashArgs: [...args] } });
    expect(screen.getAllByRole("status").map((one) => one.textContent)).toContain(text);
  }),
);

test(
  "a list without rows says so, and without a project there is nothing to add",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8523", async () => {
    await openPage("milestones", { props: { milestones: [] } });
    expect(screen.getByText("No milestones match this view.")).toBeTruthy();
    const choice = (await sample("milestones")).props.choice as object;
    await openPage("milestones", { props: { choice: { ...choice, selected: null } } });
    expect(screen.queryByRole("button", { name: "Add a milestone" })).toBeNull();
  }),
);

test.each(["tablet", "phone"] as const)(
  "the %s list names every milestone and links it to its page",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8524", async (device) => {
    await openPage("milestones", { device });
    expect(screen.getAllByRole("link", { name: /^2\.0\.0/ })[0]!.getAttribute("href")).toContain("milestoneId=studio-ms-3");
  }),
);
