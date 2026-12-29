// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { href } from "@/lib/links";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { DetailTexts, OptionalTexts, RequiredTexts } from "./case-fields";
import { TagPicker } from "./tag-picker";
import type { CaseItem, CaseTexts, TagChoice } from "./types";

export interface EditValues extends Partial<Record<Exclude<keyof CaseTexts, "tags">, string | null>> {
  projectId: string;
  expectedVersion: number;
  operationKey: string;
  tags: string[] | null;
  state: string | null;
  reason: string | null;
}

interface Props {
  testCase: CaseItem;
  editForm: EditValues;
  tagChoices: TagChoice[];
  priorities: string[];
}

const action = (id: string) => `/tests/${encodeURIComponent(id)}/edit`;

export function EditCaseForm({ onSaved }: { onSaved: () => void }) {
  const { testCase, editForm, tagChoices, priorities } = useProps<Props>();
  const form = usePageForm<CaseTexts & { reason: string }>(
    action(testCase.id),
    {
      title: editForm.title ?? "",
      summary: editForm.summary ?? "",
      purpose: editForm.purpose ?? "",
      preconditions: editForm.preconditions ?? "",
      inputs: editForm.inputs ?? "",
      steps: editForm.steps ?? "",
      expectedResult: editForm.expectedResult ?? "",
      postconditions: editForm.postconditions ?? "",
      environment: editForm.environment ?? "",
      priority: editForm.priority ?? "",
      tags: editForm.tags ?? [],
      reason: editForm.reason ?? "",
    },
    { onSaved, hidden: { projectId: editForm.projectId, expectedVersion: editForm.expectedVersion, operationKey: editForm.operationKey, state: editForm.state ?? testCase.state } },
  );
  return (
    <Form form={form} save={t("common.save")}>
      <RequiredTexts form={form} />
      <OptionalTexts form={form} priorities={priorities} />
      <DetailTexts form={form} />
      <TagPicker
        choices={tagChoices}
        chosen={form.data.tags}
        onChange={(tags) => form.set("tags", tags)}
        error={form.error("tags")}
        manageHref={href("/tests", { project: testCase.projectId, manageTags: true })}
      />
      <Field label={t("history.reason")} hint={t("tests.cases.reasonHelp")} error={form.error("reason")} optional>
        {(control) => <Input {...control} {...form.bind("reason")} maxLength={1000} />}
      </Field>
    </Form>
  );
}

/**
 * Retires a case or brings it back. The server clears an optional field that does not arrive, so every value of the case is sent
 * along unchanged.
 */
export function CaseStateForm({ state, onSaved }: { state: "ACTIVE" | "RETIRED"; onSaved: () => void }) {
  const { testCase, editForm, tagChoices } = useProps<Props>();
  const retiring = state === "RETIRED";
  const form = usePageForm(
    action(testCase.id),
    { reason: "" },
    {
      onSaved,
      hidden: {
        projectId: testCase.projectId,
        expectedVersion: testCase.version,
        operationKey: editForm.operationKey,
        state,
        title: testCase.title,
        summary: testCase.summary ?? "",
        purpose: testCase.purpose,
        preconditions: testCase.preconditions ?? "",
        inputs: testCase.inputs ?? "",
        steps: testCase.steps ?? "",
        expectedResult: testCase.expectedResult ?? "",
        postconditions: testCase.postconditions ?? "",
        environment: testCase.environment ?? "",
        priority: testCase.priority ?? "",
        tags: tagChoices.filter((tag) => testCase.tags.includes(tag.name)).map((tag) => tag.code),
      },
    },
  );
  return (
    <Form form={form} save={t(retiring ? "tests.case.retire" : "tests.case.restore")} look={retiring ? "danger" : "primary"}>
      {/* the mark of an optional field would change the name of the input, so its hint says that it may stay empty */}
      <Field label={t("history.reason")} hint={t("tests.case.reasonHelp")} error={form.error("reason") ?? form.error("state")}>
        {(control) => <Input {...control} {...form.bind("reason")} maxLength={1000} />}
      </Field>
    </Form>
  );
}
