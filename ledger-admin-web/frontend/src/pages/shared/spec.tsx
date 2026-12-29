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
      summary={{ title: t("spec.summary"), text: spec.summary }}
      texts={[
        { title: t("spec.acceptanceCriteria"), text: spec.acceptanceCriteria },
      ]}
      parts={[testsCard && { key: "cases", title: t("spec.testCases.short"), count: spec.testCases.length, content: <SpecCases cases={spec.testCases} /> }]}
      links={[
        { title: t("spec.children"), items: spec.childSpecs.map((id) => ({ entity: "spec", id })) },
        { title: t("nav.tasks"), items: spec.tasks.map((id) => ({ entity: "task", id })) },
        { title: t("nav.issues"), items: spec.issues.map((id) => ({ entity: "issue", id })) },
      ]}
      changes={spec.recentChanges}
    />
  );
}
