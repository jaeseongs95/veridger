// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { Section } from "@/ui/layout";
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
  const state = (one: SpecCase) => <Status state={one.state} tone={one.state === "ACTIVE" ? "good" : undefined}>{label("testCaseState", one.state)}</Status>;
  const test = (one: SpecCase) => t(one.withoutTest ? "spec.testCases.test.none" : "spec.testCases.test.linked");
  // spans only: a phone puts this inside the line of facts of a row
  const standings = (one: SpecCase) =>
    one.standings.length === 0 ? (
      <None />
    ) : (
      <span className="inline-flex flex-col py-1">
        {one.standings.map((result) => (
          <span key={result.milestoneId} className="flex items-center gap-2">
            <span>{result.milestone}</span>
            <Status state={result.standing}>{label("testStanding", result.standing)}</Status>
          </span>
        ))}
      </span>
    );
  return (
    <Section title={t("spec.testCases")} count={cases.length}>
      <Records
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
    </Section>
  );
}
