// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Paging, Refusal } from "@/lib/types";
import { RecordLinks } from "@/records/item/links";
import { RecordLink, TextSection } from "@/records/item/sections";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Facts, Section } from "@/ui/layout";
import { LongText, Names, useFew } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, CopyText, TextLink, Time } from "@/ui/text";
import { CaseStateForm, EditCaseForm } from "../parts/tests/case-forms";
import { CaseMilestones, CaseSpecs } from "../parts/tests/case-links";
import { LastResultLine } from "../parts/tests/last-result";
import { type CaseItem, type LastResult, priorityTone } from "../parts/tests/types";

interface Result {
  runId: string;
  milestoneName: string;
  outcome: string;
  flaky: boolean;
  attempts: number;
  message: string | null;
  runAt: string;
}

interface Ref {
  entity: string;
  id: string;
}

interface Props extends Refusal {
  testCase: CaseItem;
  editFormFailed: boolean;
  projectName: string;
  testsNavProject: string;
  backHref: string;
  lastResult: LastResult | null;
  resultsPage: { items: Result[] };
  paging: Paging;
  checkedRecords: Ref[];
  indirectRecords: Ref[];
  aliases: { oldCaseId: string; newCaseId: string }[];
  caseSpecs: unknown[];
}

const TEXTS = ["preconditions", "inputs", "steps", "expectedResult", "postconditions", "environment"] as const;

function TestOfCase({ test }: { test: CaseItem["test"] }) {
  return (
    <Section title={t("tests.cases.test")}>
      {!test ? (
        <p className="text-muted">{t("tests.cases.noTest")}</p>
      ) : (
        <Facts
          items={[
            [
              t("tests.cases.testName"),
              <span key="name" className="flex flex-wrap items-center gap-2">
                <Code className="break-all">{test.name}</Code>
                {test.disabled && <Badge tone="warn">{t("tests.cases.disabled")}</Badge>}
              </span>,
            ],
            [t("tests.cases.testSuite"), test.suite],
            test.path !== null && [t("tests.cases.testPath"), <Code key="path" className="break-all">{test.path}</Code>],
          ]}
        />
      )}
    </Section>
  );
}

function Results() {
  const { resultsPage, paging } = useProps<Props>();
  const { Records: List, Pager } = useKit();
  const outcome = (one: Result) => (
    <span className="inline-flex items-center gap-2">
      <Status state={one.outcome}>{label("testOutcome", one.outcome)}</Status>
      {one.flaky && <Badge tone="warn">{t("tests.runs.flaky")}</Badge>}
    </span>
  );
  const runHref = (one: Result) => `/tests/runs/${encodeURIComponent(one.runId)}`;
  return (
    <Section title={t("tests.cases.recentResults")}>
      <List
        name="case-results"
        paged
        label={t("tests.cases.recentResults")}
        rows={resultsPage.items}
        rowKey={(one) => one.runId}
        href={runHref}
        columns={[
          { key: "id", header: t("tests.runs.run"), cell: (one) => <RecordLink entity="test_run" id={one.runId} /> },
          { key: "outcome", header: t("tests.runs.outcome"), cell: outcome },
          {
            key: "milestone",
            header: t("milestones.column"),
            main: true,
            cell: (one) => (
              <span title={one.message ?? undefined}>
                {one.milestoneName}
                {one.message && <span className="ml-3 font-normal text-muted">{one.message}</span>}
              </span>
            ),
          },
          { key: "attempts", header: t("tests.runs.attempts"), align: "end", desktopOnly: true, cell: (one) => one.attempts },
          { key: "at", header: t("col.at"), cell: (one) => <Time at={one.runAt} className="text-muted" /> },
        ]}
        item={(one) => ({ title: one.milestoneName, subtitle: one.runId, status: outcome(one), facts: [<Time key="at" at={one.runAt} />, one.message] })}
        empty={<p className="text-muted">{t("tests.cases.noResults")}</p>}
      />
      <Pager paging={paging} shown={resultsPage.items.length} />
    </Section>
  );
}

