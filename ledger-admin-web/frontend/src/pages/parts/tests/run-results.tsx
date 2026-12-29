// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Disclosure } from "@/ui/layout";
import { Badge, Status } from "@/ui/status";
import { Code, TextLink } from "@/ui/text";

interface Part {
  variant: string | null;
  name: string | null;
  outcome: string;
  flaky: boolean;
  message: string | null;
}

export interface RunResult {
  caseId: string;
  title: string;
  outcome: string;
  flaky: boolean;
  attempts: number;
  durationMs: number | null;
  message: string | null;
  partCount: number;
  parts: Part[];
}

const rank = (result: RunResult) => ["ERROR", "FAIL", "SKIP", "PASS"].indexOf(result.outcome) - (result.outcome === "PASS" && result.flaky ? 0.5 : 0);

const Outcome = ({ outcome, flaky }: { outcome: string; flaky: boolean }) => (
  <span className="inline-flex items-center gap-2">
    <Status state={outcome} className="font-medium">
      {label("testOutcome", outcome)}
    </Status>
    {flaky && <Badge tone="warn">{t("tests.runs.flaky")}</Badge>}
  </span>
);

const Message = ({ text }: { text: string | null }) => text && <p className="max-h-48 overflow-y-auto font-mono text-xs whitespace-pre-wrap text-muted">{text}</p>;

/** The results of the page, the ones that did not pass first. */
export function RunResults({ results }: { results: RunResult[] }) {
  return (
    <ul aria-label={t("tests.runs.results")} className="divide-y rounded-lg border bg-surface">
      {[...results].sort((a, b) => rank(a) - rank(b)).map((result) => {
        const address = `/tests/${encodeURIComponent(result.caseId)}`;
        return (
          <li key={result.caseId} className="space-y-1.5 px-4 py-3">
            <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
              <Outcome outcome={result.outcome} flaky={result.flaky} />
              <TextLink href={address} className="min-w-0 flex-1 basis-60 font-medium">
                {result.title}
              </TextLink>
              <span className="flex flex-wrap gap-x-3 text-sm text-muted tabular-nums">
                <Code>{result.caseId}</Code>
                <span>
                  {t("tests.runs.attempts")} {result.attempts}
                </span>
                <span>{result.durationMs === null ? t("common.noneValue") : t("tests.runs.durationMs", result.durationMs)}</span>
              </span>
            </div>
            <Message text={result.message} />
            {result.parts.length > 0 && (
              <Disclosure plain title={t("tests.runs.parts", result.partCount)}>
                <ul className="space-y-2">
                  {result.parts.map((part, index) => (
                    <li key={index} className="space-y-1">
                      <p className="flex flex-wrap items-center gap-2">
                        <Outcome outcome={part.outcome} flaky={part.flaky} />
                        {part.variant && <Badge>{part.variant}</Badge>}
                        {part.name}
                      </p>
                      <Message text={part.message} />
                    </li>
                  ))}
                </ul>
                {result.partCount > result.parts.length && <p className="pt-2 text-sm text-muted">{t("tests.runs.partsKept", result.parts.length, result.partCount)}</p>}
              </Disclosure>
            )}
          </li>
        );
      })}
    </ul>
  );
}
