// SPDX-License-Identifier: AGPL-3.0-or-later
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import {
  allTabs,
  closeDialog,
  dialog,
  openPage,
  openPanel,
  openPart,
  openRow,
  openText,
  type PageData,
  sample,
  settled,
  takeAction,
  withProps,
} from "./page";

veridgerKind("INT");

/** A sample page whose record `name` has these properties changed. */
async function withRecord(page: string, name: string, changes: Record<string, unknown>): Promise<PageData> {
  const data = await sample(page);
  data.props[name] = { ...(data.props[name] as object), ...changes };
  return data;
}

const main = () => screen.getByRole("main");
/** The tabs of the page; the texts of a record have tabs of their own inside its first tab. */
const tabs = () => within(within(main()).getAllByRole("tablist")[0]!).getAllByRole("tab").map((tab) => tab.firstChild!.textContent);
const part = (name: string) => within(main()).getByRole("region", { name });
const hrefs = (inside: HTMLElement) => within(inside).queryAllByRole("link").map((link) => link.getAttribute("href"));

/** Opens a dialog with the keyboard, then closes it with Escape and with its button: the focus goes in and comes back. */
async function takesAndGivesBackTheFocus(user: Awaited<ReturnType<typeof openPage>>["user"], button: string) {
  const opener = screen.getByRole("button", { name: new RegExp(`^${button}`) });
  for (const close of ["Escape", "button"]) {
    opener.focus();
    await user.keyboard("{Enter}");
    const box = await screen.findByRole("dialog");
    await waitFor(() => expect(box.contains(document.activeElement)).toBe(true));
    // the page behind is out of reach
    expect(screen.queryByRole("main")).toBeNull();
    if (close === "Escape") await user.keyboard("{Escape}");
    else await user.click(within(box).getByRole("button", { name: "Close" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(opener));
  }
}

test(
  "a task page shows its verification, tests, details and milestones, and its dialogs take the focus and give it back",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10403", async () => {
    const { user } = await openPage("task");

    expect(tabs()).toEqual(["Content", "Links", "Changes"]);
    for (const name of ["Purpose", "Success criterion"]) expect(await openText(user, name)).toBeDefined();
    const details = await openPanel(user, "Details");
    expect(details.textContent).toContain("STUDIO-T-0003");
    expect(within(details).getByRole("link", { name: "2.0.1" }).getAttribute("href")).toBe(
      "/milestones/workspace?project=STUDIO&milestoneId=studio-ms-4&kind=task",
    );
    await closeDialog(user);

    for (const name of ["Verification", "Tests", "Details"]) await takesAndGivesBackTheFocus(user, name);
    await takesAndGivesBackTheFocus(user, "Change state");
    await takesAndGivesBackTheFocus(user, "Milestones");
  }),
);

test(
  "an issue page shows its verification, tests, details and milestones, and its dialogs take the focus and give it back",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10409", async () => {
    const { user } = await openPage("issue");

    expect(within(await openPanel(user, "Details")).getByRole("link", { name: "2.1.0" })).toBeDefined();
    await closeDialog(user);

    for (const name of ["Verification", "Tests", "Details"]) await takesAndGivesBackTheFocus(user, name);

    await takesAndGivesBackTheFocus(user, "Change state");
    await takesAndGivesBackTheFocus(user, "Milestones");
  }),
);

test(
  "linking a milestone from its dialog sends the name, and the page shows the link without being loaded anew",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10404", async () => {
    const page = await sample("task");
    const { sent, answer, user } = await openPage(page);
    const linked = page.props.linkedMilestones as { name: string }[];
    const available = page.props.availableMilestones as { name: string }[];
    answer(() => ({
      page: { ...page, props: { ...page.props, linkedMilestones: [...linked, available[0]], availableMilestones: available.slice(1) } },
    }));

    await user.click(screen.getByRole("button", { name: /^Milestones/ }));
    const box = await dialog("Milestones");
    await user.selectOptions(within(box).getByRole("combobox", { name: "Link milestone" }), "2.0.0");

    await waitFor(() => expect(within(box).getByRole("link", { name: "2.0.0" })).toBeDefined());
    expect(sent).toHaveLength(1);
    expect(sent[0]).toMatchObject({ method: "POST", form: { id: "STUDIO-T-0003", name: "2.0.0" } });
    expect(sent[0]!.url).toContain("/tasks/milestones");
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    // the details name the milestones themselves: two are few enough to stand there whole, so no popup is opened over this one
    const details = await openPanel(user, "Details");
    for (const one of linked.slice(0, 2)) expect(within(details).getByRole("link", { name: one.name })).toBeDefined();
  }),
);

