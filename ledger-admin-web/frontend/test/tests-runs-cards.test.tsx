// SPDX-License-Identifier: AGPL-3.0-or-later
// What the runs and the work pages show of the test cases: one run, the tests card of a record and the cases of a milestone.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { allTabs, dialog, headAction, openPage, openPanel, openPart, openRow, sample, takeAction, withProps } from "./page";

veridgerKind("UNIT");

const part = (variant: string, outcome: string, message: string | null) => ({ variant, name: "[1] amount=0", outcome, flaky: false, message });
const result = (caseId: string, outcome: string, changes: Record<string, unknown> = {}) => ({
  caseId, kindCode: "UNIT", title: `title of ${caseId}`, shardNo: 1, outcome, flaky: false, attempts: 1, durationMs: 1, message: null, partCount: 1, parts: [], ...changes,
});

test("the page of a run shows the failures first, the message as written and the results of each environment", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8561", async () => {
  const page = await sample("test-run");
  const items = [result("CASE-1", "PASS"), result("CASE-2", "FAIL", { message: "expected <b>ok</b>", partCount: 3, parts: [part("linux", "FAIL", "expected <1>"), part("windows", "PASS", null)] })];
  for (const device of ["desktop", "tablet", "phone"] as const) {
    const { user } = await openPage(withProps(page, { resultsPage: { ...(page.props.resultsPage as object), items } }), { device });

    const rows = screen.getAllByRole("button", { name: /title of CASE-/ }).map((row) => row.textContent!.match(/title of CASE-\d/)![0]);
    expect(rows).toEqual(["title of CASE-2", "title of CASE-1"]);
    const box = await openRow(user, /title of CASE-2/);
    expect(within(box).getByText("expected <b>ok</b>")).toBeDefined();
    for (const text of ["Results by environment and value (3)", "linux", "windows", "[1] amount=0", "expected <1>", "Shows 2 of 3 results, failures first."]) expect(box.textContent, text).toContain(text);
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect((await openRow(user, /title of CASE-1/)).textContent).not.toContain("Results by environment");
  }
}));

test("a run whose import failed says at which line, and an empty narrowed run offers to reset the filters", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8562", async () => {
  const page = await sample("test-run");
  const run = { ...(page.props.run as object), state: "FAILED_IMPORT", ingestError: { errorLine: 17, errorText: "Malformed XML <tag>" } };
  await openPage(withProps(page, { run, resultsPage: { ...(page.props.resultsPage as object), items: [] }, hasFilters: true }));

  const alert = screen.getByRole("alert");
  expect(alert.textContent).toContain("Import failed");
  expect(alert.textContent).toContain("Line 17: Malformed XML <tag>");
  expect(screen.getByRole("link", { name: "Reset filters" })).toBeDefined();
}));

async function taskPage(card: Record<string, unknown>, choices: Record<string, unknown> = {}) {
  const page = await sample("task");
  return withProps(page, {
    testsCard: { ...(page.props.testsCard as object), ...card },
    statusChoices: { ...(page.props.statusChoices as object), ...choices },
  });
}

