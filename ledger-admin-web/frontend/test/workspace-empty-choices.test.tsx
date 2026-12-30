// SPDX-License-Identifier: AGPL-3.0-or-later
// The tab of the runs of a milestone without rows: what an address chose with nothing in it narrows nothing.
import { screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { openPage, sample } from "./page";

veridgerKind("INT");

test("runs without a choice are told as no runs, not as no match", veridgerCase("PG_LEDGER_MCP-TC-INT-10664", async () => {
  const page = await sample("ms-runs");
  await openPage(page, { props: { runs: [], total: 0, shown: { ...(page.props.shown as object), runState: [], runSource: [] } } });

  expect(screen.getByText(t("milestones.none.runs"))).toBeTruthy();
  expect(screen.queryByText(t("milestones.none.match"))).toBeNull();
}));
