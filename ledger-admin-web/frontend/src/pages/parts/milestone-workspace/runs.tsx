// SPDX-License-Identifier: AGPL-3.0-or-later
// The test runs of the milestone and its code coverage.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { cx } from "@/ui/cx";
import { Disclosure } from "@/ui/layout";
import { Badge, Status } from "@/ui/status";
import { TextLink, Time } from "@/ui/text";
import { NoRows } from "./rows";
import type { Coverage, Run, WorkspaceProps } from "./types";

const points = (change: number) => `${change > 0 ? "+" : ""}${change.toFixed(1)}`;

export function CodeCoverage({ coverage }: { coverage: Coverage }) {
  const now = coverage.latest?.coverage;
  const { lineChange, branchChange } = coverage;
  const { device } = useKit();
  const phone = device === "phone";
  const body = (
    <section
      aria-label={t("coverage.title")}
      className={cx("flex gap-x-4 gap-y-1", phone ? "flex-col" : "flex-wrap items-center rounded-lg border bg-surface px-4 py-3")}
    >
      <h2 className={phone ? "sr-only" : "font-semibold"}>{t("coverage.title")}</h2>
      {coverage.standing !== "NO_MINIMUM" && <Status state={coverage.standing}>{label("coverageStanding", coverage.standing)}</Status>}
      {coverage.latest && now ? (
        <>
          <span>{t("coverage.lines", now.lines.percent?.toFixed(1), now.lines.covered, now.lines.total)}</span>
          {now.branches.percent !== null && (
            <span>{t("coverage.branches", now.branches.percent.toFixed(1), now.branches.covered, now.branches.total)}</span>
          )}
          <span>
            {t("coverage.measuredRun")}{" "}
            <TextLink inText href={`/tests/runs/${encodeURIComponent(coverage.latest.runId)}`}>
              {coverage.latest.runId}
            </TextLink>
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
  if (!phone) return body;
  // a phone keeps one line with the two numbers, so that the runs are on the first screen; the rest opens under it
  const short =
    now &&
    [
      t("coverage.short.lines", now.lines.percent?.toFixed(1)),
      now.branches.percent !== null && t("coverage.short.branches", now.branches.percent.toFixed(1)),
    ]
      .filter(Boolean)
      .join(" · ");
  return <Disclosure title={[t("coverage.title"), short].filter(Boolean).join(" · ")}>{body}</Disclosure>;
}

export function RunRows() {
  const { runs = [], shownHref } = useProps<WorkspaceProps>();
  const { Records, device } = useKit();
  // a failure or an error is seen at once among the other counts; a count of nothing but the passed ones is left out, so that the
  // results stay on one line
  const tally = (key: string, count: number, bad: boolean) =>
    (count > 0 || key === "pass") && (
      <span className={cx("whitespace-nowrap", bad && count > 0 && "font-semibold text-bad")}>{t(`milestones.runs.${key}`, count)}</span>
    );
  // the counts stay on one line and the retries stand under them; only a phone breaks the counts apart
  const results = (run: Run) => (
    <span className="inline-flex flex-col items-start gap-y-1">
      {run.pass + run.fail + run.error + run.skip === 0 ? (
        <span className="text-muted">{t("milestones.runs.noResults")}</span>
      ) : (
        <span className={cx("inline-flex items-center gap-x-2", device === "phone" && "flex-wrap")}>
          {tally("pass", run.pass, false)}
          {tally("fail", run.fail, true)}
          {tally("error", run.error, true)}
          {tally("skip", run.skip, false)}
        </span>
      )}
      {run.flaky > 0 && <Badge tone="warn">{t("tests.runs.flakyCount", run.flaky)}</Badge>}
    </span>
  );
  const problem = (run: Run) => {
    const error = run.ingestError;
    if (!error?.errorText) return null;
    return error.errorLine === null ? error.errorText : t("tests.runs.ingestErrorLine", error.errorLine, error.errorText);
  };
  // almost every run is published, so only another state is marked
  const state = (run: Run) =>
    run.state === "PUBLISHED" ? (
      <span className="text-muted">{label("testRunState", run.state)}</span>
    ) : (
      <Status state={run.state}>{label("testRunState", run.state)}</Status>
    );
  const source = (run: Run) => label("testRunSource", run.source);
  // the mark of a run that the gate leaves out stands with the state, which no screen leaves out
  const excluded = (run: Run) => run.ciGateExcluded && <Badge tone="warn">{t("tests.runs.ciGateOff")}</Badge>;
  // the name of a branch or a tag without the path git keeps it under
  const ci = (run: Run) => [run.ciRef?.replace(/^refs\/(heads|tags)\//, ""), run.ciCommit?.slice(0, 12)].filter(Boolean).join(" · ");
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
              <span className="ml-3 text-xs font-normal text-muted touch:ml-0 touch:block touch:whitespace-normal touch:break-words">
                {ci(run)}
              </span>
            </>
          ),
        },
        { key: "created", header: t("col.created"), essential: true, cell: (run) => <Time at={run.createdAt} className="text-muted" /> },
        { key: "results", header: t("tests.runs.counts"), essential: true, cell: results },
        { key: "source", header: t("tests.runs.source"), desktopOnly: true, cell: source },
        {
          key: "state",
          header: t("common.state"),
          essential: true,
          cell: (run) => (
            <>
              <span className="inline-flex items-center gap-2 @max-3xl:flex-col @max-3xl:items-start @max-3xl:gap-0">
                {state(run)}
                {excluded(run)}
              </span>
              {problem(run) && (
                <span className="block w-max max-w-60 text-xs text-bad whitespace-normal break-words">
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
          <span key="from" className="whitespace-nowrap">
            {source(run)} · <Time at={run.createdAt} />
          </span>,
          // what went wrong matters more than the commit, which the page of the run shows too
          problem(run) ?? ci(run),
        ],
      })}
      empty={<NoRows />}
    />
  );
}