test(
  "unlinking a milestone sends its name as one to remove, and a refused link says why in the dialog",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10563", async () => {
    const page = await sample("task");
    const { sent, answer, user } = await openPage(page);
    answer(() => ({
      status: 409,
      page: { ...page, props: { ...page.props, milestoneFormFailed: true, formErrorDetail: "The milestone is closed." } },
    }));

    await user.click(screen.getByRole("button", { name: /^Milestones/ }));
    const box = await dialog("Milestones");
    await user.click(within(box).getByRole("button", { name: "Unlink 2.0.1" }));

    expect((await within(box).findByRole("alert")).textContent).toContain("The milestone is closed.");
    expect(sent[0]).toMatchObject({ method: "POST", form: { id: "STUDIO-T-0003", name: "2.0.1", remove: "true" } });
  }),
);

test(
  "a completion that the test gate refuses keeps the dialog open with why, and the unmet cases are on the page",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10405", async () => {
    const page = await sample("task");
    const { sent, answer, user } = await openPage(page);
    const unmet = (page.props.testsCard as { unmetCases: { caseId: string }[] }).unmetCases;
    answer(() => ({
      status: 409,
      page: {
        ...page,
        props: { ...page.props, statusFormFailed: true, formErrorCode: "TESTS_INCOMPLETE", formErrorDetail: "tests are unmet" },
      },
    }));

    await user.click(screen.getByRole("button", { name: "Change state" }));
    const box = await dialog("Change the state");
    await user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), "COMPLETED");
    await user.type(within(box).getByRole("textbox", { name: "Reason" }), "the owner decided this at the console");
    await user.click(within(box).getByRole("button", { name: "Change state" }));

    const alert = await within(box).findByRole("alert");
    expect(alert.textContent).toContain("This item cannot be completed without a test scope whose cases are all met");
    expect(within(box).getByText(/3 of 3 scoped test cases are unmet/)).toBeDefined();
    expect(sent[0]).toMatchObject({ method: "POST", form: { to: "COMPLETED", version: "3", operationKey: page.props.statusOperationKey } });
    expect(sent[0]!.url).toContain("/tasks/status?id=STUDIO-T-0003");
    await settled();
    await user.type(within(box).getByRole("textbox", { name: /Test waiver reason/ }), "no bench today");
    expect(within(box).getByRole("button", { name: "Complete with waived tests" })).toBeDefined();

    await user.keyboard("{Escape}");
    await user.click(await screen.findByRole("button", { name: "Discard and close" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    const tests = await openPanel(user, "Tests");
    for (const one of unmet) expect(hrefs(tests)).toContain(`/tests/${one.caseId}`);
  }),
);

test(
  "a refused field of a state change gets the focus, is marked invalid and keeps what was typed",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10564", async () => {
    const page = await sample("task");
    const { answer, user } = await openPage(page);
    const fieldErrors = { reason: "Give a longer reason." };
    answer(() => ({
      status: 400,
      page: { ...page, props: { ...page.props, errors: fieldErrors, fieldErrors, formErrorDetail: "Check the marked fields." } },
    }));

    await user.click(screen.getByRole("button", { name: "Change state" }));
    const box = await dialog("Change the state");
    await user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), "ACTIVE");
    const reason = within(box).getByRole("textbox", { name: "Reason" }) as HTMLTextAreaElement;
    await user.type(reason, "short");
    await user.click(within(box).getByRole("button", { name: "Change state" }));

    await waitFor(() => expect(document.activeElement).toBe(reason));
    expect(reason.getAttribute("aria-invalid")).toBe("true");
    expect(reason.value).toBe("short");
    expect(within(box).getByText("Give a longer reason.")).toBeDefined();
  }),
);

