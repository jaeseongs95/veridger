// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import type { Paging } from "@/lib/types";
import { EmptyList, valueOptions } from "@/records/list";
import { Facts } from "@/ui/layout";
import { PageRows, PART_ROWS, useFew } from "@/ui/more";
import { Badge, Notice } from "@/ui/status";
import { Code, TextLink, Time } from "@/ui/text";
import { InfoButton } from "../parts/tests/info";
import { type RunResult, RunResults } from "../parts/tests/run-results";
import { type Coverage, type Run, RunSummary } from "../parts/tests/run-summary";

interface RunView extends Run {
  milestoneId: string;
  milestoneName: string;
  runKey: string;
  environment: string | null;
  source: string;
  ciSubject: string | null;
  ciRef: string | null;
  ciCommit: string | null;
  expectedShards: number;
  state: string;
  createdBy: string;
  createdAt: string;
  publishedAt: string | null;
  ingestError: { errorLine: number | null; errorText: string | null } | null;
  ciGateExcluded: boolean;
}

interface Props {
  run: RunView;
  projectId: string;
  projectName: string;
  shards: { shardNo: number; rowCount: number }[];
  coverage: Coverage | null;
  outcomes: string[];
  resultsPage: { items: RunResult[]; matchingCount?: number | null };
  filter: { unmetOnly: boolean | null; outcome: string[] | null; q: string | null; from: string | null };
  paging: Paging;
  sizes: number[];
  hasFilters: boolean;
  resetHref: string;
  backHref: string | null;
}

/** The repository of the subject that a CI token names, such as "repo:owner/name:ref:..."; another form is shown as it is. */
const repository = (subject: string) => /^repo:([^:]+)/.exec(subject)?.[1];

/** A git ref in words: the branch, the tag or the pull request that it names. */
function refName(ref: string): string {
  const [, kind, name] = /^refs\/(heads|tags|pull)\/(.+)$/.exec(ref) ?? [];
  if (kind === "heads") return t("tests.runs.ref.branch", name);
  if (kind === "tags") return t("tests.runs.ref.tag", name);
  return kind === "pull" ? t("tests.runs.ref.pull", name!.split("/")[0]) : ref;
}

function Properties() {
  const { run, projectId, projectName, shards, coverage } = useProps<Props>();
  const names = useNames();
  const listed = useFew(shards, 5);
  const code = (value: string) => <Code className="break-all">{value}</Code>;
  return (
    <>
      <Facts
        items={[
          [t("common.project"), <TextLink key="project" href={href("/milestones", { project: projectId })}>{projectName}</TextLink>],
          [t("milestones.column"), <TextLink key="milestone" href={href("/milestones/workspace", { milestoneId: run.milestoneId, project: projectId })}>{run.milestoneName}</TextLink>],
          [t("tests.runs.runKey"), code(run.runKey)],
          run.environment !== null && [t("tests.runs.environment"), run.environment],
          run.ciSubject !== null && [repository(run.ciSubject) ? t("tests.runs.repository") : t("tests.runs.ciSubject"), <span key="subject" className="wrap-anywhere" title={run.ciSubject}>{repository(run.ciSubject) ?? run.ciSubject}</span>],
          run.ciRef !== null && [t("tests.runs.ciRef"), <span key="ref" className="wrap-anywhere" title={run.ciRef}>{refName(run.ciRef)}</span>],
          // the commit that the coverage was measured on stands under the counts already
          run.ciCommit !== null && run.ciCommit !== coverage?.commit && [t("tests.runs.ciCommit"), code(run.ciCommit)],
          // one shard of one says nothing
          (run.expectedShards > 1 || shards.length !== run.expectedShards) && [t("tests.runs.shards"), `${shards.length} / ${run.expectedShards}`],
          [t("item.createdBy"), names.session(run.createdBy, run.createdAt)],
          [t("col.created"), <Time key="created" at={run.createdAt} full />],
          run.publishedAt !== null && [t("tests.runs.publishedAt"), <Time key="published" at={run.publishedAt} full />],
        ]}
      />
      {shards.length > 1 && (
        <ul aria-label={t("tests.runs.shards")} className="space-y-1">
          {listed.shown.map((shard) => (
            <li key={shard.shardNo}>
              {t("tests.runs.shardNo", shard.shardNo)} · {t("common.rowCount", shard.rowCount)}
            </li>
          ))}
        </ul>
      )}
      {listed.more}
    </>
  );
}

export default function TestRunPage() {
  const { run, coverage, outcomes, resultsPage, filter, paging, sizes, hasFilters, resetHref, backHref } = useProps<Props>();
  const { Page, Filters, Pager } = useKit();
  const error = run.ingestError;
  return (
    <Page
      title={run.id}
      back={backHref ? { href: backHref, label: `${run.milestoneName} · ${t("tests.runs.title")}` } : undefined}
      // which run this is, without opening its properties
      description={
        <>
          {/* the way back names the milestone already */}
          {!backHref && `${t("milestones.column")} ${run.milestoneName} · `}
          {run.environment !== null && `${run.environment} · `}
          <Time at={run.publishedAt ?? run.createdAt} full />
          {run.ciGateExcluded && <span className="block">{t("tests.runs.ciGateOffHelp")}</span>}
        </>
      }
      badges={
        <>
          <Badge state={run.state}>{label("testRunState", run.state)}</Badge>
          <Badge>{label("testRunSource", run.source)}</Badge>
          {run.ciGateExcluded && <Badge tone="warn">{t("tests.runs.ciGateOff")}</Badge>}
          <InfoButton>
            <Properties />
          </InfoButton>
        </>
      }
    >
      {(run.state === "FAILED_IMPORT" || error !== null) && (
        <Notice tone="bad" alert title={t("tests.runs.failedImportTitle")}>
          {!error?.errorText ? t("tests.runs.failedImportGeneric") : error.errorLine !== null ? t("tests.runs.ingestErrorLine", error.errorLine, error.errorText) : error.errorText}
        </Notice>
      )}
      <RunSummary run={run} coverage={coverage} from={filter.from} />
      <PageRows value={PART_ROWS}>
        <div className="space-y-4">
          <Filters
            path={`/tests/runs/${encodeURIComponent(run.id)}`}
            keep={{ from: filter.from }}
            search={{ name: "q", label: t("tests.cases.search"), value: filter.q }}
            filters={[
              { type: "select", name: "outcome", multiple: true, label: t("tests.runs.outcome"), value: filter.outcome, options: valueOptions("testOutcome", outcomes) },
              { type: "check", name: "unmetOnly", label: t("tests.runs.unmetOnly"), value: filter.unmetOnly === true },
            ]}
          />
          {resultsPage.items.length === 0 ? <EmptyList filtered={hasFilters} resetHref={resetHref} /> : <RunResults results={resultsPage.items} />}
          <Pager paging={paging} shown={resultsPage.items.length} sizes={sizes} total={resultsPage.matchingCount ?? undefined} part />
        </div>
      </PageRows>
    </Page>
  );
}
