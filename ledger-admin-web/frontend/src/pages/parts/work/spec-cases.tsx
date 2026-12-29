// SPDX-License-Identifier: AGPL-3.0-or-later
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
  const { Records } = useKit();
  const names = useNames();
  const { linkedMilestones = [] } = useProps<Partial<ItemPage>>();
  const own = linkedMilestones.map((milestone) => milestone.id);
  const state = (one: SpecCase) => <Status state={one.state} tone={one.state === "ACTIVE" ? "good" : undefined}>{label("testCaseState", one.state)}</Status>;
  const test = (one: SpecCase) => t(one.withoutTest ? "spec.testCases.test.none" : "spec.testCases.test.linked");
  // one line: the result in the milestone of the specification, the newest of its own first, and how many more there are
  const standings = (one: SpecCase) => {
    const shown = own.map((id) => one.standings.find((result) => result.milestoneId === id)).find(Boolean) ?? one.standings.at(-1);
    if (!shown) return <None />;
    const all = one.standings.map((result) => `${result.milestone} ${label("testStanding", result.standing)}`).join(", ");
    // spans only: a phone puts this inside the line of facts of a row
    return (
      <span title={all} className="inline-flex items-center gap-2 whitespace-nowrap">
        <span>{shown.milestone}</span>
        <Status state={shown.standing}>{label("testStanding", shown.standing)}</Status>
        {one.standings.length > 1 && <span className="text-muted">{t("tests.cases.milestonesMore", one.standings.length - 1)}</span>}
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
        { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.caseId}</Code> },
        { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
        { key: "kind", header: t("tests.cases.kind"), desktopOnly: true, cell: (one) => names.code("TEST_CASE_KIND", one.kind) },
        { key: "state", header: t("common.state"), cell: state },
        { key: "test", header: t("spec.testCases.test"), desktopOnly: true, cell: test },
        { key: "standings", header: t("spec.testCases.standings"), cell: standings },
      ]}
      item={(one) => ({
        title: one.title,
        subtitle: one.caseId,
        status: state(one),
        facts: [names.code("TEST_CASE_KIND", one.kind), `${t("spec.testCases.test")}: ${test(one)}`, standings(one)],
      })}
      empty={<p className="text-muted">{t("spec.testCases.none")}</p>}
    />
  );
}