test(
  "a saved state change closes its dialog",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10565", async () => {
    const { user } = await openPage("spec");

    await user.click(screen.getByRole("button", { name: "Change state" }));
    const box = await dialog("Change the state");
    await user.selectOptions(within(box).getByRole("combobox", { name: "New state" }), "DRAFT");
    await user.type(within(box).getByRole("textbox", { name: "Reason" }), "the owner decided this at the console");
    await user.click(within(box).getByRole("button", { name: "Change state" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  }),
);

test(
  "the symptom, the root cause, the observed cases, the deliverables, the links and the recent changes of an issue are all on its page",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10413", async () => {
    const page = await withRecord("issue", "issue", {
      cases: [
        {
          observation: "seen once",
          by: "codex:audit",
          at: "2026-11-16T00:00:00Z",
          observedAt: "2026-11-16T00:00:00Z",
          evidence: "https://evidence.example/1",
          attachmentId: null,
        },
      ],
    });
    const { user } = await openPage(page);

    expect(tabs()).toEqual(["Content", "Observed cases", "Deliverables", "Links", "Changes"]);
    for (const name of ["Symptom", "Root cause"]) expect(await openText(user, name)).toBeDefined();
    await openPart(user, "Observed cases");
    expect(hrefs(await openRow(user, "seen once"))).toContain("https://evidence.example/1");
    await closeDialog(user);
    await openPart(user, "Deliverables");
    expect(hrefs(await openRow(user, /^저장 경로를/))).toContain("/deliverables/15");
    await closeDialog(user);
    // each kind of link has a tab of its own inside the part
    const links = await openPart(user, "Links");
    const kinds = within(links).getAllByRole("tab");
    expect(kinds.map((tab) => tab.textContent)[0]).toMatch(/^Tasks/);
    expect(kinds).toHaveLength(2);
    expect(hrefs(links)).toEqual(["/tasks/detail?id=STUDIO-T-0003"]);
    await user.click(kinds[1]!);
    await waitFor(() => expect(hrefs(links)).toEqual(["/issues/STUDIO-I-0011"]));
    expect(hrefs(await openPart(user, "Changes"))).toContain("/history?project=STUDIO&entity=issue&entityId=STUDIO-I-0002");
  }),
);

test(
  "Markdown strikes through only between two tildes, so Korean ranges stay whole",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10566", async () => {
    await openPage(await withRecord("issue", "issue", { symptom: "WS-1~WS-6 범위 작업 및 잔여 8건(ITEM13~15)과 ~~취소선~~ 확인." }));

    const symptom = part("Symptom");
    expect([...symptom.querySelectorAll("del")].map((struck) => struck.textContent)).toEqual(["취소선"]);
    expect(symptom.textContent).toContain("WS-1~WS-6");
    expect(symptom.textContent).toContain("ITEM13~15");
  }),
);

test(
  "markup that was written into a title or a text is shown as text and makes no element",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10567", async () => {
    const hostile = '<script>alert("x")</script>';
    await openPage(await withRecord("issue", "issue", { title: hostile, symptom: hostile }));

    expect(within(main()).getByRole("heading", { level: 1 }).textContent).toBe(hostile);
    expect(part("Symptom").textContent).toContain(hostile);
    expect(main().querySelector("script")).toBeNull();
  }),
);

test(
  "a specification shows its texts, origin, test cases with their results and links",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10568", async () => {
    const page = await sample("spec");
    const { user } = await openPage(page);

    for (const name of ["Summary", "Success criterion"]) expect(await openText(user, name)).toBeDefined();
    const spec = page.props.spec as { testCases: { caseId: string }[]; tasks: string[] };
    const cases = await openPart(user, "Test cases");
    for (const one of spec.testCases) expect(cases.textContent).toContain(one.caseId);
    const links = await openPart(user, "Links");
    for (const task of spec.tasks) expect(hrefs(links)).toContain(`/tasks/detail?id=${task}`);
  }),
);

