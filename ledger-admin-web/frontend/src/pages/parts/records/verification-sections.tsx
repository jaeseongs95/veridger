// SPDX-License-Identifier: AGPL-3.0-or-later
// The check items, rule checks, targets and test results of one verification record.
import { t } from "@/lib/i18n";
import { label, stateLabel } from "@/lib/labels";
import { Section } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Code, Markdown, None, TextLink, Time } from "@/ui/text";
import { FoundTarget } from "./targets";

export interface Item {
  no: number;
  what: string;
  how: string | null;
  expected: string | null;
  actual: string | null;
  outcome: string;
}

export interface RuleCheck {
  ruleId: string;
  verNo: number;
  title: string;
  level: string;
  status: string;
  checkedVerNo: number | null;
  actual: string | null;
}

export interface TargetView {
  entity: string;
  id: string;
  title: string | null;
  state: string | null;
  found: boolean;
  lastResults: { caseId: string; outcome: string; runId: string; runNo: number; commit: string | null; publishedAt: string | null }[];
}

/** A check item is plain text whose line breaks count, so only its `inline code` is set apart. */
const InlineCode = ({ text }: { text: string }) =>
  text.split(/`([^`\n]+)`/).map((part, index) =>
    index % 2 ? (
      <Code key={index} className="rounded-sm bg-sunken px-1">
        {part}
      </Code>
    ) : (
      part
    ),
  );

const outcomeState = (outcome: string) => (outcome === "NA" ? "CANCELLED" : outcome);
const RULE_TONE: Record<string, "good" | "warn" | "bad" | "neutral"> = { PASS: "good", NA: "neutral", WAIVED: "warn", STALE_VER: "warn", MISSING: "bad" };

export function Items({ items }: { items: Item[] }) {
  const count = (outcome: string) => items.filter((item) => item.outcome === outcome).length;
  return (
    <Section title={t("verification.items")} count={items.length} description={t("verification.items.summary", count("PASS"), count("FAIL"), count("NA"))}>
      <ol className="divide-y rounded-lg border bg-surface">
        {items.map((item) => (
          <li key={item.no} aria-label={t("verification.item.row", item.no, item.what)} className="space-y-2 p-4">
            <div className="flex flex-wrap items-start gap-x-3 gap-y-1">
              <h3 className="min-w-0 flex-1 basis-60 font-medium break-words">
                <span className="mr-2 text-muted tabular-nums">{item.no}</span>
                <InlineCode text={item.what} />
              </h3>
              <Status state={outcomeState(item.outcome)}>{label("verificationOutcome", item.outcome)}</Status>
            </div>
            <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-1 text-sm">
              {(
                [
                  [t("verification.item.actual"), item.actual],
                  [t("verification.item.expected"), item.expected],
                  [t("verification.item.how"), item.how],
                ] as const
              ).map(([name, value]) => (
                <div key={name} className="contents">
                  <dt className="text-muted">{name}</dt>
                  <dd className="min-w-0 break-words whitespace-pre-wrap">{value === null ? <None /> : <InlineCode text={value} />}</dd>
                </div>
              ))}
            </dl>
          </li>
        ))}
      </ol>
    </Section>
  );
}

export function RuleChecks({ checks }: { checks: RuleCheck[] }) {
  if (checks.length === 0) return null;
  return (
    <Section title={t("records.ruleChecks.title")} count={checks.length}>
      <ul className="divide-y rounded-lg border bg-surface">
        {checks.map((check) => (
          <li key={check.ruleId} className="space-y-1 px-4 py-3">
            <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
              <Code>
                {check.ruleId} v{check.verNo}
              </Code>
              <span className="min-w-0 flex-1 basis-48 break-words">{check.title}</span>
              <span className="text-sm text-muted">{label("ruleLevel", check.level)}</span>
              <Status tone={RULE_TONE[check.status]}>{t(`records.ruleCheck.${check.status}`)}</Status>
            </div>
            {check.checkedVerNo !== null && check.checkedVerNo !== check.verNo && <p className="text-sm text-muted">{t("records.ruleCheck.checkedVer", check.checkedVerNo)}</p>}
            {check.actual && <p className="text-sm break-words whitespace-pre-wrap"><InlineCode text={check.actual} /></p>}
          </li>
        ))}
      </ul>
    </Section>
  );
}

export function Targets({ targets }: { targets: TargetView[] }) {
  return (
    <Section id="verification-targets" title={t("verification.targets")} count={targets.length}>
      <ul className="divide-y rounded-lg border bg-surface">
        {targets.map((target) => (
          <li key={`${target.entity}${target.id}`} className="flex flex-wrap items-center gap-x-3 gap-y-1 px-4 py-3">
            <FoundTarget target={target} />
            {target.title && <span className="min-w-0 flex-1 basis-48 break-words">{target.title}</span>}
            {target.found && target.state && <Status state={target.state}>{stateLabel(target.entity, target.state)}</Status>}
          </li>
        ))}
      </ul>
    </Section>
  );
}

export function Method({ text }: { text: string }) {
  return (
    <Section title={t("verification.method")}>
      <Markdown text={text} />
    </Section>
  );
}

export function LastResults({ targets }: { targets: TargetView[] }) {
  const total = targets.reduce((sum, target) => sum + target.lastResults.length, 0);
  if (total === 0) return null;
  return (
    <Section title={t("verification.lastResults")} count={total}>
      {targets
        .filter((target) => target.lastResults.length > 0)
        .map((target) => (
          <div key={`${target.entity}${target.id}`} className="space-y-1">
            <h3 className="font-medium">
              {label("entity", target.entity)} <Code>{target.id}</Code>
            </h3>
            <ul className="divide-y rounded-lg border bg-surface">
              {target.lastResults.map((result) => (
                <li key={`${result.caseId}${result.runId}`} className="flex flex-wrap items-center gap-x-3 px-4 py-2">
                  <TextLink href={`/tests/${encodeURIComponent(result.caseId)}`} className="font-mono text-sm">
                    {result.caseId}
                  </TextLink>
                  <Status state={result.outcome}>{label("testOutcome", result.outcome)}</Status>
                  <TextLink href={`/tests/runs/${encodeURIComponent(result.runId)}`}>#{result.runNo}</TextLink>
                  {result.commit && <Code>{result.commit.slice(0, 12)}</Code>}
                  {result.publishedAt && <Time at={result.publishedAt} className="text-muted" />}
                </li>
              ))}
            </ul>
          </div>
        ))}
    </Section>
  );
}
