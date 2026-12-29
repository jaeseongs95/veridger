// SPDX-License-Identifier: AGPL-3.0-or-later
// What only a project has: who has read its rules, and the issues about breaking them.
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import { Empty, Section } from "@/ui/layout";
import { Names, useFew } from "@/ui/more";
import { Status } from "@/ui/status";
import { Code, TextLink, Time } from "@/ui/text";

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

export function Acknowledgements({ acks, rulesRev }: { acks: Ack[]; rulesRev: number }) {
  const { Records } = useKit();
  const names = useNames();
  const session = (ack: Ack) => names.session(ack.authorId, ack.ackedAt);
  const state = (ack: Ack) => <Status tone={ack.behind ? "warn" : "good"}>{t(ack.behind ? "rules.acks.behind" : "rules.acks.upToDate")}</Status>;
  return (
    <Section title={t("rules.acks.title")} count={acks.length} description={t("rules.acks.currentRev", rulesRev)}>
      <Records
        name="rule-acks"
        label={t("rules.acks.title")}
        rows={acks}
        rowKey={(ack) => ack.authorId}
        columns={[
          { key: "session", header: t("grants.author"), main: true, cell: session },
          { key: "status", header: t("common.status"), cell: state },
          { key: "rev", header: t("rules.acks.rev"), align: "end", cell: (ack) => ack.revNo },
          { key: "at", header: t("rules.acks.at"), cell: (ack) => <Time at={ack.ackedAt} /> },
        ]}
        item={(ack) => ({ title: session(ack), status: state(ack), facts: [`${t("rules.acks.rev")} ${ack.revNo}`, <Time key="at" at={ack.ackedAt} />] })}
        empty={<Empty title={t("rules.acks.empty")} />}
      />
    </Section>
  );
}

export function Violations({ violations }: { violations: Violation[] }) {
  const { Records } = useKit();
  const { shown, more } = useFew(violations, 20, 50);
  const issues = (violation: Violation) => (
    <Names
      first={3}
      items={violation.issueIds.map((id) => (
        <TextLink key={id} href={`/issues/${encodeURIComponent(id)}`}>
          {id}
        </TextLink>
      ))}
    />
  );
  return (
    <Section title={t("rules.violations.title")} count={violations.length}>
      <Records
        name="rule-violations"
        paged
        label={t("rules.violations.title")}
        rows={shown}
        rowKey={(violation) => violation.ruleId}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: (violation) => <span title={violation.title} className="block truncate touch:contents touch:whitespace-normal">{violation.title}</span> },
          { key: "id", header: t("col.id"), cell: (violation) => <Code className="text-muted">{violation.ruleId}</Code> },
          { key: "count", header: t("rules.violations.count"), wideOnly: true, align: "end", cell: (violation) => violation.issueIds.length },
          { key: "issues", header: t("nav.issues"), cell: (violation) => <div className="min-w-64 @max-xl:min-w-0">{issues(violation)}</div> },
        ]}
        item={(violation) => ({
          title: violation.title,
          subtitle: violation.ruleId,
          facts: [`${t("rules.violations.count")}: ${violation.issueIds.length}`, issues(violation)],
        })}
        empty={<Empty title={t("rules.violations.empty")} />}
      />
      {more}
    </Section>
  );
}
