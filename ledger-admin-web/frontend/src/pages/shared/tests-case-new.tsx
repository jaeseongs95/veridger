// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { X } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { localName } from "@/lib/labels";
import { href } from "@/lib/links";
import type { CodeValue, ProjectChoice, ProjectView } from "@/lib/types";
import { NoMatch } from "@/records/list";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Choice, Field, FieldGroup, Select } from "@/ui/field";
import { Form, LeaveButton, usePageForm } from "@/ui/form";
import { Disclosure } from "@/ui/layout";
import { DetailTexts, OptionalTexts, RequiredTexts } from "../parts/tests/case-fields";
import { TestsDisabled } from "../parts/tests/disabled";
import { TagPicker, useChoiceSearch } from "../parts/tests/tag-picker";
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
  const { sheet } = useKit();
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
  const search = useChoiceSearch(t("tests.cases.milestonesSearch"));
  // the milestones and the tags on the page are those of the chosen project until the person switches
  const switching = choice.selected !== null && project !== choice.selected;
  const chosen = activeMilestones.filter((one) => milestoneIds.includes(one.id));
  return (
    // the buttons of a long form stay at the bottom of the screen, on a phone above its navigation
    <Form
      form={form}
      save={t("tests.cases.addSubmit")}
      blocked={switching}
      extra={<LeaveButton then={() => router.get(href("/tests", { project: choice.selected }))} />}
      // what scrolls under the buttons fades out above them, so that no line of a hint is seen cut in half; what gets the focus
      // comes to rest above them, not under them
      className={cx(
        "[&_*]:scroll-mb-24 [&>div:last-child]:sticky [&>div:last-child]:z-10 [&>div:last-child]:border-t [&>div:last-child]:bg-canvas [&>div:last-child]:py-3 [&>div:last-child]:before:pointer-events-none [&>div:last-child]:before:absolute [&>div:last-child]:before:inset-x-0 [&>div:last-child]:before:bottom-full [&>div:last-child]:before:h-5 [&>div:last-child]:before:bg-linear-to-t [&>div:last-child]:before:from-canvas",
        sheet ? "[&>div:last-child]:bottom-[calc(3.5rem+1px+env(safe-area-inset-bottom))] max-[11.25em]:[&>div:last-child]:bottom-0" : "[&>div:last-child]:bottom-0",
      )}
    >
      <p className="text-sm text-muted">{t("tests.cases.requiredHelp")}</p>
      <Field label={t("common.project")} error={form.error("project")}>
        {(control) => (
          <Select
            {...control}
            {...form.bind("project")}
            required
            options={enabledProjects.map((one) => ({ value: one.id, label: one.displayName }))}
          />
        )}
      </Field>
      {switching && (
        <Button
          className="w-fit"
          onClick={() => router.get(href("/tests/new", { project }), {}, { preserveState: true, preserveScroll: true })}
        >
          {t("tests.cases.switchProject")}
        </Button>
      )}
      <Field label={t("tests.cases.kind")} error={form.error("kind")}>
        {(control) => (
          <Select
            {...control}
            {...form.bind("kind")}
            required
            options={caseKinds.map((one) => ({ value: one.code, label: localName(one.nameKo, one.nameEn, one.code) }))}
          />
        )}
      </Field>
      <RequiredTexts form={form} />
      <OptionalTexts form={form} priorities={priorities} />
      <TagPicker
        choices={tagChoices}
        chosen={form.data.tags}
        onChange={(tags) => form.set("tags", tags)}
        error={form.error("tags")}
        manageHref={href("/tests", { project: choice.selected, manageTags: true })}
      />
      <DetailTexts form={form} />
      {activeMilestones.length > 0 && (
        <FieldGroup
          className="min-w-0 grid-cols-[minmax(0,1fr)]"
          legend={t("tests.cases.includeMilestones")}
          hint={t("tests.cases.includeMilestoneHelp")}
          error={form.error("milestoneIds")}
        >
          {/* the chosen ones stand in sight; all of them open on request, so the page has no list that scrolls inside it until then */}
          {chosen.length > 0 && (
            <ul className="flex flex-wrap gap-2">
              {chosen.map((one) => (
                <li key={one.id} className="inline-flex items-center rounded-md bg-sunken pl-2.5 text-sm">
                  {one.name}
                  <Button
                    look="ghost"
                    icon={<X />}
                    label={t("tests.cases.unchoose", one.name)}
                    onClick={() =>
                      form.set(
                        "milestoneIds",
                        milestoneIds.filter((id) => id !== one.id),
                      )
                    }
                  />
                </li>
              ))}
            </ul>
          )}
          <Disclosure plain title={t("tests.cases.milestonesChoose")}>
            {activeMilestones.length > 10 && <div className="mb-3">{search.input}</div>}
            <div className="max-h-[50dvh] overflow-y-auto rounded-md border px-3 py-1">
              {!activeMilestones.some((one) => one.name.toLowerCase().includes(search.wanted)) && <NoMatch onReset={search.reset} />}
              {activeMilestones
                .filter((one) => one.name.toLowerCase().includes(search.wanted))
                .map((one) => (
                  <Choice
                    key={one.id}
                    name="milestoneIds"
                    label={one.name}
                    checked={milestoneIds.includes(one.id)}
                    onChange={(event) =>
                      form.set(
                        "milestoneIds",
                        event.target.checked ? [...milestoneIds, one.id] : milestoneIds.filter((id) => id !== one.id),
                      )
                    }
                  />
                ))}
            </div>
          </Disclosure>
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
