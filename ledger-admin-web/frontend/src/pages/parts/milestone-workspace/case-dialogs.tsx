// SPDX-License-Identifier: AGPL-3.0-or-later
// Many test cases at once into the milestone: every active one, or those of another milestone.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Dialog } from "@/ui/dialog";
import { Field, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import type { WorkspaceProps } from "./types";

/** What the new links do to closing: a case counts as not met until a run published after its link passes it. */
function Effect() {
  const { tests } = useProps<WorkspaceProps>();
  return <p className="text-sm text-muted">{t(tests.gateEnabled ? "milestones.tests.addsBlock" : "milestones.tests.addsNoBlock")}</p>;
}

export function LinkAllDialog({ onClose }: { onClose: () => void }) {
  const { milestone, shownParameters, linkCasesKey = "", linkableCases } = useProps<WorkspaceProps>();
  const form = usePageForm("/milestones/workspace/cases/link-all", {}, { hidden: { ...shownParameters, operationKey: linkCasesKey }, onSaved: onClose });
  return (
    <Dialog open onClose={onClose} title={t("milestones.tests.linkAllTitle")} description={t("milestones.tests.linkAllConfirm", milestone.name)}>
      <Form form={form} save={t("milestones.tests.linkAllSubmit")} blocked={linkableCases === 0}>
        {linkableCases !== undefined && <p className="font-medium">{t("milestones.tests.adds", linkableCases)}</p>}
        <Effect />
      </Form>
    </Dialog>
  );
}

export function CarryOverDialog({ onClose }: { onClose: () => void }) {
  const { milestone, shownParameters, carryOverKey = "", caseSources = [], carryOverCounts } = useProps<WorkspaceProps>();
  const form = usePageForm(
    "/milestones/workspace/cases/carry-over",
    // the newest milestone that has something to bring in is chosen first
    { fromMilestoneId: (caseSources.find((m) => carryOverCounts?.[m.id]) ?? caseSources[0])?.id ?? "" },
    { hidden: { ...shownParameters, operationKey: carryOverKey }, onSaved: onClose },
  );
  return (
    <Dialog open onClose={onClose} title={t("milestones.tests.carryOverTitle")} description={t("milestones.tests.carryOverConfirm", milestone.name)}>
      <Form form={form} save={t("milestones.tests.carryOverSubmit")} blocked={!!carryOverCounts && !carryOverCounts[form.data.fromMilestoneId]}>
        <Field label={t("milestones.tests.source")} error={form.error("fromMilestoneId")}>
          {(control) => <Select {...control} {...form.bind("fromMilestoneId")} required options={caseSources.map((m) => ({ value: m.id, label: carryOverCounts ? `${m.name} (${t("milestones.tests.sourceAdds", carryOverCounts[m.id] ?? 0)})` : m.name }))} />}
        </Field>
        {carryOverCounts && <p className="font-medium">{t("milestones.tests.adds", carryOverCounts[form.data.fromMilestoneId] ?? 0)}</p>}
        <Effect />
      </Form>
    </Dialog>
  );
}
