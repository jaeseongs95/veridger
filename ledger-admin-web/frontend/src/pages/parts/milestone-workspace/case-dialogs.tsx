// SPDX-License-Identifier: AGPL-3.0-or-later
// Many test cases at once into the milestone: every active one, or those of another milestone.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Dialog } from "@/ui/dialog";
import { Field, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import type { WorkspaceProps } from "./types";

export function LinkAllDialog({ onClose }: { onClose: () => void }) {
  const { milestone, shownParameters, linkCasesKey = "" } = useProps<WorkspaceProps>();
  const form = usePageForm("/milestones/workspace/cases/link-all", {}, { hidden: { ...shownParameters, operationKey: linkCasesKey }, onSaved: onClose });
  return (
    <Dialog open onClose={onClose} title={t("milestones.tests.linkAll")} description={t("milestones.tests.linkAllConfirm", milestone.name)}>
      <Form form={form} save={t("milestones.tests.linkAllSubmit")} />
    </Dialog>
  );
}

export function CarryOverDialog({ onClose }: { onClose: () => void }) {
  const { milestone, shownParameters, carryOverKey = "", caseSources = [] } = useProps<WorkspaceProps>();
  const form = usePageForm(
    "/milestones/workspace/cases/carry-over",
    { fromMilestoneId: caseSources[0]?.id ?? "" },
    { hidden: { ...shownParameters, operationKey: carryOverKey }, onSaved: onClose },
  );
  return (
    <Dialog open onClose={onClose} title={t("milestones.tests.carryOver")} description={t("milestones.tests.carryOverConfirm", milestone.name)}>
      <Form form={form} save={t("milestones.tests.carryOverSubmit")}>
        <Field label={t("milestones.tests.source")} error={form.error("fromMilestoneId")}>
          {(control) => <Select {...control} {...form.bind("fromMilestoneId")} required options={caseSources.map((m) => ({ value: m.id, label: m.name }))} />}
        </Field>
      </Form>
    </Dialog>
  );
}
