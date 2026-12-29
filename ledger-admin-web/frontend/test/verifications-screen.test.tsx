// SPDX-License-Identifier: AGPL-3.0-or-later
// The verification records: their list, one record with its retraction, and what a completion without a passing check asks for.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { closeDialog, dialog, type Opened, openPage, openPanel, openPart, type PageData, sample } from "./page";

veridgerKind("INT");

const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });
const region = (name: string) => screen.getByRole("region", { name });
const RETRACTION = "Recorded against the wrong task by mistake.";

async function headAction(user: Opened["user"], name: string) {
  const button = screen.queryByRole("button", { name });
  if (button) return user.click(button);
  await user.click(screen.getByRole("button", { name: "More actions" }));
  await user.click(await screen.findByRole("menuitem", { name }));
}

/** A task that can be completed, with what the completion still misses. */
async function taskPage(choices: Record<string, unknown>, props: Record<string, unknown> = {}) {
  const page = await sample("task");
  return withProps(page, {
    statusChoices: { ...(page.props.statusChoices as object), targets: ["ACTIVE", "COMPLETED", "CANCELLED"], completion: "COMPLETED", verificationGap: null, testsBlocked: false, ...choices },
    ...props,
  });
}

async function openStatus(user: Opened["user"]) {
  await headAction(user, "Change state");
  const box = await dialog("Change the state");
  return {
    box,
    choose: (to: string) => user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), to),
    reason: () => within(box).getByRole("textbox", { name: "Reason" }),
    submit: () => within(box).getByRole("button", { name: /^(Change state|Complete with waived .*)$/ }),
  };
}

test(
  "the pages of an issue, a specification and a task show and change their state where there is no verification to tell",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7928", async () => {
    for (const name of ["issue", "spec", "task"]) {
      const { user } = await openPage(name, { props: { verification: null } });

      expect(screen.queryByRole("button", { name: /^Verification/ }), name).toBeNull();
      await headAction(user, "Change state");
      expect(await dialog("Change the state"), name).toBeDefined();
    }
  }),
);

test(
  "the state dialog warns only when the completion is chosen, shows the waiver field then, names the button after a waiver reason, and sends the reason with the form; the page shows the failed latest record",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7930", async () => {
    const page = await taskPage({ verificationGap: "LATEST_FAILED" });
    const latest = { id: "STUDIO-VER-0010", result: "FAIL", performedAt: "2026-12-09T22:00:00Z", recordedAt: "2026-12-09T22:00:00Z", performedBy: "codex:one", retracted: false, items: 3, passed: 1, failed: 2, notApplicable: 0 };
    page.props.verification = { ...(page.props.verification as object), latest, recent: [latest], total: 1, status: "LATEST_FAILED" };
    const { user, sent } = await openPage(page);

    const card = await openPanel(user, "Verification");
    expect(within(card).getByRole("link", { name: "STUDIO-VER-0010" })).toBeDefined();
    expect(card.textContent).toContain("Failed");
    await closeDialog(user);
    const status = await openStatus(user);
    const waiver = () => within(status.box).queryByRole("textbox", { name: /Verification waiver reason/ });
    const note = () => within(status.box).queryByText(/The latest verification of this item failed/);
    expect(note()).toBeNull();
    expect(waiver()).toBeNull();
    await status.choose("COMPLETED");
    expect(note()).not.toBeNull();
    const announced = note()!.closest("[aria-live], [role=status], [role=alert]");
    expect(status.submit().textContent).toBe("Change state");
    await user.type(waiver()!, "The bench is broken.");
    expect(status.submit().textContent).toBe("Complete with waived verification");
    await status.choose("CANCELLED");
    expect(note()).toBeNull();
    expect(waiver()).toBeNull();
    const labelOnOther = status.submit().textContent;
    await status.choose("COMPLETED");
    await user.type(status.reason(), "the owner decided this at the console");
    await user.click(status.submit());

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ method: "POST", url: "/tasks/status?id=STUDIO-T-0003", form: { to: "COMPLETED", verificationWaivedReason: "The bench is broken." } });
    expect(labelOnOther, "a state that is no completion is not named after the waiver").toBe("Change state");
    expect(announced, "the warning that appears is announced").not.toBeNull();
  }),
);

const listed = (changes: Record<string, unknown>) => ({
  kind: "verification", at: "2026-12-27T22:00:00Z", id: "STUDIO-VER-0028", historyId: null, result: "PASS", retracted: false, actor: "codex:audit", items: 3, passed: 3, failed: 0, evidence: 1,
  targets: [{ entity: "task", id: "STUDIO-T-0001", title: "Task to check", state: "ACTIVE", found: true }], toState: null, reason: null, ...changes,
});

