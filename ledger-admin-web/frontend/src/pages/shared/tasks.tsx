// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { NeedsProject } from "@/records/list";
import { type WorkFilters, WorkList, type WorkListProps, type WorkRow } from "@/pages/parts/work/list";

interface Task extends WorkRow {
  state: string;
}

type Filters = WorkFilters & { state: string[] | null };

function Tasks() {
  const { filter, states } = useProps<WorkListProps<Task, Filters> & { states: string[] }>();
  return (
    <WorkList<Task, Filters>
      entity="task"
      path="/tasks"
      title={t("tasks.title")}
      state={{ name: "state", label: t("common.state"), values: states, value: filter.state, of: (task) => task.state }}
    />
  );
}

export default function TasksPage() {
  const { Page } = useKit();
  return (
    <Page title={t("nav.tasks")}>
      <NeedsProject>
        <Tasks />
      </NeedsProject>
    </Page>
  );
}
