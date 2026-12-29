// SPDX-License-Identifier: AGPL-3.0-or-later
// The test runs of the milestone and its code coverage.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { cx } from "@/ui/cx";
import { Badge, Status } from "@/ui/status";
import { TextLink, Time } from "@/ui/text";
import { NoRows } from "./rows";
import type { Coverage, Run, WorkspaceProps } from "./types";

const points = (change: number) => `${change > 0 ? "+" : ""}${change.toFixed(1)}`;

export function CodeCoverage({ coverage }: { coverage: Coverage }) {
  const now = coverage.latest?.coverage;
  const { lineChange, branchChange } = coverage;
  const { device } = useKit();
  return (
    <section aria-label={t("coverage.title")} className={cx("flex gap-x-4 gap-y-1 rounded-lg border bg-surface px-4 py-3", device === "phone" ? "flex-col" : "flex-wrap items-center")}>
      <h2 className="font-semibold">{t("coverage.title")}</h2>
      {coverage.standing !== "NO_MINIMUM" && <Status state={coverage.standing}>{label("coverageStanding", coverage.standing)}</Status>}
      {coverage.latest && now ? (
        <>
          <span>{t("coverage.lines", now.lines.percent?.toFixed(1), now.lines.covered, now.lines.total)}</span>
          {now.branches.percent !== null && <span>{t("coverage.branches", now.branches.percent.toFixed(1), now.branches.covered, now.branches.total)}</span>}
          <span>
            {t("coverage.measuredRun")} <TextLink inText href={`/tests/runs/${encodeURIComponent(coverage.latest.runId)}`}>{coverage.latest.runId}</TextLink>
          </span>
        </>
      ) : (
        <span className="text-muted">{t("coverage.none")}</span>
      )}
      {coverage.lineMinimum !== null && <span className="text-sm text-muted">{t("coverage.lineMinimum", coverage.lineMinimum)}</span>}
      {coverage.branchMinimum !== null && <span className="text-sm text-muted">{t("coverage.branchMinimum", coverage.branchMinimum)}</span>}
      {coverage.previous && (
        <span className="flex flex-wrap gap-x-2 text-sm text-muted">
          <span>{t("coverage.previous", coverage.previous.milestoneName)}</span>
          {lineChange !== null && <span>{t("coverage.lineChange", points(lineChange))}</span>}
          {branchChange !== null && <span>{t("coverage.branchChange", points(branchChange))}</span>}
        </span>
      )}
    </section>
  );
}

export function RunRows() {
  const { runs = [], shownHref } = useProps<WorkspaceProps>();
  const { Records } = useKit();
  // a failure or an error is seen at once among the other counts
  const tally = (key: string, count: number, bad: boolean) => <span className={cx("whitespace-nowrap", bad && count > 0 && "font-semibold text-bad")}>{t(`milestones.runs.${key}`, count)}</span>;
  const results = (run: Run) => (
    <span className="inline-flex flex-wrap items-center gap-x-2 gap-y-1">
      {run.pass + run.fail + run.error + run.skip === 0 ? (
        <span className="text-muted">{t("milestones.runs.noResults")}</span>
      ) : (
        <>
          {tally("pass", run.pass, false)}
          {tally("fail", run.fail, true)}
          {tally("error", run.error, true)}
          {tally("skip", run.skip, false)}
        </>
      )}
      {run.flaky > 0 && <Badge tone="warn">{t("tests.runs.flakyCount", run.flaky)}</Badge>}
    </span>
  );
  const problem = (run: Run) => {
    const error = run.ingestError;
    if (!error?.errorText) return null;
    return error.errorLine === null ? error.errorText : t("tests.runs.ingestErrorLine", error.errorLine, error.errorText);
  };
  const state = (run: Run) => <Status state={run.state}>{label("testRunState", run.state)}</Status>;
  const source = (run: Run) => label("testRunSource", run.source);
  // the mark of a run that the gate leaves out stands with the state, which no screen leaves out
  const excluded = (run: Run) => run.ciGateExcluded && <Badge tone="warn">{t("tests.runs.ciGateOff")}</Badge>;
  const ci = (run: Run) => [run.ciRef, run.ciCommit?.slice(0, 12)].filter(Boolean).join(" · ");
  return (
    <Records
      name="workspace-runs"
      paged
      label={t("milestones.tabs.test_run")}
      rows={runs}
      rowKey={(run) => run.id}
      href={(run) => href(`/tests/runs/${encodeURIComponent(run.id)}`, { from: shownHref })}
      columns={[
        {
          key: "run",
          header: t("tests.runs.run"),
          main: true,
          cell: (run) => (
            <>
              <span className="whitespace-nowrap touch:block">{run.id}</span>
              <span className="ml-3 text-xs font-normal text-muted touch:ml-0 touch:block touch:truncate" title={[run.ciRef, run.ciCommit].filter(Boolean).join(" ")}>
                {ci(run)}
              </span>
            </>
          ),
        },
        { key: "created", header: t("col.created"), cell: (run) => <Time at={run.createdAt} className="text-muted" /> },
        { key: "results", header: t("tests.runs.counts"), wrap: true, cell: results },
        { key: "source", header: t("tests.runs.source"), desktopOnly: true, cell: source },
        {
          key: "state",
          header: t("common.state"),
          cell: (run) => (
            <>
              <span className="inline-flex items-center gap-2 @max-3xl:flex-col @max-3xl:items-start @max-3xl:gap-0">
                {state(run)}
                {excluded(run)}
              </span>
              {problem(run) && (
                <span className="block max-w-60 truncate text-xs text-bad" title={problem(run) ?? undefined}>
                  {problem(run)}
                </span>
              )}
            </>
          ),
        },
      ]}
      item={(run) => ({
        title: run.id,
        status: (
          <span className="inline-flex items-center gap-2">
            {state(run)}
            {excluded(run)}
          </span>
        ),
        facts: [
          results(run),
          <span key="from">
            {source(run)} · <Time at={run.createdAt} />
            {ci(run) && ` · ${ci(run)}`}
          </span>,
          problem(run),
        ],
      })}
      empty={<NoRows />}
    />
  );
}
