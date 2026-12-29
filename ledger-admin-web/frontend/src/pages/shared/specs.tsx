// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { NeedsProject } from "@/records/list";
import { type WorkFilters, WorkList, type WorkListProps, type WorkRow } from "@/pages/parts/work/list";
import { Status } from "@/ui/status";
import { None } from "@/ui/text";

interface Spec extends WorkRow {
  status: string;
  priority: string | null;
}

type Filters = WorkFilters & { status: string | null; priority: string | null };

function Specs() {
  const { filter, statuses } = useProps<WorkListProps<Spec, Filters> & { statuses: string[] }>();
  return (
    <WorkList<Spec, Filters>
      entity="spec"
      path="/specs"
      title={t("specs.title")}
      state={{ name: "status", label: t("common.status"), values: statuses, value: filter.status, of: (spec) => spec.status }}
      // a priority is free text: listing the ones in use would read every specification of the project, so it is typed, with the usual ones as the hint
      filters={[{ type: "text", name: "priority", label: t("specs.priority"), value: filter.priority, placeholder: t("specs.priority.placeholder") }]}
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
