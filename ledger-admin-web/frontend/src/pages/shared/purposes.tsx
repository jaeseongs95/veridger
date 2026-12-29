// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { ProjectChoice, Refusal } from "@/lib/types";
import { NeedsProject } from "@/records/list";
import { Button } from "@/ui/button";
import { Notice } from "@/ui/status";
import { type ByMilestone, MilestoneFilter } from "../parts/tests/milestone-filter";
import type { PurposeCheck } from "../parts/tests/purpose-checks";
import { type Purpose, PurposeList } from "../parts/tests/purpose-list";
import { TestTabs } from "../parts/tests/tabs";

interface Props extends ByMilestone, Refusal {
  choice: ProjectChoice;
  purposes: Purpose[];
  checks: PurposeCheck[];
}

function Body() {
  const props = useProps<Props>();
  const { choice, milestone, milestoneListed } = props;
  return (
    <>
      {props.formErrorDetail && (
        <Notice tone="bad" alert actions={props.formOutdated && <Button onClick={() => location.reload()}>{t("ui.reload")}</Button>}>
          {props.formErrorDetail}
        </Notice>
      )}
      <MilestoneFilter
        path="/purposes"
        project={choice.selected}
        none={t("purposes.milestone.none")}
        label={t("purposes.milestone")}
        milestone={milestone}
        milestones={props.milestones}
        milestoneListed={milestoneListed}
      />
      <PurposeList purposes={props.purposes} checks={props.checks} />
    </>
  );
}

export default function PurposesPage() {
  const { choice } = useProps<Props>();
  const { Page } = useKit();
  return (
    <Page title={t("nav.purposes")} description={t("purposes.intro")} tabs={<TestTabs current="purposes" project={choice.selected} />}>
      <NeedsProject>
        <Body />
      </NeedsProject>
    </Page>
  );
}
