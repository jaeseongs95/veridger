// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { RecordLink } from "@/records/item/sections";
import { Dialog } from "@/ui/dialog";
import { Badge, Status } from "@/ui/status";
import { None } from "@/ui/text";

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

const Message = ({ text }: { text: string | null }) => text && <p className="font-mono text-xs break-words whitespace-pre-wrap text-muted">{text}</p>;

const duration = (result: RunResult) => (result.durationMs === null ? t("common.noneValue") : t("tests.runs.durationMs", result.durationMs));

/** The results of the page, the ones that did not pass first; a row opens its messages and its variants. */
export function RunResults({ results }: { results: RunResult[] }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const result = results.find((one) => one.caseId === opened);
  const outcome = (one: RunResult) => <Outcome outcome={one.outcome} flaky={one.flaky} />;
  return (
    <>
      <Records
        paged
        name="run-results"
        label={t("tests.runs.results")}
        rows={[...results].sort((a, b) => rank(a) - rank(b))}
        rowKey={(one) => one.caseId}
        onOpen={(one) => setOpened(one.caseId)}
        columns={[
          { key: "outcome", header: t("tests.runs.outcome"), cell: outcome },
          { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
          { key: "case", header: t("col.id"), cell: (one) => <RecordLink entity="test_case" id={one.caseId} /> },
          { key: "attempts", header: t("tests.runs.attempts"), wideOnly: true, align: "end", cell: (one) => one.attempts },
          { key: "duration", header: t("tests.runs.duration"), align: "end", cell: duration },
        ]}
        item={(one) => ({ title: one.title, subtitle: one.caseId, status: outcome(one), facts: [`${t("tests.runs.attempts")} ${one.attempts}`, duration(one)] })}
        empty={<None />}
      />
      <Dialog open={result !== undefined} onClose={() => setOpened(null)} title={result?.title ?? ""} description={result && <RecordLink entity="test_case" id={result.caseId} />} wide>
        {result && (
          <div className="space-y-4">
            <p className="flex flex-wrap items-center gap-x-4 gap-y-1">
              {outcome(result)}
              <span className="text-sm text-muted tabular-nums">
                {t("tests.runs.attempts")} {result.attempts} · {duration(result)}
              </span>
            </p>
            <Message text={result.message} />
            {result.parts.length > 0 && (
              <section className="space-y-2">
                <h3 className="font-medium">{t("tests.runs.parts", result.partCount)}</h3>
                <ul className="space-y-3">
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
                {result.partCount > result.parts.length && <p className="text-sm text-muted">{t("tests.runs.partsKept", result.parts.length, result.partCount)}</p>}
              </section>
            )}
          </div>
        )}
      </Dialog>
    </>
  );
}