test("the tests card says where each item stands and lists the met, unmet, retired and dropped cases with who took them out and why", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8563", async () => {
  const { user } = await openPage(
    await taskPage({
      met: 1,
      unmet: 1,
      unmetCases: [{ caseId: "CASE-FAIL", title: "Ships to the address", standing: "FAIL" }],
      metCases: [{ caseId: "CASE-PASS", title: "Takes the payment", standing: "MET" }],
      retired: ["CASE-OLD"],
      items: [{ no: 1, text: "Pays", caseIds: ["CASE-PASS"], standing: "MET" }, { no: 2, text: "Audits", caseIds: [], standing: "NO_CASE" }],
      dropped: [{ caseId: "CASE-GONE", title: "The export keeps its columns", droppedBy: "codex:one", droppedAt: "2026-12-01T00:00:00Z", reason: "The export was removed" }],
      completionWaivers: [{ reason: "Lab device offline", waivedAt: "2026-12-02T00:00:00Z" }],
    }),
  );

  const card = await openPanel(user, "Tests");
  expect(card.textContent).toContain("1 met");
  expect(card.textContent).toContain("1 unmet");
  expect(within(card).getByRole("link", { name: "Ships to the address" }).getAttribute("href")).toBe("/tests/CASE-FAIL");
  // the items and the other cases are in tabs of their own
  const all = await allTabs(user, card);
  for (const id of ["CASE-PASS", "CASE-OLD", "CASE-GONE"]) expect(all.hrefs, id).toContain(`/tests/${id}`);
  expect(all.text).toContain("Pays");
  expect(all.text).toContain("Named cases that were retired");
  expect(all.text).toContain("Taken out before met");
  expect(all.text).toContain("Lab device offline");
  await user.click(within(card).getByRole("tab", { name: /^Other cases/ }));
  await user.click(within(card).getByRole("button", { name: /The export keeps its columns/ }));
  expect(card.textContent).toContain("The export was removed");
}));

test("a case that a reviewer asked back can be given up with a reason, and a refused one keeps the reason beside the field", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8564", async () => {
  const ask = { historyId: 41, caseId: "CASE-ASKED", title: "Asked case", met: false, reason: "It checks the export.", askedBy: "codex:two", askedAt: "2026-12-01T00:00:00Z" };
  const page = await taskPage({ asked: [ask] });
  const { user, sent, answer } = await openPage(page);

  const box = await openPanel(user, "Tests");
  await takeAction(user, box, "Take back the request for CASE-ASKED");
  const reason = () => within(box).getByRole("textbox", { name: "Reason (at least 10 characters)" }) as HTMLTextAreaElement;
  await user.type(reason(), "too short");
  answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "Refused.", fieldErrors: { reason: "Say more." } }) }));
  await user.click(within(box).getByRole("button", { name: "Take back the request" }));
  await waitFor(() => expect(reason().getAttribute("aria-invalid")).toBe("true"));
  expect(reason().value).toBe("too short");
  expect(sent[0]).toMatchObject({ url: expect.stringContaining("/tasks/cases/withdraw"), form: { historyId: "41", caseId: "CASE-ASKED", reason: "too short" } });
}));

test("with the test gate off the status dialog of a completion says so and asks for no waiver", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8565", async () => {
  const { user } = await openPage(await taskPage({ gateEnabled: false, blocks: false }, { testsBlocked: false, verificationGap: null }));

  await headAction(user, "Change state");
  const box = await dialog("Change the state");
  await user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), "COMPLETED");

  expect(box.textContent).toContain("The test gate is off for this project.");
  expect(within(box).queryByRole("textbox", { name: /Test waiver reason/ })).toBeNull();
}));

test("a task without a test scope says that none is attached", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8566", async () => {
  const { user } = await openPage(await taskPage({ hasScope: false, members: 0, unmetCases: [], metCases: [], links: [], items: [] }));

  expect((await openPanel(user, "Tests")).textContent).toContain("No test scope attached.");
}));

test("a specification lists the cases that check it, one without a test marked, with where each stands in a milestone", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8567", async () => {
  const page = await sample("spec");
  const spec = {
    ...(page.props.spec as object),
    testCases: [
      { linkNo: 1, caseId: "CASE-TESTED", title: "Stored once", withoutTest: false, standings: [{ milestone: "2.0.0", standing: "MET" }] },
      { linkNo: 2, caseId: "CASE-BARE", title: "Stored after a retry", withoutTest: true, standings: [{ milestone: "2.0.0", standing: "NOT_RUN" }] },
    ],
  };
  const { user } = await openPage(withProps(page, { spec }));

  const cases = await openPart(user, "Test cases");
  for (const text of ["CASE-TESTED", "Stored once", "CASE-BARE", "Stored after a retry", "Met", "Not run", "2.0.0"]) expect(cases.textContent, text).toContain(text);
}));

