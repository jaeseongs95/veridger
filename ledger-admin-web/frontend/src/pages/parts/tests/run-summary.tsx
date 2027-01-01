// SPDX-License-Identifier: AGPL-3.0-or-later
import { count as formatted } from "@/lib/format";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Disclosure, Meter } from "@/ui/layout";
import { Status, toneOf } from "@/ui/status";
import { Code } from "@/ui/text";
import { Link } from "@/ui/link";

export interface Run {
  id: string;
  pass: number;
  fail: number;
  error: number;
  skip: number;
  flaky: number;
}

interface Part {
  total: number;
  covered: number;
  /** With one decimal; null where there is nothing to run. */
  percent: number | null;
}

export interface Coverage {
  commit: string;
  lines: Part;
  branches: Part;
}

/** How the run went, each count opening its results, and how much code it ran. */
export function RunSummary({ run, coverage, from }: { run: Run; coverage: Coverage | null; from: string | null }) {
  const address = `/tests/runs/${encodeURIComponent(run.id)}`;
  const counts = [
    { outcome: "FAIL", count: run.fail },
    { outcome: "ERROR", count: run.error },
    { outcome: "SKIP", count: run.skip },
    { outcome: "PASS", count: run.pass },
  ];
  return (
    <section aria-label={t("tests.runs.counts")} className="space-y-3 rounded-lg border bg-surface p-4">
      <ul className="grid grid-cols-[repeat(auto-fit,minmax(3.5rem,1fr))] gap-2 sm:flex sm:flex-wrap sm:items-center sm:gap-x-6">
        {counts.map(({ outcome, count }) => (
          <li key={outcome}>
            <Link
              href={href(address, { outcome, from })}
              preserveState
              preserveScroll
              className="inline-flex min-h-11 min-w-11 flex-col justify-center hover:underline sm:flex-row sm:items-center sm:justify-start sm:gap-2"
            >
              <Status tone={count === 0 ? "neutral" : toneOf(outcome)}>{label("testOutcome", outcome)}</Status>
              <span className="text-xl font-semibold tabular-nums">{formatted(count)}</span>
            </Link>
          </li>
        ))}
        {run.flaky > 0 && <li className="col-span-full text-warn">{t("tests.runs.flakyCount", run.flaky)}</li>}
      </ul>
      {coverage && (
        <div className="grid gap-3 border-t pt-3 sm:grid-cols-2">
          <div className="space-y-1.5">
            <p>{t("coverage.lines", coverage.lines.percent?.toFixed(1), coverage.lines.covered, coverage.lines.total)}</p>
            <Meter done={coverage.lines.covered} total={coverage.lines.total} />
          </div>
          {coverage.branches.percent !== null && (
            <div className="space-y-1.5">
              <p>{t("coverage.branches", coverage.branches.percent.toFixed(1), coverage.branches.covered, coverage.branches.total)}</p>
              <Meter done={coverage.branches.covered} total={coverage.branches.total} />
            </div>
          )}
          <div className="flex flex-wrap items-start gap-x-4 sm:col-span-2">
            <p className="flex min-h-8 items-center gap-1 text-sm text-muted touch:min-h-11" title={coverage.commit}>
              {t("coverage.commit")} <Code>{coverage.commit.slice(0, 9)}</Code>
            </p>
            <Disclosure plain title={t("tests.runs.coverageTerms")}>
              <p className="max-w-[72ch] text-sm text-muted">{t("tests.runs.coverageTermsHelp")}</p>
            </Disclosure>
          </div>
        </div>
      )}
    </section>
  );
}
