// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { choicesOf, NeedsProject } from "@/records/list";
import { type WorkFilters, WorkList, type WorkListProps, type WorkRow } from "@/pages/parts/work/list";
import { Status } from "@/ui/status";
import { None } from "@/ui/text";

interface Spec extends WorkRow {
  status: string;
  priority: string | null;
}

type Filters = WorkFilters & { status: string[] | null; priority: string[] | null };

function Specs() {
  // no priorities where the list is not read, such as for a milestone that the project does not have
  const { filter, statuses, priorities = [] } = useProps<WorkListProps<Spec, Filters> & { statuses: string[]; priorities?: string[] }>();
  return (
    <WorkList<Spec, Filters>
      entity="spec"
      path="/specs"
      title={t("specs.title")}
      state={{ name: "status", label: t("common.status"), values: statuses, value: filter.status, of: (spec) => spec.status }}
      // a priority is free text, so the choices are the ones that the specifications of the project have
      filters={[{ type: "select", name: "priority", multiple: true, label: t("specs.priority"), value: filter.priority, options: choicesOf(priorities, filter.priority) }]}
      columns={[{ key: "priority", header: t("specs.priority"), cell: (spec) => (spec.priority ? <Status state={spec.priority}>{spec.priority}</Status> : <None />) }]}
      facts={(spec) => spec.priority && `${t("specs.priority")} ${spec.priority}`}
    />
  );
}

export default function SpecsPage() {
  const { Page } = useKit();
  return (
    <Page title={t("nav.specs")}>
      <NeedsProject>
        <Specs />
      </NeedsProject>
    </Page>
  );
}
