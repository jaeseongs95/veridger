// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { WorkDetail, type WorkItem } from "@/pages/parts/work/detail";
import { CardFiles, RecordLink, Who } from "@/records/item/sections";
import type { Change, ItemPage } from "@/records/item/types";
import { Section } from "@/ui/layout";
import { Badge, Status } from "@/ui/status";
import { Evidence, Markdown, Time } from "@/ui/text";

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

function Cases({ cases }: { cases: Case[] }) {
  const { attachedFiles } = useProps<ItemPage>();
  return (
    <Section title={t("issue.cases")} count={cases.length}>
      <ul className="divide-y rounded-lg border bg-surface">
        {cases.map((one) => (
          <li key={`${one.by}${one.at}${one.observedAt}`} className="space-y-2 p-4">
            <Markdown text={one.observation} />
            <p className="flex flex-wrap gap-x-3 text-sm text-muted">
              <span>
                <Who id={one.by} at={one.at} className="max-w-48" /> · <Time at={one.observedAt} />
              </span>
              {one.evidence && <Evidence address={one.evidence} />}
            </p>
            <CardFiles attachmentId={one.attachmentId} files={one.attachmentId ? attachedFiles[one.attachmentId] : undefined} />
          </li>
        ))}
      </ul>
    </Section>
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
      extra={issue.cases.length > 0 && <Cases cases={issue.cases} />}
      links={[
        ...issue.tasks.map((task) => (
          <li key={task.task}>
            <RecordLink entity="task" id={task.task}>
              <Status state={task.state}>{label("taskState", task.state)}</Status>
            </RecordLink>
          </li>
        )),
        ...issue.specs.map((spec) => (
          <li key={spec}>
            <RecordLink entity="spec" id={spec} />
          </li>
        )),
        ...issue.relations.map((relation) => (
          <li key={`${relation.kind}${relation.other}`}>
            <RecordLink entity="issue" id={relation.other}>
              <span>{names.code("RELATION_KIND", relation.kind)}</span>
              <span className="text-muted">{label("relationEnd", relation.end)}</span>
            </RecordLink>
          </li>
        )),
      ]}
      changes={issue.recentChanges}
    />
  );
}
