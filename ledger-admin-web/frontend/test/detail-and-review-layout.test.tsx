// SPDX-License-Identifier: AGPL-3.0-or-later
// The pages of one record, the reviews and the popups of the detail screens: names, numbers, focus and width.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { dialog, openPage, sample, withProps } from "./page";

veridgerKind("UNIT");

test("a record without a verification shows no stray number beside the name of the button", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8663", async () => {
  await openPage("task");
  expect(screen.getByRole("button", { name: /^Verification/ }).textContent).toBe("Verification");
}));

test("the one button of a record stands beside the first line of its content, not on a line of its own", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8664", async () => {
  for (const name of ["verification", "adr"]) {
    await openPage(name);
    expect(screen.getByRole("button", { name: "Details" }).parentElement!.classList.contains("float-right"), name).toBe(true);
  }
}));

test("going back from a row of the check before release puts the focus on that row again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8665", async () => {
  const { user } = await openPage("ms-issues");
  await user.click(screen.getByRole("button", { name: /^Check before release/ }));
  const box = await dialog("Check before release");
  const row = within(box).getByRole("button", { name: /같은 문서는 어느 플랫폼에서나/ });

  await user.click(row);
  await user.click(within(box).getByRole("button", { name: "Back to the list" }));

  await waitFor(() => expect(document.activeElement).toBe(row));
}));

test("going back from one entry of the tests of a task puts the focus on its row again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8666", async () => {
  const card = (await sample("task")).props.testsCard as object;
  const asked = [{ historyId: 1, caseId: "STUDIO-TC-UNIT-0001", title: "the asked case", met: false, reason: "why", askedBy: "token:owner", askedAt: "2026-12-01T00:00:00Z" }];
  const { user } = await openPage("task", { props: { testsCard: { ...card, asked } } });
  await user.click(screen.getByRole("button", { name: /^Tests/ }));
  const box = await dialog("Tests");
  const row = within(box).getByRole("button", { name: "the asked case" });

  await user.click(row);
  await user.click(within(box).getByRole("button", { name: "All tests of the work" }));

  await waitFor(() => expect(document.activeElement).toBe(row));
}));

test("on a phone the way to the review guidelines is named in words", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8667", async () => {
  const { user } = await openPage("reviews", { device: "phone" });
  expect(screen.queryByRole("link", { name: "Review guidelines" })).toBeNull();

  // the menu of the head stands before the menus of the rows
  await user.click(screen.getAllByRole("button", { name: "More actions" })[0]!);

  const item = await screen.findByRole("menuitem", { name: "Review guidelines" });
  expect(item.textContent).toBe("Review guidelines");
}));

test("a narrowed review list without a row offers to reset its filters", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8668", async () => {
  const page = await sample("reviews");
  await openPage(withProps(page, { page: { ...(page.props.page as object), items: [] }, filter: { ...(page.props.filter as object), q: "nothing", kind: "spec" } }));

  const reset = screen.getByRole("link", { name: "Reset filters" });
  const address = new URL(reset.getAttribute("href")!, "http://console.test");
  expect([address.pathname, address.searchParams.get("show"), address.searchParams.get("q"), address.searchParams.get("kind")]).toEqual(["/reviews", "waiting", null, null]);
}));

test("a kind of review with nothing tells its number to a screen reader only, and both kinds stay", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8669", async () => {
  await openPage("reviews");
  const [waiting, returned] = within(screen.getByRole("navigation", { name: "Which items" })).getAllByRole("link");
  expect(within(returned!).getByText("0").classList.contains("sr-only")).toBe(true);
  expect(within(waiting!).getByText("24").classList.contains("sr-only")).toBe(false);
}));

test("the page of the guidelines says its name once and underlines the link in its sentence", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8670", async () => {
  await openPage("review-guidelines");
  expect(within(screen.getByRole("main")).getAllByText("Review guidelines")).toHaveLength(1);
  expect(screen.getByRole("link", { name: "Open the example" }).classList.contains("underline")).toBe(true);
}));

test("the button that shows the whole of a long title does not stick out of its place", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8671", async () => {
  const tall = vi.spyOn(Element.prototype, "scrollHeight", "get").mockReturnValue(100);
  try {
    await openPage("adr");
    const button = screen.getByRole("button", { name: "Show the whole title" });
    expect([...button.classList].filter((name) => name.startsWith("-m"))).toEqual([]);
  } finally {
    tall.mockRestore();
  }
}));

test("a long name of a milestone in the overview breaks between its words and ends with an ellipsis", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8672", async () => {
  const [first, ...rest] = (await sample("overview")).props.milestoneReadiness as object[];
  const name = "Release of the new export pipeline for every supported platform and every document";
  await openPage("overview", { props: { milestoneReadiness: [{ ...first, name }, ...rest] } });

  const shown = screen.getByTitle(name);
  expect(shown.classList.contains("break-all")).toBe(false);
  expect(shown.classList.contains("wrap-anywhere")).toBe(true);
  expect([...shown.classList].some((one) => one.startsWith("line-clamp-"))).toBe(true);
}));

test("the button of the check before release may become narrower than its words", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8673", async () => {
  await openPage("ms-issues");
  const button = screen.getByRole("button", { name: /^Check before release/ });
  expect(button.classList.contains("shrink-0")).toBe(false);
  expect(button.classList.contains("max-w-full")).toBe(true);
}));