export default function TestCasePage() {
  const page = useProps<Props>();
  const { testCase, lastResult, checkedRecords, indirectRecords, aliases, backHref } = page;
  const { Page, Detail } = useKit();
  const names = useNames();
  const [editing, setEditing] = useState(page.editFormFailed);
  const [changing, setChanging] = useState(false);
  const renamed = useFew(aliases, 5);
  const retired = testCase.state === "RETIRED";
  const kind = names.code("TEST_CASE_KIND", testCase.kindCode);
  const stateAction = t(retired ? "tests.case.restore" : "tests.case.retire");
  return (
    <Page
      title={testCase.title}
      subtitle={testCase.id}
      back={{ href: backHref, label: t("nav.tests") }}
      badges={
        <>
          <Badge tone={retired ? "neutral" : "good"}>{label("testCaseState", testCase.state)}</Badge>
          <Badge>{kind}</Badge>
          {testCase.priority && <Badge tone={priorityTone(testCase.priority)}>{label("testCasePriority", testCase.priority)}</Badge>}
        </>
      }
      primary={{ label: t("tests.cases.edit"), onSelect: () => setEditing(true) }}
      actions={[
        { label: t("tests.cases.copyNumber"), onSelect: () => void navigator.clipboard.writeText(testCase.id) },
        { label: stateAction, danger: !retired, onSelect: () => setChanging(true) },
      ]}
    >
      {page.editFormFailed && page.formErrorDetail && !editing && !changing && (
        <Notice tone="bad" alert actions={page.formOutdated && <Button onClick={() => location.reload()}>{t("ui.reload")}</Button>}>
          {page.formErrorDetail}
        </Notice>
      )}
      <Detail
        aside={
          <Facts
            items={[
              [t("col.id"), <CopyText key="id" text={testCase.id} />],
              [t("common.project"), <TextLink key="project" href={href("/tests", { project: page.testsNavProject })}>{page.projectName}</TextLink>],
              [t("tests.cases.kind"), `${kind} (${testCase.kindCode})`],
              testCase.priority !== null && [t("tests.cases.priority"), label("testCasePriority", testCase.priority)],
              testCase.tags.length > 0 && [
                t("tests.cases.tags"),
                <Names
                  key="tags"
                  first={20}
                  items={testCase.tags.map((tag) => (
                    <Badge key={tag} className="max-w-full min-w-0">
                      <span title={tag} className="truncate">
                        {tag}
                      </span>
                    </Badge>
                  ))}
                />,
              ],
              testCase.priorId !== null && [t("tests.cases.priorId"), <Code key="prior">{testCase.priorId}</Code>],
              [t("item.createdBy"), names.session(testCase.createdBy, testCase.createdAt)],
              [t("col.created"), <Time key="created" at={testCase.createdAt} full />],
              [t("col.updated"), <Time key="updated" at={testCase.updatedAt} full />],
              [t("col.version"), testCase.version],
            ]}
          />
        }
      >
        {lastResult && (
          <p className="flex flex-wrap items-center gap-x-3 gap-y-1 rounded-lg border bg-surface px-4 py-3">
            <span className="font-medium">{t("tests.cases.lastResult")}</span>
            <LastResultLine last={lastResult} />
          </p>
        )}
        <Parts
          parts={[
            {
              key: "content",
              title: t("item.content"),
              content: (
                <>
                  {testCase.summary && (
                    <LongText key={testCase.summary}>
                      <p className="text-md wrap-anywhere">{testCase.summary}</p>
                    </LongText>
                  )}
                  <TextSection title={t("tests.cases.purpose")} text={testCase.purpose} />
                  {TEXTS.map((name) => testCase[name] !== null && <TextSection key={name} title={t(`tests.cases.${name}`)} text={testCase[name]} />)}
                </>
              ),
            },
            {
              key: "links",
              title: t("page.part.links"),
              count: testCase.milestones.length + page.caseSpecs.length + checkedRecords.length + indirectRecords.length,
              content: (
                <>
                  <CaseMilestones />
                  <CaseSpecs />
                  <Section
                    title={t("tests.links.records")}
                    count={checkedRecords.length + indirectRecords.length}
                    description={indirectRecords.length > 0 && t("tests.cases.indirect.help")}
                  >
                    {checkedRecords.length + indirectRecords.length === 0 ? (
                      <p className="text-muted">{t("tests.cases.records.none")}</p>
                    ) : (
                      <RecordLinks
                        groups={[
                          { title: t("tests.links.direct"), items: checkedRecords },
                          { title: t("tests.links.indirect"), items: indirectRecords },
                        ]}
                      />
                    )}
                  </Section>
                </>
              ),
            },
            { key: "test", title: t("page.part.codeTest"), content: <TestOfCase test={testCase.test} /> },
            {
              key: "results",
              title: t("page.part.results"),
              content: (
                <>
                  <Results />
                  {aliases.length > 0 && (
                    <Section title={t("tests.cases.aliases")}>
                      <ul className="space-y-1">
                        {renamed.shown.map((alias) => (
                          <li key={`${alias.oldCaseId}${alias.newCaseId}`} className="flex flex-wrap gap-2">
                            <RecordLink entity="test_case" id={alias.oldCaseId} />
                            <span aria-hidden="true">→</span>
                            <RecordLink entity="test_case" id={alias.newCaseId} />
                          </li>
                        ))}
                      </ul>
                      {renamed.more}
                    </Section>
                  )}
                </>
              ),
            },
          ]}
        />
      </Detail>
      <Dialog open={editing} onClose={() => setEditing(false)} title={t("tests.cases.edit")} description={testCase.id} side>
        <EditCaseForm onSaved={() => setEditing(false)} />
      </Dialog>
      <Dialog open={changing} onClose={() => setChanging(false)} title={retired ? stateAction : t("tests.case.retireConfirm", testCase.id)} description={retired ? testCase.id : t("tests.case.retireConfirm.body")}>
        <CaseStateForm state={retired ? "ACTIVE" : "RETIRED"} onSaved={() => setChanging(false)} />
      </Dialog>
    </Page>
  );
}