const CARD = {
  enabled: true,
  supported: true,
  gateEnabled: true,
  hasScope: true,
  projectId: "STUDIO",
  milestoneId: "studio-ms-4",
  milestoneName: "2.0.1",
  members: 3,
  met: 1,
  unmet: 1,
  blocks: true,
  owes: true,
  milestoneLeft: true,
  links: [{ linkNo: 1, mode: "INCLUDE", kind: "CASE", pattern: "STUDIO-TC-UI-0001", itemText: "keeps the original", recheck: true }],
  outside: ["STUDIO-TC-UI-0002"],
  retired: ["STUDIO-TC-UI-0003"],
  metCases: [{ caseId: "STUDIO-TC-UI-0004", title: "STUDIO-TC-UI-0004", standing: "MET" }],
  unmetCases: [{ caseId: "STUDIO-TC-UI-0005", title: "unmet one", standing: "FAIL" }],
  linkStandings: {},
  completionWaivers: [{ reason: "no bench", waivedAt: "2026-11-01T00:00:00Z" }],
  dropped: [
    {
      caseId: "STUDIO-TC-UI-0006",
      title: "dropped one",
      droppedBy: "codex:audit",
      droppedAt: "2026-11-01T00:00:00Z",
      reason: "not needed",
    },
  ],
  asked: [
    {
      historyId: 7,
      caseId: "STUDIO-TC-UI-0007",
      title: "asked one",
      askedBy: "codex:audit",
      askedAt: "2026-11-01T00:00:00Z",
      reason: "check it again",
      met: false,
    },
  ],
  items: [{ no: 1, text: "keeps the original", caseIds: ["STUDIO-TC-UI-0001"], standing: "MET" }],
  droppedItems: ["an item that left the text"],
};

test(
  "the tests of a task show every case of the card, and a request of a reviewer is taken back with a reason",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10569", async () => {
    const page = await sample("task");
    const { sent, user } = await openPage(page, { props: { testsCard: CARD } });

    const tests = await openPanel(user, "Tests");
    // what is missing, the items and the other cases each have a tab
    const all = await allTabs(user, tests);
    for (const number of [2, 3, 4, 5, 6, 7]) expect(all.hrefs).toContain(`/tests/STUDIO-TC-UI-000${number}`);
    expect(all.text).toContain("an item that left the text");
    expect(all.text).toContain("no bench");
    await user.click(within(tests).getByRole("tab", { name: /^Items/ }));
    await user.click(within(tests).getByRole("button", { name: "keeps the original" }));
    expect(hrefs(tests)).toContain("/tests/STUDIO-TC-UI-0001");
    await user.click(within(tests).getByRole("button", { name: "All tests of the work" }));
    await user.click(within(tests).getByRole("tab", { name: /^Missing/ }));
    await takeAction(user, tests, "Take back the request for STUDIO-TC-UI-0007");
    const box = tests;
    await user.type(within(box).getByRole("textbox"), "the request was a mistake");
    await user.click(
      within(box)
        .getAllByRole("button")
        .find((button) => button.getAttribute("type") === "submit")!,
    );

    // the card is there again
    await waitFor(() => expect(within(box).queryByRole("textbox")).toBeNull());
    expect(sent[0]).toMatchObject({
      method: "POST",
      form: { historyId: "7", caseId: "STUDIO-TC-UI-0007", reason: "the request was a mistake" },
    });
    expect(sent[0]!.url).toContain("/tasks/cases/withdraw?id=STUDIO-T-0003");
  }),
);

test(
  "the verifications of a record show the latest ones, a stale pass and a waiver",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10570", async () => {
    const summary = {
      id: "STUDIO-VER-0001",
      result: "PASS",
      retracted: false,
      recordedAt: "2026-11-01T00:00:00Z",
      performedBy: "codex:audit",
      passed: 2,
      items: 3,
    };
    const { user } = await openPage("task", {
      props: {
        verification: {
          required: true,
          enforced: true,
          status: "STALE_AFTER_RETURN",
          latest: summary,
          recent: [summary, { ...summary, id: "STUDIO-VER-0002", retracted: true }],
          total: 2,
          waivers: [{ reason: "no bench today", waivedAt: "2026-11-02T00:00:00Z" }],
        },
      },
    });

    const verification = await openPanel(user, "Verification");
    expect(hrefs(verification)).toEqual(
      expect.arrayContaining(["/verifications/STUDIO-VER-0001", "/verifications/STUDIO-VER-0002", "/verifications?target=STUDIO-T-0003"]),
    );
    expect(verification.textContent).toContain("Retracted");
    expect(verification.textContent).toContain("no bench today");
  }),
);

