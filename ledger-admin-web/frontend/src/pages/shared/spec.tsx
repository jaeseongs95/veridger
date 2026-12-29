// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { WorkDetail, type WorkItem } from "@/pages/parts/work/detail";
import { type SpecCase, SpecCases } from "@/pages/parts/work/spec-cases";
import { RecordLink } from "@/records/item/sections";
import type { Change, ItemPage } from "@/records/item/types";
import { Badge } from "@/ui/status";

interface Spec extends WorkItem {
  parentId: string | null;
  summary: string;
  acceptanceCriteria: string;
  priority: string | null;
  status: string;
  childSpecs: string[];
  tasks: string[];
  issues: string[];
  recentChanges: Change[];
  testCases: SpecCase[];
}

export default function SpecPage() {
  const { spec, testsCard } = useProps<ItemPage & { spec: Spec }>();
  const links = [
    ...spec.childSpecs.map((id) => ["spec", id] as const),
    ...spec.tasks.map((id) => ["task", id] as const),
    ...spec.issues.map((id) => ["issue", id] as const),
  ];
  return (
    <WorkDetail
      item={spec}
      kind="spec"
      list={t("specs.title")}
      badges={
        <>
          <Badge state={spec.status}>{label("specStatus", spec.status)}</Badge>
          {spec.priority !== null && <Badge state={spec.priority}>{spec.priority}</Badge>}
        </>
      }
      facts={[
        spec.priority !== null && [t("specs.priority"), spec.priority],
        spec.parentId !== null && [t("spec.parent"), <RecordLink key="parent" entity="spec" id={spec.parentId} />],
      ]}
      texts={[
        { title: t("spec.summary"), text: spec.summary },
        { title: t("spec.acceptanceCriteria"), text: spec.acceptanceCriteria },
      ]}
      extra={testsCard && <SpecCases cases={spec.testCases} />}
      links={links.map(([entity, id]) => (
        <li key={`${entity}${id}`}>
          <RecordLink entity={entity} id={id} />
        </li>
      ))}
      changes={spec.recentChanges}
    />
  );
}
