// SPDX-License-Identifier: AGPL-3.0-or-later
// How one version of a rule reads, and what a change does to it.
import type { ReactNode } from "react";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Disclosure, Facts } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Markdown } from "@/ui/markdown";
import { LongText } from "@/ui/more";
import { None } from "@/ui/text";
import type { RuleText } from "./types";

/** The set of all projects is created with an English name; while it still has that name it is told in the language of the screen. */
export const shownSetName = (name: string, allProjects: boolean) => (allProjects && name === "All projects" ? t("rules.set.defaultName") : name);

/** The names of the attributes of a rule, in the order they are told. */
function useAttributes() {
  const names = useNames();
  return (rule: RuleText): { name: string; value: string }[] => [
    { name: t("rules.field.level"), value: label("ruleLevel", rule.level) },
    { name: t("rules.field.phases"), value: rule.phases.map((phase) => label("rulePhase", phase)).join(", ") },
    { name: t("rules.field.role"), value: label("ruleRole", rule.role) },
    { name: t("rules.field.kind"), value: names.code("WORK_RULE_KIND", rule.kindCode) },
    { name: t("rules.field.sortOrder"), value: rule.sortOrder === null || rule.sortOrder === undefined ? "" : String(rule.sortOrder) },
    { name: t("rules.view.overrides"), value: rule.overridesRuleId ?? "" },
    { name: t("rules.view.adrRef"), value: rule.adrRef ?? "" },
    { name: t("rules.view.sourceQuote"), value: rule.sourceQuote ?? "" },
  ];
}

/** A title in a row of a phone, which has one line: a long word is cut where the line ends, not moved to a line that is not shown. */
export const PhoneTitle = ({ children }: { children: ReactNode }) => <span className="break-all">{children}</span>;

const Body = ({ text }: { text: string }) => (
  <LongText key={text}>
    <Markdown text={text} />
  </LongText>
);

/** The short attributes stand beside each other; the ones that can be long have a line each. */
function Attributes({ rule, extra = [] }: { rule: RuleText; extra?: [string, ReactNode][] }) {
  const attributes = useAttributes();
  const all = attributes(rule);
  const short = all.slice(0, 5).filter((one) => one.value !== "");
  const long = [...all.slice(5).filter((one) => one.value !== "").map((one): [string, ReactNode] => [one.name, one.value]), ...extra];
  return (
    <>
      {short.length > 0 && (
        <dl className="flex flex-wrap gap-x-4 gap-y-1 text-sm">
          {short.map((one) => (
            <div key={one.name} className="flex gap-1.5">
              <dt className="text-muted">{one.name}</dt>
              <dd>{one.value}</dd>
            </div>
          ))}
        </dl>
      )}
      {long.length > 0 && <Facts items={long} />}
    </>
  );
}

/** `bare` leaves out the title, which the heading of the popup says, and the order, which tells a reader nothing. */
export function RuleContent({ rule, extra, bare }: { rule: RuleText; extra?: [string, ReactNode][]; bare?: boolean }) {
  return (
    <div className="space-y-3">
      {!bare && rule.title && <p className="font-semibold break-words">{rule.title}</p>}
      {rule.body && <Body text={rule.body} />}
      <Attributes rule={bare ? { ...rule, sortOrder: null } : rule} extra={extra} />
    </div>
  );
}

/** An added rule in a few lines: what it is called, how strong it is, when and for whom, and its text. */
export function RuleBrief({ rule, bare }: { rule: RuleText; /** The heading of the popup says the title. */ bare?: boolean }) {
  const line = [label("ruleLevel", rule.level), rule.phases.map((phase) => label("rulePhase", phase)).join(", "), label("ruleRole", rule.role)];
  return (
    <div className="space-y-2">
      {!bare && rule.title && <p className="font-semibold break-words">{rule.title}</p>}
      <p className="text-sm text-muted">{line.filter(Boolean).join(" · ")}</p>
      {rule.body && <Body text={rule.body} />}
    </div>
  );
}

interface Row {
  name: string;
  before: string;
  after: string;
  markdown?: boolean;
}

const Value = ({ side, text, markdown }: { side: string; text: string; markdown?: boolean }) => (
  <div className="min-w-0">
    <p className="text-xs text-muted">{side}</p>
    {!text ? <None /> : markdown ? <Body text={text} /> : <p className="break-words">{text}</p>}
  </div>
);

/**
 * What a change does to a rule: only what differs stands as "now" beside "after", and what stays the same is told once. The
 * title belongs to the heading of whoever shows this. `after` is null for a retirement.
 */
export function Compare({ before, after }: { before: RuleText | null | undefined; after: RuleText | null }) {
  const attributes = useAttributes();
  if (!after)
    return (
      <div className="space-y-3">
        <Badge tone="bad">{label("ruleAction", "RETIRE")}</Badge>
        {before && <RuleContent rule={before} bare />}
      </div>
    );
  if (!before) return <RuleContent rule={after} bare />;
  const now = attributes(before);
  const rows: Row[] = [
    { name: t("col.title"), before: before.title ?? "", after: after.title ?? "" },
    ...attributes(after).map((one, index) => {
      const old = now[index]?.value ?? "";
      // a proposal carries no order, which is not a change of it
      const absent = after.sortOrder === undefined && one.name === t("rules.field.sortOrder");
      return { name: one.name, before: old, after: absent ? old : one.value };
    }),
    { name: t("rules.view.body"), before: before.body ?? "", after: after.body ?? "", markdown: true },
  ];
  const changed = rows.filter((row) => row.before !== row.after);
  const same = rows.filter((row) => row.before === row.after && row.before !== "" && row.name !== t("col.title") && row.name !== t("rules.field.sortOrder"));
  const facts = same.filter((row) => !row.markdown);
  return (
    <div className="space-y-3">
      {changed.map((row) => (
        <div key={row.name} className="space-y-1">
          <h4 className="text-sm font-medium">{row.name}</h4>
          <div className="grid gap-x-5 gap-y-2 md:grid-cols-2">
            <Value side={t("rules.diff.before")} text={row.before} markdown={row.markdown} />
            <Value side={t("rules.diff.after")} text={row.after} markdown={row.markdown} />
          </div>
        </div>
      ))}
      {same.length > 0 && (
        <Disclosure plain title={t("rules.diff.unchanged")}>
          <div className="space-y-3">
            {facts.length > 0 && <Facts items={facts.map((row): [string, ReactNode] => [row.name, row.before])} />}
            {same.some((row) => row.markdown) && <Body text={before.body!} />}
          </div>
        </Disclosure>
      )}
    </div>
  );
}
