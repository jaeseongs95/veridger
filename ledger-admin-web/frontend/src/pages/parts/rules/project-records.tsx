// SPDX-License-Identifier: AGPL-3.0-or-later
// What only a project has: who has read its rules, and the issues about breaking them.
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { Dialog } from "@/ui/dialog";
import { Disclosure, Empty, Section } from "@/ui/layout";
import { PageRows, PART_ROWS } from "@/ui/more";
import { Status } from "@/ui/status";
import { Code, TextLink, Time, useLinkLook } from "@/ui/text";
import { useNarrow } from "./narrow";
import { PhoneTitle, RuleContent } from "./text";
import type { Rule } from "./types";

export interface Ack {
  authorId: string;
  revNo: number;
  ackedAt: string;
  behind: boolean;
}

export interface Violation {
  ruleId: string;
  title: string;
  issueIds: string[];
}

/** The title and the state of an issue that names a broken rule, by its id. */
export type ViolationIssues = Record<string, { title: string; status: string }>;

export function Acknowledgements({ acks, rulesRev }: { acks: Ack[]; rulesRev: number }) {
  const { Records } = useKit();
  const names = useNames();
  const session = (ack: Ack) => names.session(ack.authorId, ack.ackedAt);
  const state = (ack: Ack) => <Status tone={ack.behind ? "warn" : "good"}>{t(ack.behind ? "rules.acks.behind" : "rules.acks.upToDate")}</Status>;
  // the latest acknowledgement first, as the head of the column tells
  const latest = acks.toSorted((a, b) => Date.parse(b.ackedAt) - Date.parse(a.ackedAt));
  const narrow = useNarrow(latest, session, {
    label: t("common.status"),
    options: [
      { value: "behind", label: t("rules.acks.behind") },
      { value: "current", label: t("rules.acks.upToDate") },
    ],
    of: (ack) => (ack.behind ? "behind" : "current"),
  }, t("rules.acks.search"));
  return (
    // the tab of the page names the list and the head of the page tells the current revision
    <Section quiet title={t("rules.acks.title")} description={t("rules.acks.revHelp", rulesRev)}>
      {narrow.bar}
      <Records
        key={narrow.key}
        name="rule-acks"
        label={t("rules.acks.title")}
        rows={narrow.shown}
        rowKey={(ack) => ack.authorId}
        columns={[
          { key: "session", header: t("grants.author"), main: true, cell: session },
          { key: "status", header: t("common.status"), essential: true, cell: state },
          { key: "rev", header: t("rules.acks.rev"), align: "end", cell: (ack) => ack.revNo },
          { key: "at", header: t("rules.acks.atSorted"), essential: true, cell: (ack) => <Time at={ack.ackedAt} /> },
        ]}
        item={(ack) => ({ title: session(ack), status: state(ack), facts: [t("rules.acks.revShort", ack.revNo), <Time key="at" at={ack.ackedAt} />] })}
        empty={narrow.none ?? <Empty title={t("rules.acks.empty")} />}
      />
    </Section>
  );
}

/** How many issues a cell names, by their state and title; the others are read in the popup of the rule. */
const NAMED = 1;

function IssuesOfRule({ ids, issues }: { ids: string[]; issues: ViolationIssues }) {
  const { Records } = useKit();
  const title = (id: string) => issues[id]?.title ?? id;
  const state = (id: string) => {
    const status = issues[id]?.status;
    return status ? <Status state={status}>{label("issueStatus", status)}</Status> : null;
  };
  return (
    <Records
      name="rule-violation-issues"
      label={t("nav.issues")}
      rows={ids}
      rowKey={(id) => id}
      href={(id) => `/issues/${encodeURIComponent(id)}`}
      columns={[
        { key: "id", header: t("col.id"), cell: (id) => <Code className="text-muted">{id}</Code> },
        { key: "title", header: t("col.title"), main: true, cell: title },
        { key: "status", header: t("common.status"), essential: true, cell: state },
      ]}
      item={(id) => ({ title: title(id), subtitle: id, status: state(id) })}
      empty={null}
    />
  );
}

export function Violations({ violations, issues = {}, rules }: { violations: Violation[]; issues: ViolationIssues; rules: Rule[] }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<string | null>(null);
  // the rules that are broken most stand first
  const sorted = violations.toSorted((a, b) => b.issueIds.length - a.issueIds.length);
  const narrow = useNarrow(sorted, (violation) => `${violation.ruleId} ${violation.title}`);
  const total = new Set(violations.flatMap((violation) => violation.issueIds)).size;
  const chosen = violations.find((violation) => violation.ruleId === opened);
  // a retired rule has no text in effect
  const rule = rules.find((one) => one.ruleId === opened);
  const link = useLinkLook();
  const named = (violation: Violation) => (
    <span className="inline-flex items-center gap-x-3">
      {violation.issueIds.slice(0, NAMED).map((id) => {
        const issue = issues[id];
        return (
          <span key={id} title={issue ? `${id} · ${issue.title}` : id} className="inline-flex items-center gap-x-2">
            {issue && <Status state={issue.status}>{label("issueStatus", issue.status)}</Status>}
            <TextLink href={`/issues/${encodeURIComponent(id)}`} className="inline-block max-w-48 truncate align-bottom">
              {issue?.title ?? id}
            </TextLink>
          </span>
        );
      })}
      {violation.issueIds.length > NAMED && (
        <button type="button" aria-haspopup="dialog" className={link} onClick={() => setOpened(violation.ruleId)}>
          {t("rules.violations.others", violation.issueIds.length - NAMED)}
        </button>
      )}
    </span>
  );
  return (
    <Section title={t("rules.violations.title")} description={violations.length > 0 ? t("rules.violations.summary", violations.length, total) : undefined}>
      {narrow.bar}
      <Records
        key={narrow.key}
        name="rule-violations"
        label={t("rules.violations.title")}
        rows={narrow.shown}
        rowKey={(violation) => violation.ruleId}
        onOpen={(violation) => setOpened(violation.ruleId)}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: (violation) => <span title={violation.title}>{violation.title}</span> },
          { key: "id", header: t("col.id"), cell: (violation) => <Code className="text-muted">{violation.ruleId}</Code> },
          { key: "count", header: t("rules.violations.countSorted"), align: "end", essential: true, cell: (violation) => violation.issueIds.length },
          { key: "issues", header: t("nav.issues"), wideOnly: true, cell: named },
        ]}
        item={(violation) => ({
          title: <PhoneTitle>{violation.title}</PhoneTitle>,
          subtitle: violation.ruleId,
          facts: [`${t("rules.violations.count")}: ${violation.issueIds.length}`],
        })}
        empty={narrow.none ?? <Empty title={t("rules.violations.empty")} />}
      />
      <Dialog open={!!chosen} onClose={() => setOpened(null)} title={chosen?.title ?? ""} description={chosen && `${chosen.ruleId} · ${t("rules.violations.linked", chosen.issueIds.length)}`} side wide>
        {chosen && (
          <div className="space-y-4">
            {rule && (
              <Disclosure plain title={t("rules.violations.ruleText")}>
                <RuleContent rule={rule} bare />
              </Disclosure>
            )}
            {/* a popup stays within about a screen */}
            <PageRows value={PART_ROWS}>
              <IssuesOfRule ids={chosen.issueIds} issues={issues} />
            </PageRows>
          </div>
        )}
      </Dialog>
    </Section>
  );
}
