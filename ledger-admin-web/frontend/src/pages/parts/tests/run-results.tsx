// SPDX-License-Identifier: AGPL-3.0-or-later
import { Check, Copy } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Dialog } from "@/ui/dialog";
import { Disclosure } from "@/ui/layout";
import { useScrollStop } from "@/ui/scrolls";
import { Badge, Status } from "@/ui/status";
import { Code, None, TextLink } from "@/ui/text";
import { shortTitle } from "./types";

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

const MESSAGE = "font-mono text-xs break-words whitespace-pre-wrap";

/** A long message opened: it scrolls in its box, which then takes the focus so that the keyboard scrolls it too. */
function OpenedMessage({ text }: { text: string }) {
  const { ref, tabIndex } = useScrollStop<HTMLParagraphElement>();
  return (
    <p ref={ref} tabIndex={tabIndex} className={cx(MESSAGE, "max-h-[50dvh] overflow-y-auto")}>
      {text}
    </p>
  );
}

/** A message as written: a long one shows its first lines until the rest is asked for, and it can be copied whole. Opened, it
 * scrolls in a box of half the screen, so that the way to close it and the next environment stay near. */
function Message({ text }: { text: string | null }) {
  const [open, setOpen] = useState(false);
  const [copied, setCopied] = useState(false);
  if (!text) return null;
  const copy = async () => {
    await navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  };
  const long = text.length > 400 || text.split("\n").length > 6;
  return (
    <div>
      {long && open ? <OpenedMessage text={text} /> : <p className={cx(MESSAGE, long && "line-clamp-6")}>{text}</p>}
      <div className="flex items-center gap-2">
        {long && (
          <Button look="ghost" aria-expanded={open} className="text-accent" onClick={() => setOpen(!open)}>
            {t(open ? "ui.showLess" : "ui.showAll")}
          </Button>
        )}
        <Button look="ghost" className="ml-auto" icon={copied ? <Check /> : <Copy />} aria-label={`${t("common.copy")}: ${t("tests.runs.message")}`} onClick={copy}>
          {t("common.copy")}
        </Button>
        {/* the word tells everyone that it worked, not only those who see the sign change */}
        <span role="status" className="text-xs whitespace-nowrap text-good empty:hidden">
          {copied ? t("ui.copied") : ""}
        </span>
      </div>
    </div>
  );
}

const duration = (result: RunResult) => (result.durationMs === null ? t("common.noneValue") : t("tests.runs.durationMs", result.durationMs));

/** The characters of a title in the head of a popup: about three lines of a phone. */
const TITLE = 60;

/** The results of the page, the ones that did not pass first as the server pages them; a row opens its messages and its variants. */
export function RunResults({ results }: { results: RunResult[] }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const result = results.find((one) => one.caseId === opened);
  const outcome = (one: RunResult) => <Outcome outcome={one.outcome} flaky={one.flaky} />;
  return (
    <>
      {/* the order has no column head to click, so the list says it */}
      {results.some((one) => one.outcome !== "PASS") && <p className="text-xs text-muted">{t("tests.runs.failedFirst")}</p>}
      <Records
        paged
        name="run-results"
        label={t("tests.runs.results")}
        rows={[...results].sort((a, b) => rank(a) - rank(b))}
        rowKey={(one) => one.caseId}
        onOpen={(one) => setOpened(one.caseId)}
        columns={[
          { key: "outcome", header: t("tests.runs.outcome"), essential: true, cell: outcome },
          { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
          // plain, as in the list of the cases; the popup of the row opens the case
          { key: "case", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.caseId}</Code> },
          // a column of ones says nothing
          { key: "attempts", header: t("tests.runs.attempts"), align: "end", wideOnly: true, hidden: !results.some((one) => one.attempts > 1), cell: (one) => one.attempts },
          { key: "duration", header: t("tests.runs.duration"), align: "end", cell: duration },
        ]}
        item={(one) => ({ title: one.title, subtitle: one.caseId, status: outcome(one), facts: [`${t("tests.runs.attempts")} ${one.attempts}`, duration(one)] })}
        empty={<None />}
      />
      {/* the head of the popup stays short, so that the result is not pushed down; a long title opens in the body */}
      <Dialog open={result !== undefined} onClose={() => setOpened(null)} title={result ? shortTitle(result.title, TITLE) : ""} description={result && <Code>{result.caseId}</Code>} wide>
        {result && (
          <div className="space-y-4">
            {[...result.title].length > TITLE && (
              <Disclosure key={result.caseId} plain title={t("ui.showWholeTitle")}>
                <p className="font-medium wrap-anywhere">{result.title}</p>
              </Disclosure>
            )}
            <p className="flex flex-wrap items-center gap-x-4 gap-y-1">
              {outcome(result)}
              <span className="text-sm text-muted tabular-nums">
                {t("tests.runs.attempts")} {result.attempts} · {duration(result)}
              </span>
            </p>
            {/* how each environment went stands before the long messages */}
            {result.parts.length > 0 && (
              <section className="space-y-2">
                <h3 className="font-medium">{t("tests.runs.parts", result.partCount)}</h3>
                <ul className="space-y-3">
                  {result.parts.map((part, index) => (
                    <li key={index} className="space-y-1">
                      <p className="flex flex-wrap items-center gap-2">
                        <Outcome outcome={part.outcome} flaky={part.flaky} />
                        {part.variant && <Badge>{part.variant}</Badge>}
                        {part.name && t("tests.runs.partName", part.name)}
                      </p>
                      <Message key={`${result.caseId}-${index}`} text={part.message} />
                    </li>
                  ))}
                </ul>
                {result.partCount > result.parts.length && <p className="text-sm text-muted">{t("tests.runs.partsKept", result.parts.length, result.partCount)}</p>}
              </section>
            )}
            <Message key={result.caseId} text={result.message} />
            {result.outcome === "SKIP" && !result.message && <p className="text-sm text-muted">{t("tests.runs.noSkipReason")}</p>}
            <p>
              <TextLink href={`/tests/${encodeURIComponent(result.caseId)}#results`}>{t("tests.runs.openCase")}</TextLink>
            </p>
          </div>
        )}
      </Dialog>
    </>
  );
}
