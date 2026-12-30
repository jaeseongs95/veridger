// SPDX-License-Identifier: AGPL-3.0-or-later
// The name of a shared set and whether every project follows it.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Field, Input, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Facts } from "@/ui/layout";
import { ReauthBefore, ReauthToken } from "./reauth";
import { type Space, type WorkProps } from "./types";

export interface SetProps extends WorkProps {
  ruleSet: { setCode: string; name: string; state: string; allProjects: boolean; version: number; latestRevNo: number | null };
  renameSetForm: { name: string; shown: string };
  linkedProjects: string[];
  togglePreview?: { projects: { projectId: string }[] };
  toggleReason?: string | null;
  settingsRefused?: boolean;
}

export function RenameForm({ space, onSaved }: { space: Space; onSaved: () => void }) {
  const { renameSetForm, limits } = useProps<SetProps>();
  const form = usePageForm(`${space.path}/rename`, { name: renameSetForm.name }, { onSaved, hidden: { shown: renameSetForm.shown } });
  return (
    <Form form={form} save={t("rules.sets.renameBtn")}>
      <Field label={t("rules.sets.name")} error={form.error("setName")}>
        {(control) => <Input {...control} {...form.bind("name")} required maxLength={limits.ruleSetName} />}
      </Field>
    </Form>
  );
}

export function ToggleForm({ space, onSaved }: { space: Space; onSaved: () => void }) {
  const { ruleSet, togglePreview, toggleReason, projectNames } = useProps<SetProps>();
  // a set that was never published changes no project, so no sign-in is asked for
  const reauth = ruleSet.latestRevNo !== null;
  const form = usePageForm(
    `${space.path}/all-projects`,
    { reason: toggleReason ?? "", reauthToken: "" },
    { onSaved, hidden: { allProjects: !ruleSet.allProjects, version: ruleSet.version } },
  );
  const projects = togglePreview?.projects ?? [];
  return (
    <div className="space-y-5">
      <Facts items={[[t("rules.publish.affectedCount"), projects.length]]} />
      {projects.length > 0 && <p className="break-words text-muted">{projects.map((project) => projectNames[project.projectId] ?? project.projectId).join(", ")}</p>}
      <ReauthBefore required={reauth} />
      <Form form={form} save={t(ruleSet.allProjects ? "rules.sets.disableGlobalBtn" : "rules.sets.enableGlobalBtn")} look="danger">
        <ReauthToken required={reauth} bind={form.bind("reauthToken")} error={form.error("reauthToken")} />
        <Field label={t("history.reason")} hint={t("form.error.MUST_BE_CHARS_RANGE", "10", "1000")} error={form.error("toggleReason")}>
          {(control) => <Textarea {...control} {...form.bind("reason")} required rows={2} minLength={10} maxLength={1000} />}
        </Field>
      </Form>
    </div>
  );
}