test(
  "the menu item of the verification list is current, the waiver reason is read from the row of its completion, and the page of a record opens the retraction dialog with a required reason",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7931", async () => {
    const list = await sample("verifications");
    const waiver = listed({ kind: "waiver", id: null, historyId: 5, result: null, toState: "COMPLETED", reason: "No bench this week.", targets: [{ entity: "task", id: "STUDIO-T-0002", title: "Task completed without a check", state: "COMPLETED", found: true }] });
    const opened = await openPage(withProps(list, { page: { ...(list.props.page as object), items: [listed({}), waiver] } }));

    const current = screen.getAllByRole("link", { current: "page" }).map((link) => link.getAttribute("href")!.split("?")[0]);
    expect(current).toContain("/verifications");
    await opened.user.click(screen.getByRole("button", { name: "Task completed without a check" }));
    expect((await dialog("Waiver reason")).textContent).toContain("No bench this week.");
    expect((await dialog("Waiver reason")).textContent).toContain("Completed as Completed without a passing check");

    const { user, sent } = await openPage("verification");
    expect(screen.queryByRole("dialog")).toBeNull();
    await headAction(user, "Retract this record");
    const box = await dialog("Retract verification STUDIO-VER-0010");
    const reason = within(box).getByRole("textbox", { name: "Reason of the retraction" }) as HTMLTextAreaElement;
    expect(reason.required).toBe(true);
    expect(reason.minLength).toBe(10);
    await user.type(reason, RETRACTION);
    await user.click(within(box).getByRole("button", { name: "Retract" }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ method: "POST", url: "/verifications/STUDIO-VER-0010/retract", form: { reason: RETRACTION, operationKey: "e66544fd-ddd9-4050-8666-e43fcad2aef0" } });
  }),
);

test(
  "a refused retraction keeps the retraction dialog open with the reason and why it was refused, and a retracted record says when in the time of the reader",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7932", async () => {
    const page = await sample("verification");
    const { user, answer } = await openPage(page);

    await headAction(user, "Retract this record");
    const box = await dialog("Retract verification STUDIO-VER-0010");
    const reason = () => within(box).getByRole("textbox", { name: "Reason of the retraction" }) as HTMLTextAreaElement;
    await user.type(reason(), "short");
    answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "The reason is too short.", retractFailed: true, retractReason: "short", fieldErrors: { reason: "Say more." } }) }));
    await user.click(within(box).getByRole("button", { name: "Retract" }));
    await waitFor(() => expect(within(box).getByRole("alert").textContent).toContain("The reason is too short."));
    expect(reason().value).toBe("short");

    const at = "2026-12-10T04:05:00Z";
    const detail = { ...(page.props.verificationDetail as object), retraction: { reason: RETRACTION, retractedBy: "token:owner", retractedAt: at } };
    await openPage(withProps(page, { verificationDetail: detail }));
    expect(screen.getByText(RETRACTION)).toBeDefined();
    const times = [...document.querySelectorAll("time")].filter((time) => time.getAttribute("datetime") === at);
    expect(times).toHaveLength(1);
    expect(times[0]!.textContent).not.toBe("");
    expect(times[0]!.textContent).not.toBe(at);
    expect(times[0]!.getAttribute("title")).not.toBe(at);
    expect(screen.queryByRole("button", { name: "Retract this record" })).toBeNull();
  }),
);

test(
  "the state dialog warns about unmet tests only on completion, shows the test waiver field, names the button after its reason, and sends testsWaivedReason",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7933", async () => {
    const { user, sent } = await openPage(await taskPage({ testsBlocked: true, testsUnmet: 1, testsMembers: 1 }));

    const status = await openStatus(user);
    const waiver = () => within(status.box).queryByRole("textbox", { name: /Test waiver reason/ });
    const note = () => within(status.box).queryByText("1 of 1 scoped test cases are unmet. Saving will be refused. To complete anyway, give a test waiver reason below.");
    expect(note()).toBeNull();
    expect(waiver()).toBeNull();
    await status.choose("COMPLETED");
    expect(note()).not.toBeNull();
    expect(status.submit().textContent).toBe("Change state");
    await user.type(waiver()!, "Lab device offline");
    expect(status.submit().textContent).toBe("Complete with waived tests");
    await status.choose("CANCELLED");
    expect(note()).toBeNull();
    expect(waiver()).toBeNull();
    await status.choose("COMPLETED");
    await user.type(status.reason(), "the owner decided this at the console");
    await user.click(status.submit());

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ url: "/tasks/status?id=STUDIO-T-0003", form: { to: "COMPLETED", testsWaivedReason: "Lab device offline" } });
  }),
);

test(
  "the page of a verification shows its parts, the records of the same target and its details, and the retraction can be opened from it",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10400", async () => {
    for (const device of ["desktop", "tablet", "phone"] as const) {
      const { user } = await openPage("verification", { device });

      for (const name of ["Method", "Verifications of the same target"]) expect(region(name), name).toBeDefined();
      expect(within(region("Verifications of the same target")).getByRole("listitem").getAttribute("aria-current")).toBe("true");
      expect((await openPart(user, "Check items")).textContent).toContain("1 passed · 1 failed · 1 not applicable");
      for (const name of ["Rule checks", "Evidence"]) expect(await openPart(user, name), name).toBeDefined();
      const targets = [...(await openPart(user, "Targets")).querySelectorAll("a")].map((link) => link.getAttribute("href"));
      expect(targets).toContain("/issues/STUDIO-I-0021");
      expect((await openPanel(user, "Details")).textContent).toContain("Verification records are never changed. A new check adds a new record.");
      await closeDialog(user);
      await headAction(user, "Retract this record");
      expect(await dialog("Retract verification STUDIO-VER-0010")).toBeDefined();
    }
  }),
);

test("an empty list of verifications says how records come to be, and a narrowed one offers to reset the filters", veridgerCase("PG_LEDGER_MCP-TC-INT-10643", async () => {
  const list = await sample("verifications");
  const empty = { page: { ...(list.props.page as object), items: [] } };
  await openPage(withProps(list, { ...empty, narrowed: false }));
  expect(screen.getByText(/^No verification records yet\./)).toBeDefined();

  await openPage(withProps(list, { ...empty, narrowed: true, hasFilters: true }));
  expect(screen.getByRole("link", { name: "Reset filters" })).toBeDefined();
}));
