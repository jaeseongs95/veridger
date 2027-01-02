// SPDX-License-Identifier: AGPL-3.0-or-later
// The progress of a milestone: the same numbers and words on the list, the workspace and the overview.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { openPage, sample } from "./page";

veridgerKind("UNIT");

const COUNTS = {
  totalIssues: 100, totalSpecs: 3, totalTasks: 6, openIssues: 90, openSpecs: 1, openTasks: 3, closedUnverified: 3,
  items: 109, verifiedItems: 12, reportedItems: 88, unworkedItems: 6,
  testsTotal: 7400, testsPassed: 7392, uncheckedRecords: 0,
};
/** What only the page of one milestone gets. */
const ITEM_TESTS = { total: 320, passed: 318 };

/** The three screens that show a milestone, each with the counts of its one milestone. */
async function screens(changed: Record<string, unknown>, itemTests: typeof ITEM_TESTS) {
  const list = await sample("milestones");
  const workspace = await sample("ms-issues");
  const overview = await sample("overview");
  const counts = { ...COUNTS, ...changed };
  const [row] = list.props.milestones as object[];
  const [card] = overview.props.milestoneReadiness as object[];
  return [
    { page: list, props: { milestones: [{ ...row, ...counts }] } },
    { page: workspace, props: { milestone: { ...(workspace.props.milestone as object), ...counts }, itemTests } },
    { page: overview, props: { milestoneReadiness: [{ ...card, ...counts }], hiddenMilestoneCount: 0 } },
  ];
}

/** The progress of the one milestone of the open screen: its bar and the text with it. */
function progress() {
  const bar = screen.getByRole("img", { name: /^Items: / });
  return {
    name: bar.getAttribute("aria-label"),
    drawn: [bar.getAttribute("viewBox"), ...[...bar.children].map((part) => `${part.getAttribute("x") ?? 0}+${part.getAttribute("width")}`)],
    text: bar.parentElement!.textContent,
  };
}

test(
  "the list, the workspace and the overview show a milestone with the same numbers and words, and its tests leave the bar alone",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8850", async () => {
    const shown: (string | null)[][] = [];
    for (const tested of [true, false]) {
      const changed = tested ? {} : { testsTotal: 0, testsPassed: 0 };
      const [list, workspace, overview] = await screens(changed, tested ? ITEM_TESTS : { total: 0, passed: 0 });
      for (const { page, props } of [list!, workspace!, overview!]) {
        await openPage(page, { props });
        const { name, drawn, text } = progress();
        expect(name).toBe("Items: 12 verified, 88 waiting for verification, 6 not finished");
        shown.push(drawn);
        if (page === list!.page) {
          // the list says the same in columns: what is left, the verified of the counted items and the passed of all tests
          expect(text).toBe("12/106");
          expect(screen.getByText("Not finished 6 · Waiting for verification 88")).toBeTruthy();
          if (tested) {
            expect(screen.getByText("7,392/7,400")).toBeTruthy();
            expect(screen.getByText("All tests: 7,392 of 7,400 passed")).toBeTruthy();
          } else expect(screen.queryByText(/All tests:/)).toBeNull();
        } else {
          expect(text).toContain("Verified 12·Waiting for verification 88·Not finished 6");
          if (!tested) expect(text).not.toContain("tests");
          else expect(text).toContain("All tests: 7,392 of 7,400 passed");
        }
        // only the page of the milestone tells the tests of its items
        if (tested && page === workspace!.page) expect(text).toContain("Item tests: 318 of 320 passed·All tests:");
        else expect(text).not.toContain("Item tests");
      }
    }
    // the excluded items are no part of the whole, and no number of tests moves the bar
    for (const drawn of shown) expect(drawn).toEqual(["0 0 106 1", "0+12", "12+88"]);
  }),
);

test.each(["desktop", "tablet", "phone"] as const)("the %s list says in one line what is left of a milestone, and never that it is blocked", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8926", async (device) => {
  const list = await sample("milestones");
  const [row] = list.props.milestones as object[];
  const none = {
    status: "ACTIVE", readinessState: "BLOCKED", items: 0, closedUnverified: 0, verifiedItems: 0, reportedItems: 0, unworkedItems: 0,
    uncheckedRecords: 0, testsTotal: 0, testsPassed: 0, testsUnmet: 0,
  };
  const rows = [
    { name: "records", ...none, items: 2, verifiedItems: 2, uncheckedRecords: 4, testsTotal: 5, testsPassed: 3, testsUnmet: 2 },
    { name: "tests", ...none, items: 2, verifiedItems: 2, testsTotal: 5, testsPassed: 3, testsUnmet: 2 },
    { name: "ready", ...none, readinessState: "READY_TO_CLOSE", items: 3, verifiedItems: 2, closedUnverified: 1 },
    { name: "empty", ...none, readinessState: "EMPTY" },
    { name: "archived", ...none, status: "ARCHIVED", readinessState: "EMPTY" },
  ].map((one) => ({ ...row, ...one, id: one.name }));
  await openPage(list, { device, props: { milestones: rows } });
  const inRow = (name: string) => within(screen.getByRole("checkbox", { name: `Select milestone ${name}` }).closest<HTMLElement>("tr, li")!);

  expect(inRow("records").getByText("Unchecked records 4")).toBeTruthy();
  expect(inRow("tests").getByText("Tests not passed 2")).toBeTruthy();
  expect(inRow("ready").getByText("Ready to close")).toBeTruthy();
  expect(inRow("ready").getByText("Not an issue, merged or cancelled 1").classList).toContain("text-warn");
  expect(inRow("ready").getByRole("img").parentElement!.textContent).toBe("2/2");
  expect(inRow("empty").getByText("Empty")).toBeTruthy();
  expect(inRow("empty").queryByRole("img")).toBeNull();
  expect(inRow("archived").queryByText("Empty")).toBeNull();
  expect(screen.queryByText("Blocked")).toBeNull();
}));

test.each(["desktop", "tablet", "phone"] as const)("the %s list says that a milestone is ready to close only while it is active", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWE05", async (device) => {
  const list = await sample("milestones");
  const [row] = list.props.milestones as object[];
  const rows = ["ACTIVE", "CLOSED"].map((status) => ({
    ...row, status, id: status, name: status, readinessState: "READY_TO_CLOSE", unworkedItems: 0, reportedItems: 0, uncheckedRecords: 0, testsUnmet: 0,
  }));
  await openPage(list, { device, props: { milestones: rows } });
  const inRow = (name: string) => within(screen.getByRole("checkbox", { name: `Select milestone ${name}` }).closest<HTMLElement>("tr, li")!);

  expect(inRow("ACTIVE").getByText("Ready to close")).toBeTruthy();
  expect(inRow("CLOSED").queryByText("Ready to close")).toBeNull();
}));

test("a test that passed only in a later closed version counts as met but not as passed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWE06", async () => {
  const list = await sample("milestones");
  const [row] = list.props.milestones as object[];
  const met = {
    ...row, status: "ACTIVE", readinessState: "READY_TO_CLOSE", items: 0, closedUnverified: 0, verifiedItems: 0, reportedItems: 0,
    unworkedItems: 0, uncheckedRecords: 0, testsTotal: 5, testsPassed: 3, testsUnmet: 0,
  };
  await openPage(list, { props: { milestones: [met] } });

  expect(screen.queryByText(/Tests not passed/)).toBeNull();
  expect(screen.getByText("Ready to close")).toBeTruthy();
  // the count of the tests keeps saying what passed here
  expect(screen.getByText("3/5")).toBeTruthy();
}));
