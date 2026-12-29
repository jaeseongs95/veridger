// SPDX-License-Identifier: AGPL-3.0-or-later
// The one filter of the coverage and of the purposes: which milestone the page reads.
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { Notice } from "@/ui/status";

export interface ByMilestone {
  milestone: string | null;
  milestones: string[];
  milestoneListed: boolean;
}

export function MilestoneFilter({ path, project, none, label, milestone, milestones, milestoneListed }: ByMilestone & { path: string; project: string | null; none: string; label: string }) {
  const { Filters } = useKit();
  // a milestone of the address that the project does not have stays visible, because the page is about it
  const names = milestone && !milestoneListed ? [milestone, ...milestones] : milestones;
  return (
    <>
      <Filters
        path={path}
        keep={{ project }}
        filters={[{ type: "select", name: "milestone", label, value: milestone, options: [{ value: "", label: none }, ...names.map((name) => ({ value: name, label: name }))] }]}
      />
      {!milestoneListed && <Notice tone="warn">{t("milestones.notInProject", milestone)}</Notice>}
    </>
  );
}
