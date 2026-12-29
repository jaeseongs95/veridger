// SPDX-License-Identifier: AGPL-3.0-or-later
// A new issue, specification or task in the milestone.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName } from "@/lib/labels";
import type { CodeValue } from "@/lib/types";
import { Dialog } from "@/ui/dialog";
import { Field, Input, Select, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import type { WorkspaceProps } from "./types";

const TEXTS: Record<string, { name: string; key: string; required: boolean }[]> = {
  issue: [
    { name: "symptom", key: "milestones.symptom", required: true },
    { name: "rootCause", key: "milestones.rootCause", required: true },
  ],
  spec: [
    { name: "summary", key: "milestones.summary", required: false },
    { name: "acceptanceCriteria", key: "milestones.acceptance", required: false },
  ],
  task: [
    { name: "purpose", key: "milestones.purpose", required: true },
    { name: "successCondition", key: "milestones.successCondition", required: true },
  ],
};

export function ItemDialog({ onClose }: { onClose: () => void }) {
  const { kind, shownParameters, operationKey, categories = [], severities = [] } = useProps<WorkspaceProps>();
  const texts = TEXTS[kind] ?? [];
  const chosen: Record<string, string> = kind === "issue" ? { category: "", severity: "" } : {};
  const form = usePageForm<Record<string, string>>(
    "/milestones/workspace/items",
    { title: "", ...chosen, ...Object.fromEntries(texts.map((text) => [text.name, ""])), reason: "" },
    { hidden: { ...shownParameters, operationKey }, onSaved: onClose },
  );
  const options = (codes: CodeValue[]) => [{ value: "", label: t("milestones.choose") }, ...codes.map((code) => ({ value: code.code, label: localName(code.nameKo, code.nameEn, code.code) }))];
  const title = t("milestones.createItem", label("entity", kind));
  return (
    <Dialog open onClose={onClose} title={title}>
      <Form form={form} save={title}>
        <Field label={t("col.title")} error={form.error("title")}>
          {(control) => <Input {...control} {...form.bind("title")} required maxLength={300} />}
        </Field>
        {kind === "issue" && (
          // two short choices stand side by side on a phone too, so that the sheet holds the whole form
          <div className="grid grid-cols-2 gap-3 sm:gap-5">
            <Field label={t("common.category")} error={form.error("category")} hint={categories.length === 0 ? t("milestones.categoryRequired") : undefined}>
              {(control) => <Select {...control} {...form.bind("category")} required options={options(categories)} />}
            </Field>
            <Field label={t("common.severity")} error={form.error("severity")}>
              {(control) => <Select {...control} {...form.bind("severity")} required options={options(severities)} />}
            </Field>
          </div>
        )}
        {texts.map((text) => (
          <Field key={text.name} label={t(text.key)} error={form.error(text.name)} optional={!text.required}>
            {(control) => <Textarea {...control} {...form.bind(text.name)} required={text.required} maxLength={20000} rows={3} />}
          </Field>
        ))}
        <Field label={t("milestones.reason")} error={form.error("reason")}>
          {(control) => <Textarea {...control} {...form.bind("reason")} required maxLength={1000} rows={2} />}
        </Field>
      </Form>
    </Dialog>
  );
}
