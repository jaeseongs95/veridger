// SPDX-License-Identifier: AGPL-3.0-or-later
import { Flag } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import type { ItemPage } from "@/records/item/types";
import { Status } from "@/ui/status";
import { Code, None } from "@/ui/text";

export interface SpecCase {
  linkNo: number;
  caseId: string;
  kind: string;
  title: string;
  state: string;
  withoutTest: boolean;
  standings: { milestoneId: string; milestone: string; standing: string }[];
}

/** The test cases that check a specification, with their result in each milestone. */
export function SpecCases({ cases }: { cases: SpecCase[] }) {
  const { Records, device } = useKit();
  // an upright tablet has no room for the columns of the kind and the test, so both stand under the number
  const stacked = device === "tablet";
  const names = useNames();
  const { linkedMilestones = [] } = useProps<Partial<ItemPage>>();
  const own = linkedMilestones.map((milestone) => milestone.id);
  const state = (one: SpecCase) => <Status state={one.state} tone={one.state === "ACTIVE" ? "good" : undefined}>{label("testCaseState", one.state)}</Status>;
  const test = (one: SpecCase) => t(one.withoutTest ? "spec.testCases.test.none" : "spec.testCases.test.linked");
  // one line: the result in the milestone of the specification, the newest of its own first, and how many more there are
  const standings = (one: SpecCase, marked?: boolean) => {
    const shown = own.map((id) => one.standings.find((result) => result.milestoneId === id)).find(Boolean) ?? one.standings.at(-1);
    if (!shown) return <None />;
    const all = one.standings.map((result) => `${result.milestone} ${label("testStanding", result.standing)}`).join(", ");
    // spans only: a phone puts this inside the line of facts of a row
    return (
      <span title={all} className="inline-flex items-center gap-2 whitespace-nowrap">
        <span>
          {/* without the header of a column, the sign says what the version is of */}
          {marked && (
            <>
              <Flag aria-hidden="true" className="mr-1 inline size-3.5 align-[-2px]" />
              <span className="sr-only">{t("milestones.column")} </span>
            </>
          )}
          {shown.milestone}
        </span>
        <Status state={shown.standing}>{label("testStanding", shown.standing)}</Status>
        {one.standings.length > 1 && <span className="text-muted">{t("spec.testCases.milestonesMore", one.standings.length - 1)}</span>}
      </span>
    );
  };
  return (
    <Records
      name="spec-cases"
      label={t("spec.testCases")}
      rows={cases}
      rowKey={(one) => one.linkNo}
      href={(one) => recordHref("test_case", one.caseId)}
      columns={[
        {
          key: "id",
          header: t("col.id"),
          cell: (one) => (
            <>
              <Code className="text-muted">{one.caseId}</Code>
              {stacked && (
                <span className="block text-xs text-muted">
                  {names.code("TEST_CASE_KIND", one.kind)} · {t("spec.testCases.test")}: {test(one)}
                </span>
              )}
            </>
          ),
        },
        { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
        { key: "kind", header: t("tests.cases.kind"), hidden: stacked, desktopOnly: true, cell: (one) => names.code("TEST_CASE_KIND", one.kind) },
        { key: "state", header: t("common.state"), cell: state },
        { key: "test", header: t("spec.testCases.test"), hidden: stacked, desktopOnly: true, cell: test },
        { key: "standings", header: t("spec.testCases.standings"), essential: true, cell: (one) => standings(one) },
      ]}
      item={(one) => ({
        title: one.title,
        subtitle: one.caseId,
        status: state(one),
        facts: [names.code("TEST_CASE_KIND", one.kind), `${t("spec.testCases.test")}: ${test(one)}`, standings(one, true)],
      })}
      empty={<p className="text-muted">{t("spec.testCases.none")}</p>}
    />
  );
}
