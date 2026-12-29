// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { localName } from "@/lib/labels";
import { href } from "@/lib/links";
import type { CodeValue, ProjectChoice, ProjectView } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import { Choice, Field, FieldGroup, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { DetailTexts, OptionalTexts, RequiredTexts } from "../parts/tests/case-fields";
import { TestsDisabled } from "../parts/tests/disabled";
import { TagPicker } from "../parts/tests/tag-picker";
import type { CaseTexts, TagChoice } from "../parts/tests/types";

type NewCase = CaseTexts & { project: string; kind: string; milestoneIds: string[] };

interface Props {
  choice: ProjectChoice;
  testsEnabled: boolean;
  enabledProjects: ProjectView[];
  activeMilestones: { id: string; name: string }[];
  caseKinds: CodeValue[];
  priorities: string[];
  tagChoices: TagChoice[];
  caseForm: Partial<Record<keyof NewCase, string | string[] | null>> & { operationKey: string };
}

const text = (value: string | string[] | null | undefined) => (typeof value === "string" ? value : "");
const list = (value: string | string[] | null | undefined) => (Array.isArray(value) ? value : []);

function NewCaseForm() {
  const { choice, enabledProjects, activeMilestones, caseKinds, priorities, tagChoices, caseForm } = useProps<Props>();
  const form = usePageForm<NewCase>(
    "/tests",
    {
      project: text(caseForm.project),
      kind: text(caseForm.kind),
      title: text(caseForm.title),
      summary: text(caseForm.summary),
      purpose: text(caseForm.purpose),
      preconditions: text(caseForm.preconditions),
      inputs: text(caseForm.inputs),
      steps: text(caseForm.steps),
      expectedResult: text(caseForm.expectedResult),
      postconditions: text(caseForm.postconditions),
      environment: text(caseForm.environment),
      priority: text(caseForm.priority),
      tags: list(caseForm.tags),
      milestoneIds: list(caseForm.milestoneIds),
    },
    {
      hidden: { operationKey: caseForm.operationKey },
      // what was chosen for another project before a switch is not sent
      send: (data) => ({
        ...data,
        tags: data.tags.filter((code) => tagChoices.some((tag) => tag.code === code)),
        milestoneIds: data.milestoneIds.filter((id) => activeMilestones.some((one) => one.id === id)),
      }),
    },
  );
  const { project, milestoneIds } = form.data;
  // the milestones and the tags on the page are those of the chosen project until the person switches
  const switching = choice.selected !== null && project !== choice.selected;
  return (
    <Form form={form} save={t("tests.cases.addSubmit")} blocked={switching} extra={<ButtonLink href={href("/tests", { project: choice.selected })}>{t("common.cancel")}</ButtonLink>}>
      <Field label={t("common.project")} error={form.error("project")}>
        {(control) => <Select {...control} {...form.bind("project")} required options={enabledProjects.map((one) => ({ value: one.id, label: one.displayName }))} />}
      </Field>
      {switching && (
        <Button className="w-fit" onClick={() => router.get(href("/tests/new", { project }), {}, { preserveState: true, preserveScroll: true })}>
          {t("tests.cases.switchProject")}
        </Button>
      )}
      <Field label={t("tests.cases.kind")} error={form.error("kind")}>
        {(control) => (
          <Select {...control} {...form.bind("kind")} required options={caseKinds.map((one) => ({ value: one.code, label: `${localName(one.nameKo, one.nameEn, one.code)} (${one.code})` }))} />
        )}
      </Field>
      <RequiredTexts form={form} />
      <OptionalTexts form={form} priorities={priorities} />
      <TagPicker choices={tagChoices} chosen={form.data.tags} onChange={(tags) => form.set("tags", tags)} error={form.error("tags")} manageHref={href("/tests", { project: choice.selected, manageTags: true })} />
      <DetailTexts form={form} />
      {activeMilestones.length > 0 && (
        <FieldGroup legend={t("tests.cases.includeMilestones")} hint={t("tests.cases.includeMilestoneHelp")}>
          <div className="max-h-60 overflow-y-auto rounded-md border px-3 py-1">
            {activeMilestones.map((one) => (
              <Choice
                key={one.id}
                name="milestoneIds"
                label={one.name}
                checked={milestoneIds.includes(one.id)}
                onChange={(event) => form.set("milestoneIds", event.target.checked ? [...milestoneIds, one.id] : milestoneIds.filter((id) => id !== one.id))}
              />
            ))}
          </div>
          {form.error("milestoneIds") && <p className="text-sm text-bad">{form.error("milestoneIds")}</p>}
        </FieldGroup>
      )}
    </Form>
  );
}

export default function NewTestCasePage() {
  const { choice, testsEnabled } = useProps<Props>();
  const { Page } = useKit();
  return (
    <Page title={t("tests.cases.add")} back={{ href: href("/tests", { project: choice.selected }), label: t("nav.tests") }}>
      {testsEnabled ? <NewCaseForm /> : <TestsDisabled />}
    </Page>
  );
}