test("the page of a code change shows a skipped result in the words of a Korean reader", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8568", async () => {
  const page = await sample("deliverable");
  const detail = { ...(page.props.deliverableDetail as object), evidenceRuns: [{ runId: "STUDIO-TR-0001", runNo: 1, commit: null, publishedAt: null, results: [{ caseId: "CASE-SKIP", outcome: "SKIP" }] }] };
  const { user } = await openPage(withProps(page, { deliverableDetail: detail }), { app: { locale: "ko" } });

  const runs = await openPart(user, "이 커밋에서 낸 시험 실행");
  const row = within(runs).getByRole("link", { name: "CASE-SKIP" }).closest("li")!;
  expect(row.textContent).toContain("건너뜀");
  expect(row.textContent).not.toContain("SKIP ");
}));

test("a milestone lists the cases taken out before they were met, from which work and why", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8569", async () => {
  const page = await sample("ms-cases");
  const drop = { ownerKind: "task", ownerId: "STUDIO-T-0003", caseId: "CASE-GONE", title: "The export keeps its columns", droppedBy: "codex:one", droppedAt: "2026-12-01T00:00:00Z", reason: "The export was removed" };
  await openPage(withProps(page, { dropped: 1 }));
  expect(screen.getByRole("link", { name: "Show them" }).getAttribute("href")).toContain("view=dropped");

  await openPage(withProps(page, { view: "dropped", dropped: 1, droppedCases: [{ caseId: "CASE-GONE", title: drop.title, drops: [drop, { ...drop, ownerKind: "MILESTONE", ownerId: "studio-ms-3" }] }] }));
  const list = screen.getByRole("list", { name: "Taken out before met" });
  expect(within(list).getByRole("link", { name: "CASE-GONE" })).toBeDefined();
  expect(within(list).getByRole("link", { name: "STUDIO-T-0003" })).toBeDefined();
  expect(list.textContent).toContain("This milestone");
  expect(list.textContent).toContain("The export was removed");
}));

test("the status dialog of a completion says what the test gate still misses: an empty scope and the milestones that are not covered", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8570", async () => {
  const page = await taskPage({ blocks: true }, { testsBlocked: true, testsMembers: 0, verificationGap: null });
  const { user } = await openPage(withProps(page, { completionHolds: [{ held: "MILESTONE", names: "3.0.0" }] }));

  await headAction(user, "Change state");
  const box = await dialog("Change the state");
  await user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), "COMPLETED");

  expect(box.textContent).toContain("This item has no test scope, or its scope matches no active test cases linked to the milestone.");
  expect(box.textContent).toContain("The coverage gate finds this record not checked by its test cases in: 3.0.0.");
}));

test("the card fetches the unmet cases that the page does not hold when the person turns past them", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8937", async () => {
  const one = (no: number) => ({ caseId: `CASE-${100 + no}`, title: `Case number ${100 + no}`, standing: "NOT_RUN" });
  const page = await taskPage({ met: 0, unmet: 27, members: 27, unmetCases: Array.from({ length: 25 }, (_, no) => one(no)), metCases: [], asked: [] });
  const { user } = await openPage(page);
  const asked: string[] = [];
  vi.spyOn(globalThis, "fetch").mockImplementation(async (address) => {
    asked.push(String(address));
    return Response.json([one(25), one(26)]);
  });
  const card = await openPanel(user, "Tests");
  const next = () => within(card).getByRole("button", { name: "Next" });
  while (!next().hasAttribute("disabled")) await user.click(next());

  expect(await within(card).findByRole("link", { name: "Case number 126" })).toBeTruthy();
  expect(asked).toHaveLength(1);
  expect(asked[0]).toContain("/tasks/cases?");
  expect(asked[0]).toContain("from=25");
}));
