// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Paging, Refusal } from "@/lib/types";
import { RecordLink, TextParts, textPart } from "@/records/item/sections";
import { anyOption } from "@/records/filters";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Disclosure, Facts, Section } from "@/ui/layout";
import { LongText, Names, PageRows, PART_ROWS, useFew } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Badge, Notice, Status } from "@/ui/status";
import { Code, CopyText, TextLink, Time } from "@/ui/text";
import { CaseStateForm, EditCaseForm } from "../parts/tests/case-forms";
import { CaseMilestones, CaseRecords, CaseSpecs } from "../parts/tests/case-links";
import { InfoButton } from "../parts/tests/info";
import { LastResultLine } from "../parts/tests/last-result";
import { type CaseItem, type LastResult, priorityTone, shortTitle } from "../parts/tests/types";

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
  resultsPage: { items: Result[]; matchingCount?: number | null };
  paging: Paging;
  sizes: number[];
  outcome?: string;
  outcomes?: string[];
  checkedRecords: Ref[];
  indirectRecords: Ref[];
  aliases: { oldCaseId: string; newCaseId: string }[];
  caseSpecs: unknown[];
}

const TEXTS = ["preconditions", "inputs", "steps", "expectedResult", "postconditions", "environment"] as const;

function TestOfCase({ id, test }: { id: string; test: CaseItem["test"] }) {
  return (
    <Section title={t("tests.cases.test")}>
      {!test ? (
        <p className="text-muted">{t("tests.cases.noTest", id)}</p>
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
  const { testCase, resultsPage, paging, sizes, outcome: chosen, outcomes } = useProps<Props>();
  const { Records: List, Pager, Filters } = useKit();
  const from = new URLSearchParams(usePage().url.split(/[?#]/)[1]).get("from");
  const outcome = (one: Result) => (
    <span className="inline-flex items-center gap-2">
      <Status state={one.outcome}>{label("testOutcome", one.outcome)}</Status>
      {one.flaky && <Badge tone="warn">{t("tests.runs.flaky")}</Badge>}
    </span>
  );
  const runHref = (one: Result) => `/tests/runs/${encodeURIComponent(one.runId)}`;
  return (
    <Section title={t("tests.cases.recentResults")}>
      {outcomes && (
        <Filters
          path={`/tests/${encodeURIComponent(testCase.id)}`}
          keep={{ from }}
          filters={[{ type: "select", name: "outcome", label: t("tests.runs.outcome"), value: chosen || null, options: [anyOption(), ...outcomes.map((one) => ({ value: one, label: label("testOutcome", one) }))] }]}
        />
      )}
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
          { key: "milestone", header: t("milestones.column"), main: true, cell: (one) => one.milestoneName },
          // under a heading of its own, so that what went wrong is not read as part of the milestone
          {
            key: "message",
            header: t("tests.runs.message"),
            hidden: !resultsPage.items.some((one) => one.message),
            cell: (one) =>
              one.message && (
                <span className="block max-w-72 truncate text-muted" title={one.message}>
                  {one.message}
                </span>
              ),
          },
          // a column of ones says nothing
          { key: "attempts", header: t("tests.runs.attempts"), align: "end", desktopOnly: true, hidden: !resultsPage.items.some((one) => one.attempts > 1), cell: (one) => one.attempts },
          { key: "at", header: t("col.at"), cell: (one) => <Time at={one.runAt} full className="text-muted" /> },
        ]}
        item={(one) => ({ title: one.milestoneName, subtitle: one.runId, status: outcome(one), facts: [<Time key="at" at={one.runAt} full />, one.message] })}
        empty={<p className="text-muted">{t(chosen ? "tests.cases.noResultsOfOutcome" : "tests.cases.noResults")}</p>}
      />
      <Pager paging={paging} shown={resultsPage.items.length} sizes={sizes} total={resultsPage.matchingCount ?? undefined} />
    </Section>
  );
}

export default function TestCasePage() {
  const page = useProps<Props>();
  const { testCase, lastResult, checkedRecords, indirectRecords, aliases, backHref } = page;
  const { sheet, Page } = useKit();
  const names = useNames();
  const [editing, setEditing] = useState(page.editFormFailed);
  const [changing, setChanging] = useState(false);
  const renamed = useFew(aliases, 5);
  const retired = testCase.state === "RETIRED";
  const kind = names.code("TEST_CASE_KIND", testCase.kindCode);
  const stateAction = t(retired ? "tests.case.restore" : "tests.case.retire");
  const recordCount = checkedRecords.length + indirectRecords.length;
  // a text that is empty has no tab
  const texts = [textPart(t("tests.cases.purpose"), testCase.purpose), ...TEXTS.map((name) => !!testCase[name] && textPart(t(`tests.cases.${name}`), testCase[name]))].filter((part) => !!part);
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
          <InfoButton>
            <Facts
              items={[
                [t("col.id"), <CopyText key="id" text={testCase.id} />],
                [t("common.project"), <TextLink key="project" href={href("/tests", { project: page.testsNavProject })}>{page.projectName}</TextLink>],
                [t("tests.cases.kind"), kind],
                testCase.priority !== null && [t("tests.cases.priority"), label("testCasePriority", testCase.priority)],
                testCase.tags.length > 0 && [
                  t("tests.cases.tags"),
                  <Names
                    key="tags"
                    first={5}
                    items={testCase.tags.map((tag) => (
                      <Badge key={tag} className="max-w-full min-w-0 whitespace-normal wrap-anywhere">
                        {tag}
                      </Badge>
                    ))}
                  />,
                ],
                testCase.priorId !== null && [t("tests.cases.priorId"), <Code key="prior">{testCase.priorId}</Code>],
                [t("item.createdBy"), names.session(testCase.createdBy, testCase.createdAt)],
                [t("col.created"), <Time key="created" at={testCase.createdAt} full />],
                [t("col.updated"), <Time key="updated" at={testCase.updatedAt} full />],
              ]}
            />
          </InfoButton>
        </>
      }
      primary={{ label: t("tests.cases.edit"), onSelect: () => setEditing(true) }}
      actions={[
        { label: stateAction, danger: !retired, onSelect: () => setChanging(true) },
      ]}
    >
      {page.editFormFailed && page.formErrorDetail && !editing && !changing && (
        <Notice tone="bad" alert actions={page.formOutdated && <Button onClick={() => location.reload()}>{t("ui.reload")}</Button>}>
          {page.formErrorDetail}
        </Notice>
      )}
      <PageRows value={PART_ROWS}>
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
                      <p className="text-md wrap-anywhere">
                        <span className="mr-2 text-sm text-muted">{t("tests.cases.summary")}</span>
                        <span>{testCase.summary}</span>
                      </p>
                    </LongText>
                  )}
                  {/* a row of seven tabs does not fit a phone, so there the texts fold under their names */}
                  {sheet ? (
                    <div className="space-y-2">
                      {texts.map((part, index) => (
                        <Disclosure key={part.title} title={part.title} open={index === 0}>
                          <Section quiet title={part.title}>
                            {part.content}
                          </Section>
                        </Disclosure>
                      ))}
                    </div>
                  ) : (
                    <TextParts parts={texts} />
                  )}
                </>
              ),
            },
            {
              key: "links",
              title: t("page.part.links"),
              count: testCase.milestones.length + page.caseSpecs.length + recordCount,
              content: (
                <Parts
                  inside
                  parts={[
                    { key: "milestones", title: t("nav.milestones"), count: testCase.milestones.length, content: <CaseMilestones /> },
                    { key: "specs", title: t("nav.specs"), count: page.caseSpecs.length, content: <CaseSpecs /> },
                    { key: "records", title: t("tests.links.tab"), count: recordCount, content: <CaseRecords /> },
                  ]}
                />
              ),
            },
            { key: "test", title: t("page.part.codeTest"), content: <TestOfCase id={testCase.id} test={testCase.test} /> },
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
      </PageRows>
      <Dialog open={editing} onClose={() => setEditing(false)} title={t("tests.cases.edit")} description={testCase.id} side>
        <EditCaseForm onSaved={() => setEditing(false)} />
      </Dialog>
      <Dialog
        open={changing}
        onClose={() => setChanging(false)}
        title={retired ? stateAction : t("tests.case.retireConfirm", testCase.id)}
        // the question names the case by what it checks, not only by its number
        description={
          retired ? (
            testCase.id
          ) : (
            <>
              <span className="block font-medium text-ink wrap-anywhere">{shortTitle(testCase.title, 80)}</span>
              {t("tests.case.retireConfirm.body")}
            </>
          )
        }
      >
        <CaseStateForm state={retired ? "ACTIVE" : "RETIRED"} onSaved={() => setChanging(false)} />
      </Dialog>
    </Page>
  );
}
