// SPDX-License-Identifier: AGPL-3.0-or-later
// The purposes of a project: what waits for a decision, what is confirmed and what is retired.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage, openPart, openRow, sample, withProps } from "./page";

veridgerKind("UNIT");

/** Chooses an action of the row of a purpose, which stands as a button in the row or, with `inMenu`, in its menu. */
async function rowAction(user: Awaited<ReturnType<typeof openPage>>["user"], id: string, name: string, inMenu: boolean) {
  const row = screen.getAllByRole("button", { name: new RegExp(`text of ${id}`) })[0]!.closest("tr, li") as HTMLElement;
  if (!inMenu) {
    const direct = within(row).getByRole("button", { name });
    await waitFor(() => expect((direct as HTMLButtonElement).disabled).toBe(false));
    await user.click(direct);
    return;
  }
  await user.click(within(row).getByRole("button", { name: "More actions" }));
  const item = await screen.findByRole("menuitem", { name });
  await waitFor(() => expect(item.getAttribute("aria-disabled")).not.toBe("true"));
  await user.click(item);
}

const purpose = (id: string, state: string, changes: Record<string, unknown> = {}) => ({
  id, projectId: "STUDIO", text: `text of ${id}`, state, proposedText: null, proposedBy: "codex:one", proposedAt: "2026-11-10T02:00:00Z", version: 1, ...changes,
});
const checked = (id: string, standing: string) => ({
  purpose: { id, text: `text of ${id}` },
  standing,
  endToEnd: [{ caseId: "CASE-E2E", bypass: true, standing: null, commit: "a5cbc5d04bea07e724f48d440b20abceeb86357d", at: "2026-12-01T00:00:00Z", otherCommit: true }],
  reference: [{ caseId: "CASE-UNIT", bypass: false, standing: "MET", commit: null, at: null, otherCommit: false }],
});

async function purposes(props: Record<string, unknown> = {}) {
  return withProps(await sample("purposes"), {
    operationKey: "key",
    purposes: [purpose("P-1", "PROPOSED"), purpose("P-2", "CONFIRMED"), purpose("P-3", "RETIRED"), purpose("P-4", "CONFIRMED", { proposedText: "" })],
    checks: [checked("P-2", "FAILED")],
    ...props,
  });
}

test("a proposal is confirmed or refused by the button that names it, with its version and a key of its own", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8543", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    const { user, sent } = await openPage(await purposes(), { device });

    await openPart(user, "Proposals to decide");
    expect((await openRow(user, /text of P-4/)).textContent).toContain("Retire it");
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    // a decision stands as a button in the row; the row of a phone is one button, so there it is in the menu
    await rowAction(user, "P-1", "Confirm P-1", device === "phone");
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ method: "POST", url: "/purposes/decide", form: { project: "STUDIO", id: "P-1", version: "1", operationKey: "key-P-1", action: "confirm", milestone: "2.0.0" } });
    await rowAction(user, "P-1", "Refuse P-1", device === "phone");
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.form.action).toBe("refuse");
  }
}));

test("retiring a confirmed purpose asks first", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8544", async () => {
  const { user, sent } = await openPage(await purposes());

  await rowAction(user, "P-2", "Retire P-2", true);
  const question = await screen.findByRole("alertdialog", { name: "Retire the purpose P-2?" });
  expect(sent).toHaveLength(0);
  await user.click(within(question).getByRole("button", { name: "Retire" }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ id: "P-2", action: "retire" });
}));

test("a confirmed purpose shows where it stands by its end-to-end cases, and the other cases only for reference", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8545", async () => {
  const { user } = await openPage(await purposes());

  const retired = screen.getAllByRole("tab", { name: /^Retired purposes\s*1$/ })[0];
  const confirmed = await openRow(user, /text of P-2/);
  for (const text of ["text of P-2", "Failed", "Way around it", "Not in this milestone", "a5cbc5d04...", "Not the commit of the latest run", "1 other linked cases, for reference only"]) expect(confirmed.textContent, text).toContain(text);
  expect(within(confirmed).getByRole("link", { name: "CASE-E2E" })).toBeDefined();
  expect(retired).toBeDefined();
}));

test("a refused decision is told on the page, and a project without a purpose says so", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8546", async () => {
  await openPage(await purposes({ formErrorDetail: "Changed meanwhile.", formOutdated: true }));
  expect(screen.getAllByRole("alert").map((one) => one.textContent).join()).toContain("Changed meanwhile.");
  expect(screen.getAllByRole("button", { name: "Load the present content" }).length).toBeGreaterThan(0);

  await openPage(await purposes({ purposes: [], checks: [] }));
  expect(screen.getByText("No purpose has been proposed for this project.")).toBeDefined();
}));
