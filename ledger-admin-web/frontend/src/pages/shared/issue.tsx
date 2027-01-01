// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { WorkDetail, type WorkItem } from "@/pages/parts/work/detail";
import { RecordLink, Who } from "@/records/item/references";
import { CardFiles } from "@/records/item/sections";
import type { Change, ItemPage } from "@/records/item/types";
import { Dialog } from "@/ui/dialog";
import { Facts } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Markdown } from "@/ui/markdown";
import { Evidence, Time } from "@/ui/text";

interface Case {
  observation: string;
  by: string;
  at: string;
  observedAt: string;
  evidence: string | null;
  attachmentId: string | null;
}

interface Issue extends WorkItem {
  category: string;
  severity: string;
  status: string;
  mergedInto: string | null;
  symptom: string | null;
  rootCause: string | null;
  tasks: { task: string; state: string }[];
  specs: string[];
  cases: Case[];
  relations: { kind: string; other: string; end: string }[];
  recentChanges: Change[];
}

/** What was seen of the issue, the latest first; one opens in a popup. */
function Cases({ cases }: { cases: Case[] }) {
  const { attachedFiles } = useProps<ItemPage>();
  const { Records } = useKit();
  const [open, setOpen] = useState<Case | null>(null);
  // a row is plain text: the signs of Markdown at the start of the line and around words are left out
  const firstLine = (one: Case) =>
    one.observation
      .trim()
      .split("\n", 1)[0]!
      .replace(/^(?:#{1,6}|>|[-*+]|\d+\.)\s+/, "")
      .replace(/\[([^[\]]*)]\([^()]*\)/g, "$1")
      .replace(/\*\*|__|~~|`/g, "");
  return (
    <>
      <Records
        name="issue-cases"
        label={t("issue.cases")}
        rows={cases.toReversed()}
        rowKey={(one) => `${one.by}${one.at}${one.observedAt}`}
        onOpen={setOpen}
        columns={[
          { key: "observation", header: t("issue.case.observation"), main: true, cell: firstLine },
          { key: "observed", header: t("issue.case.observedAt"), essential: true, cell: (one) => <Time at={one.observedAt} className="text-muted" /> },
          { key: "by", header: t("deliverables.by"), desktopOnly: true, cell: (one) => <Who id={one.by} at={one.at} className="max-w-40" /> },
        ]}
        item={(one) => ({ title: firstLine(one), facts: [<Time key="at" at={one.observedAt} />, <Who key="by" id={one.by} at={one.at} />] })}
        empty={null}
      />
      <Dialog open={open !== null} onClose={() => setOpen(null)} title={t("issue.case")} wide>
        {open && (
          <div className="space-y-4">
            <Markdown text={open.observation} />
            <Facts
              items={[
                [t("issue.case.observedAt"), <Time key="observed" at={open.observedAt} full />],
                [t("deliverables.by"), <Who key="by" id={open.by} at={open.at} />],
                open.evidence !== null && [t("issue.case.evidence"), <Evidence key="evidence" address={open.evidence} />],
              ]}
            />
            <CardFiles attachmentId={open.attachmentId} files={open.attachmentId ? attachedFiles[open.attachmentId] : undefined} />
          </div>
        )}
      </Dialog>
    </>
  );
}

export default function IssuePage() {
  const { issue } = useProps<ItemPage & { issue: Issue }>();
  const names = useNames();
  return (
    <WorkDetail
      item={issue}
      kind="issue"
      list={t("issues.title")}
      badges={
        <>
          <Badge state={issue.status}>{label("issueStatus", issue.status)}</Badge>
          <Badge tone={issue.severity === "P1" ? "bad" : "neutral"}>{names.code("ISSUE_SEVERITY", issue.severity)}</Badge>
        </>
      }
      facts={[
        [t("common.category"), names.code("ISSUE_CATEGORY", issue.category)],
        issue.mergedInto !== null && [t("issue.mergedInto"), <RecordLink key="merged" entity="issue" id={issue.mergedInto} />],
      ]}
      texts={[
        { title: t("issue.symptom"), text: issue.symptom },
        { title: t("issue.rootCause"), text: issue.rootCause },
      ]}
      parts={[issue.cases.length > 0 && { key: "cases", title: t("issue.cases"), count: issue.cases.length, content: <Cases cases={issue.cases} /> }]}
      links={[
        { title: t("nav.tasks"), items: issue.tasks.map(({ task }) => ({ entity: "task", id: task })) },
        { title: t("nav.specs"), items: issue.specs.map((id) => ({ entity: "spec", id })) },
        ...[...new Set(issue.relations.map((relation) => relation.kind))].map((kind) => ({
          title: names.code("RELATION_KIND", kind),
          items: issue.relations
            .filter((relation) => relation.kind === kind)
            .map((relation) => ({ entity: "issue", id: relation.other, note: <span className="text-muted">{label("relationEnd", relation.end)}</span> })),
        })),
      ]}
      changes={issue.recentChanges}
    />
  );
}
