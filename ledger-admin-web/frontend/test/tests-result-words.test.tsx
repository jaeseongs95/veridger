// SPDX-License-Identifier: AGPL-3.0-or-later
// A test result, a standing of a case and the state of a record are told in the words of the reader.
import { screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage, type PageData, sample } from "./page";

veridgerKind("UNIT");

const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });
const TOKENS = /\b(PASS|FAIL|ERROR|SKIP|MET|NOT_RUN|NO_CASE|CONFIRMED_UNSPLIT|FAILED_IMPORT|PUBLISHED|RESOLVED|COMPLETED|CANCELLED)\b/;
/** The color of the dot that stands before a result. */
const dot = (text: string) => screen.getAllByText(text).find((one) => one.closest("tr"))!.closest("tr")!.querySelector('[aria-hidden="true"].rounded-full')!.className;

test(
  "no screen shows the token of an outcome, a standing or a record state, or draws every outcome but a pass as a failure",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8401", async () => {
    const run = await sample("test-run");
    const results = ["PASS", "FAIL", "SKIP", "ERROR"].map((outcome, index) => ({
      caseId: `CASE-${index}`, kindCode: "UNIT", title: `case ${index}`, shardNo: 1, outcome, flaky: false, attempts: 1, durationMs: 1, message: null, partCount: 1, parts: [],
    }));
    await openPage(withProps(run, { resultsPage: { ...(run.props.resultsPage as object), items: results } }), { app: { locale: "ko" } });
    const list = screen.getByRole("table", { name: "실행 결과" });
    for (const word of ["통과", "실패", "건너뜀", "오류"]) expect(list.textContent).toContain(word);
    expect(document.getElementById("app")!.textContent).not.toMatch(TOKENS);
    expect(dot("건너뜀")).not.toBe(dot("실패"));
    expect(dot("건너뜀")).not.toBe(dot("통과"));

    for (const name of ["test-case", "task", "coverage", "verification", "ms-runs"]) {
      await openPage(name, { app: { locale: "ko" } });
      expect(document.getElementById("app")!.textContent, name).not.toMatch(TOKENS);
    }
  }),
);
