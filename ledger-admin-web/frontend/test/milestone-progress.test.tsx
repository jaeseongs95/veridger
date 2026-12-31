// SPDX-License-Identifier: AGPL-3.0-or-later
// The progress of a milestone: the same numbers and words on the list, the workspace and the overview.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen } from "@testing-library/react";
import { expect, test } from "vitest";
import { openPage, sample } from "./page";

veridgerKind("UNIT");

const COUNTS = {
  totalIssues: 100, totalSpecs: 3, totalTasks: 6, openIssues: 90, openSpecs: 1, openTasks: 3, closedUnverified: 3,
  items: 109, verifiedItems: 12, reportedItems: 88, unworkedItems: 6,
  itemTestsTotal: 320, itemTestsPassed: 318, testsTotal: 7400, testsPassed: 7392,
};

/** The three screens that show a milestone, each with the counts of its one milestone. */
async function screens(changed: Record<string, unknown>) {
  const list = await sample("milestones");
  const workspace = await sample("ms-issues");
  const overview = await sample("overview");
  const counts = { ...COUNTS, ...changed };
  const [row] = list.props.milestones as object[];
  const [card] = overview.props.milestoneReadiness as object[];
  return [
    { page: list, props: { milestones: [{ ...row, ...counts }] } },
    { page: workspace, props: { milestone: { ...(workspace.props.milestone as object), ...counts } } },
    { page: overview, props: { milestoneReadiness: [{ ...card, ...counts }], hiddenMilestoneCount: 0 } },
  ];
}

/** The progress of the one milestone of the open screen: its bar and the text under it. */
function progress() {
  const bar = screen.getByRole("img", { name: /^Items: / });
  return {
    name: bar.getAttribute("aria-label"),
    widths: [...bar.children].map((part) => (part as HTMLElement).style.width),
    text: bar.parentElement!.textContent,
  };
}

test(
  "the list, the workspace and the overview show a milestone with the same numbers and words, and its tests leave the bar alone",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWP01", async () => {
    const shown: string[][] = [];
    for (const changed of [{}, { itemTestsTotal: 0, itemTestsPassed: 0, testsTotal: 0, testsPassed: 0 }]) {
      for (const { page, props } of await screens(changed)) {
        await openPage(page, { props });
        const { name, widths, text } = progress();
        expect(name).toBe("Items: 12 verified, 88 waiting for verification, 6 with work left");
        expect(text).toContain("Verified 12·Waiting for verification 88·Work left 6");
        shown.push(widths);
        if ("testsTotal" in changed) expect(text).not.toContain("tests");
        else expect(text).toContain("Item tests: 318 of 320 passed·All tests: 7,392 of 7,400 passed");
      }
    }
    // the excluded items are no part of the whole, and no number of tests moves the bar
    const [first] = shown;
    expect(Number.parseFloat(first![0]!)).toBeCloseTo((12 * 100) / 106, 3);
    expect(Number.parseFloat(first![1]!)).toBeCloseTo((88 * 100) / 106, 3);
    for (const widths of shown) expect(widths).toEqual(first);
  }),
);
