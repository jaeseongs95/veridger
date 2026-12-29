// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { WorkDetail, type WorkItem } from "@/pages/parts/work/detail";
import { RecordLink } from "@/records/item/sections";
import type { Change, ItemPage } from "@/records/item/types";
import { Badge } from "@/ui/status";

interface Task extends WorkItem {
  purpose: string;
  successCondition: string;
  state: string;
  issues: string[];
  specs: string[];
}

export default function TaskPage() {
  const { task, recentChanges } = useProps<ItemPage & { task: Task; recentChanges: Change[] }>();
  const links = [...task.issues.map((id) => ["issue", id] as const), ...task.specs.map((id) => ["spec", id] as const)];
  return (
    <WorkDetail
      item={task}
      kind="task"
      list={t("tasks.title")}
      badges={<Badge state={task.state}>{label("taskState", task.state)}</Badge>}
      actions={[{ label: t("nav.issues"), href: href("/issues", { project: task.projectId, taskId: task.id }) }]}
      texts={[
        { title: t("task.purpose"), text: task.purpose },
        { title: t("task.successCondition"), text: task.successCondition },
      ]}
      links={links.map(([entity, id]) => (
        <li key={`${entity}${id}`}>
          <RecordLink entity={entity} id={id} />
        </li>
      ))}
      changes={recentChanges}
    />
  );
}
