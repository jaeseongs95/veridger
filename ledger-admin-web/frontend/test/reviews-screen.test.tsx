// SPDX-License-Identifier: AGPL-3.0-or-later
// The work that waits for an independent review, and the page of the review guidelines.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { dialog, openPage, sample, withProps } from "./page";

veridgerKind("UNIT");

const at = (link: HTMLElement) => new URL(link.getAttribute("href")!, "http://console.test");

test("the menu leads to the reviews, which count what waits and what was returned and lead to the guidelines", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8547", async () => {
  await openPage("overview");
  expect(screen.getByRole("link", { name: "Reviews" }).getAttribute("href")).toContain("/reviews");

  await openPage("reviews");
  const tabs = within(screen.getByRole("navigation", { name: "Which items" })).getAllByRole("link");
  expect(tabs.map((tab) => tab.textContent)).toEqual(["Waiting for review24", "Returned0"]);
  expect(tabs[0]!.getAttribute("aria-current")).toBe("page");
  expect(at(tabs[1]!).searchParams.get("show")).toBe("returned");
  expect(at(screen.getByRole("link", { name: "Review guidelines" })).pathname).toBe("/reviews/guidelines");
}));

test("each waiting item leads to its record and its reason can be read in full", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8548", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    const { user } = await openPage("reviews", { device });

    expect(screen.getAllByRole("link").map((link) => link.getAttribute("href"))).toContain("/issues/STUDIO-I-0001");
    const reason = "고친 커밋과 회귀 시험으로 해결을 보고한다.";
    const rows = ((await sample("reviews")).props.page as { items: unknown[] }).items.length;
    expect(rows).toBeGreaterThan(0);
    if (device === "desktop") {
      // the reason has a column of its own, which opens it: no row has a menu
      expect(screen.queryAllByRole("button", { name: "More actions" })).toHaveLength(0);
      const openers = screen.getAllByRole("button", { name: reason });
      expect(openers).toHaveLength(rows);
      await user.click(openers.at(-1)!);
    } else {
      const list = screen.getByRole(device === "phone" ? "list" : "table", { name: "Independent review" });
      const menus = within(list).getAllByRole("button", { name: "More actions" });
      expect(menus).toHaveLength(rows);
      await user.click(menus.at(-1)!);
      await user.click(await screen.findByRole("menuitem", { name: "Reason" }));
    }
    expect((await dialog("Reason")).textContent).toContain(reason);
  }
}));

test("an empty review list says which list is empty", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8549", async () => {
  const page = await sample("reviews");
  const empty = { ...(page.props.page as object), items: [] };
  await openPage(withProps(page, { page: empty }));
  expect(screen.getByText("Nothing waits for a review.")).toBeDefined();
  await openPage(withProps(page, { page: empty, show: "returned" }));
  expect(screen.getByText("No returned work waits for a new report.")).toBeDefined();
}));

test("the guidelines are shown with who saved them and are edited and saved with their version", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8550", async () => {
  const { user, sent } = await openPage("review-guidelines");

  expect(screen.getByRole("heading", { level: 1 }).textContent).toBe("Review guidelines");
  expect(screen.getByRole("link", { name: "Open the example" }).getAttribute("href")).toMatch(/github\.com\/.*\/docs\/independent-review\.md$/);
  await user.click(screen.getByRole("button", { name: "Edit" }));
  const box = screen.getByRole("textbox", { name: "Guidelines (Markdown)" });
  await user.clear(box);
  await user.type(box, "Open the evidence.");
  await user.click(screen.getByRole("button", { name: "Save guidelines" }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]).toMatchObject({ method: "POST", url: "/reviews/guidelines", form: { guidelines: "Open the evidence.", version: "1" } });
}));

test("a refused save comes back with the form open and the reason, and cancelling shows the text again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8551", async () => {
  const page = await sample("review-guidelines");
  const { user } = await openPage(withProps(page, { formErrorDetail: "The guidelines were changed.", form: { guidelines: "My text", version: 1 } }));

  expect((screen.getByRole("textbox", { name: "Guidelines (Markdown)" }) as HTMLTextAreaElement).value).toBe("My text");
  expect(screen.getByRole("alert").textContent).toContain("The guidelines were changed.");
  await user.click(screen.getByRole("button", { name: "Cancel" }));
  expect(screen.queryByRole("textbox", { name: "Guidelines (Markdown)" })).toBeNull();

  await openPage(withProps(page, { current: null, form: { guidelines: "", version: 0 } }));
  expect(screen.getAllByText("No guidelines are set.").length).toBeGreaterThan(0);
}));