test(
  "the page of a test run shows its shards and its properties beside the results",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10450", async () => {
    const run = await sample("test-run");
    let opened = await openPage(run);
    expect(main().textContent).toContain("STUDIO-TC-CLI-0001");
    let details = await openPanel(opened.user, "Details");
    expect(details.textContent).toContain("ci-52013");
    // one shard of one says nothing
    expect(within(details).queryByRole("list", { name: "Shards" })).toBeNull();

    const shards = [
      { shardNo: 1, rowCount: 30 },
      { shardNo: 2, rowCount: 32 },
    ];
    opened = await openPage(withProps(run, { shards, run: { ...(run.props.run as object), expectedShards: 2 } }));
    details = await openPanel(opened.user, "Details");
    expect(within(within(details).getByRole("list", { name: "Shards" })).getByText(/Shard 2/)).toBeDefined();
    expect(details.textContent).toContain("2 / 2");
  }),
);

test.each(["tablet", "phone"] as const)(
  "on a %s an issue page still offers the change of the state and the milestones",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10571", async (device) => {
    const { user } = await openPage("issue", { device });

    await user.click(screen.getByRole("button", { name: "Change state" }));
    expect(await dialog("Change the state")).toBeDefined();
    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await user.click(screen.getByRole("button", { name: /^Milestones/ }));
    expect(await dialog("Milestones")).toBeDefined();
  }),
);

test(
  "the tests of a task move their scope to another active milestone of the task",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10744", async () => {
    const page = await sample("task");
    const milestone = (id: string, name: string, status: string) => ({ id, name, description: null, status });
    const linkedMilestones = [
      milestone("studio-ms-4", "2.0.1", "ACTIVE"),
      milestone("studio-ms-5", "2.1.0", "ACTIVE"),
      milestone("studio-ms-3", "2.0.0", "CLOSED"),
    ];
    const { sent, user } = await openPage(page, { props: { linkedMilestones, moveOperationKey: "move-key" } });

    const tests = await openPanel(user, "Tests");
    await user.click(within(tests).getByText("Move to another milestone"));
    const target = within(tests).getByRole("combobox", { name: "Milestone to move to" });
    // neither the milestone that the scope reads nor a closed one is offered
    expect(
      within(target)
        .getAllByRole("option")
        .map((option) => option.textContent),
    ).toEqual(["2.1.0"]);
    await user.type(within(tests).getByRole("textbox", { name: /^Reason/ }), "the work moved");
    const move = within(tests).getByRole("button", { name: "Move" });
    expect(move.closest("details"), "the button folds away with its fields").not.toBeNull();
    await user.click(move);

    expect(sent[0]).toMatchObject({
      method: "POST",
      form: { milestoneId: "studio-ms-5", reason: "the work moved", projectId: "STUDIO", operationKey: "move-key" },
    });
    expect(sent[0]!.url).toContain("/tasks/scope/move?id=STUDIO-T-0003");
  }),
);

test(
  "after a move of the test scope the form starts anew with a milestone that it offers",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10745", async () => {
    const page = await sample("task");
    const milestone = (id: string, name: string) => ({ id, name, description: null, status: "ACTIVE" });
    const linkedMilestones = [milestone("studio-ms-4", "2.0.1"), milestone("studio-ms-5", "2.1.0")];
    const { sent, user, answer, answered } = await openPage(page, { props: { linkedMilestones, moveOperationKey: "move-key" } });
    const card = page.props.testsCard as Record<string, unknown>;
    // the server answers with the page whose scope reads the milestone that was moved to
    answer(() => ({
      page: withProps(page, { linkedMilestones, moveOperationKey: "next-key", testsCard: { ...card, milestoneId: "studio-ms-5" } }),
    }));

    const tests = await openPanel(user, "Tests");
    await user.click(within(tests).getByText("Move to another milestone"));
    await user.type(within(tests).getByRole("textbox", { name: /^Reason/ }), "the work moved");
    await user.click(within(tests).getByRole("button", { name: "Move" }));
    await answered();

    await user.click(within(tests).getByText("Move to another milestone"));
    expect(within(tests).getByRole("textbox", { name: /^Reason/ })).toHaveProperty("value", "");
    await user.click(within(tests).getByRole("button", { name: "Move" }));

    expect(sent[1]).toMatchObject({ form: { milestoneId: "studio-ms-4", reason: "", operationKey: "next-key" } });
  }),
);
