// SPDX-License-Identifier: AGPL-3.0-or-later
// The check items, rule checks, targets and test results of one verification record.
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { RecordLinks } from "@/records/item/links";
import { Dialog } from "@/ui/dialog";
import { Section } from "@/ui/layout";
import { Status } from "@/ui/status";
import { Markdown } from "@/ui/markdown";
import { TextBox, useFew } from "@/ui/more";
import { Code, None, TextLink, Time } from "@/ui/text";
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
// a rule that was not checked has no result, so it is not red as a failure is; it still stands first
const RULE_TONE: Record<string, "good" | "warn" | "neutral"> = { PASS: "good", NA: "neutral", WAIVED: "warn", STALE_VER: "warn", MISSING: "neutral" };

export function Items({ items }: { items: Item[] }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<number | null>(null);
  const count = (outcome: string) => items.filter((item) => item.outcome === outcome).length;
  // what failed stands first; every item keeps its number
  const rows = [...items].sort((a, b) => Number(b.outcome === "FAIL") - Number(a.outcome === "FAIL"));
  const item = items.find((one) => one.no === opened);
  const outcome = (one: Item) => <Status state={outcomeState(one.outcome)}>{label("verificationOutcome", one.outcome)}</Status>;
  return (
    <Section
      quiet
      title={t("verification.items")}
      count={items.length}
      description={[t("verification.items.summary", count("PASS"), count("FAIL"), count("NA")), count("FAIL") > 0 && t("records.failedFirst")].filter(Boolean).join(" · ")}
    >
      <Records
        name="verification-items"
        label={t("verification.items")}
        rows={rows}
        rowKey={(one) => one.no}
        onOpen={(one) => setOpened(one.no)}
        columns={[
          { key: "no", header: t("col.no"), align: "end", cell: (one) => one.no },
          { key: "outcome", header: t("verification.item.outcome"), cell: outcome },
          { key: "what", header: t("verification.item.what"), main: true, cell: (one) => <InlineCode text={one.what} /> },
        ]}
        item={(one) => ({ title: <InlineCode text={one.what} />, subtitle: `#${one.no}`, status: outcome(one) })}
        empty={<None />}
      />
      <Dialog open={item !== undefined} onClose={() => setOpened(null)} title={t("verification.item.title", item?.no)} wide>
        {item && (
          <div className="space-y-4">
            {outcome(item)}
            <p className="font-medium break-words whitespace-pre-wrap">
              <InlineCode text={item.what} />
            </p>
            <dl className="space-y-3">
              {(
                [
                  [t("verification.item.actual"), item.actual],
                  [t("verification.item.expected"), item.expected],
                  [t("verification.item.how"), item.how],
                ] as const
              ).map(([name, value]) => (
                <div key={name}>
                  <dt className="text-sm text-muted">{name}</dt>
                  <dd className="break-words whitespace-pre-wrap">{value === null ? <None /> : <InlineCode text={value} />}</dd>
                </div>
              ))}
            </dl>
          </div>
        )}
      </Dialog>
    </Section>
  );
}

export function RuleChecks({ checks }: { checks: RuleCheck[] }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  const rows = [...checks].sort((a, b) => Number(b.status === "MISSING") - Number(a.status === "MISSING"));
  const check = checks.find((one) => one.ruleId === opened);
  const status = (one: RuleCheck) => <Status tone={RULE_TONE[one.status]}>{t(`records.ruleCheck.${one.status}`)}</Status>;
  const rule = (one: RuleCheck) => (
    <Code>
      {one.ruleId} v{one.verNo}
    </Code>
  );
  const summary = Object.keys(RULE_TONE)
    .map((name) => ({ name, count: checks.filter((one) => one.status === name).length }))
    .filter((one) => one.count > 0)
    .map((one) => `${t(`records.ruleCheck.${one.name}`)} ${one.count}`);
  if (checks.some((one) => one.status === "MISSING")) summary.push(t("records.failedFirst"));
  return (
    <Section quiet title={t("records.ruleChecks.title")} count={checks.length} description={summary.join(" · ")}>
      <Records
        name="verification-rule-checks"
        label={t("records.ruleChecks.title")}
        rows={rows}
        rowKey={(one) => one.ruleId}
        onOpen={(one) => setOpened(one.ruleId)}
        columns={[
          { key: "rule", header: t("col.id"), cell: rule },
          { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
          { key: "level", header: t("verification.rule.level"), desktopOnly: true, cell: (one) => label("ruleLevel", one.level) },
          { key: "status", header: t("common.status"), cell: status },
        ]}
        item={(one) => ({ title: one.title, subtitle: `${one.ruleId} v${one.verNo}`, status: status(one), facts: [label("ruleLevel", one.level)] })}
        empty={<None />}
      />
      <Dialog open={check !== undefined} onClose={() => setOpened(null)} title={check?.title ?? ""} description={check && `${check.ruleId} v${check.verNo}`} wide>
        {check && (
          <div className="space-y-3">
            <p className="flex flex-wrap items-center gap-x-4">
              <span className="text-muted">{label("ruleLevel", check.level)}</span>
              {status(check)}
            </p>
            {check.checkedVerNo !== null && check.checkedVerNo !== check.verNo && <p className="text-sm text-muted">{t("records.ruleCheck.checkedVer", check.checkedVerNo)}</p>}
            {check.actual && (
              <p className="break-words whitespace-pre-wrap">
                <InlineCode text={check.actual} />
              </p>
            )}
          </div>
        )}
      </Dialog>
    </Section>
  );
}

export function Targets({ targets }: { targets: TargetView[] }) {
  const found = targets.filter((target) => target.found);
  const missing = targets.filter((target) => !target.found);
  const gone = useFew(missing, 5);
  return (
    <Section quiet title={t("verification.targets")} count={targets.length}>
      <RecordLinks
        groups={[...new Set(found.map((target) => target.entity))].map((entity) => ({
          title: label("entity", entity),
          items: found.filter((target) => target.entity === entity).map((target) => ({ entity, id: target.id, title: target.title, state: target.state })),
        }))}
      />
      {/* a target that is gone has no page to link to */}
      {missing.length > 0 && (
        <ul className="divide-y rounded-lg border bg-surface">
          {gone.shown.map((target) => (
            <li key={`${target.entity}${target.id}`} className="px-4 py-3">
              <FoundTarget target={target} />
            </li>
          ))}
        </ul>
      )}
      {gone.more}
    </Section>
  );
}

export function Method({ text }: { text: string }) {
  return (
    <Section quiet title={t("verification.method")}>
      <TextBox label={t("verification.method")}>
        <Markdown text={text} />
      </TextBox>
    </Section>
  );
}

function ResultsOf({ target }: { target: TargetView }) {
  const { shown, more } = useFew(target.lastResults, 5);
  return (
    <div className="space-y-1">
      <h3 className="font-medium">
        {label("entity", target.entity)} <Code>{target.id}</Code>
      </h3>
      <ul className="divide-y rounded-lg border bg-surface">
        {shown.map((result) => (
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
      {more}
    </div>
  );
}

export function LastResults({ targets }: { targets: TargetView[] }) {
  const { shown, more } = useFew(
    targets.filter((target) => target.lastResults.length > 0),
    5,
  );
  return (
    <Section quiet title={t("verification.lastResults")}>
      {shown.map((target) => (
        <ResultsOf key={`${target.entity}${target.id}`} target={target} />
      ))}
      {more}
    </Section>
  );
}
