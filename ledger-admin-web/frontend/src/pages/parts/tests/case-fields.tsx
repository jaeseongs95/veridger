// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ChangeEvent } from "react";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Field, Input, Select, Textarea } from "@/ui/field";
import { Disclosure } from "@/ui/layout";
import type { CaseTexts } from "./types";

type TextName = Exclude<keyof CaseTexts, "tags">;

interface Bound {
  bind: (name: TextName) => { name: string; value: string; onChange: (event: ChangeEvent<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>) => void };
  error: (name: string) => string | undefined;
}

const AREAS: { name: TextName; max: number; rows: number }[] = [
  { name: "preconditions", max: 2000, rows: 2 },
  { name: "inputs", max: 4000, rows: 2 },
  { name: "steps", max: 4000, rows: 4 },
  { name: "expectedResult", max: 2000, rows: 2 },
  { name: "postconditions", max: 2000, rows: 2 },
  { name: "environment", max: 1000, rows: 2 },
];

/** The fields that a case cannot be saved without. */
export function RequiredTexts({ form }: { form: Bound }) {
  return (
    <>
      <Field label={t("col.title")} error={form.error("title")}>
        {(control) => <Input {...control} {...form.bind("title")} required maxLength={300} />}
      </Field>
      <Field label={t("tests.cases.purpose")} hint={t("tests.cases.purposeHelp")} error={form.error("purpose")}>
        {(control) => <Textarea {...control} {...form.bind("purpose")} required maxLength={2000} rows={3} />}
      </Field>
    </>
  );
}

export function OptionalTexts({ form, priorities }: { form: Bound; priorities: string[] }) {
  return (
    <>
      <Field label={t("tests.cases.summary")} hint={t("tests.cases.summaryHelp")} error={form.error("summary")} optional>
        {(control) => <Input {...control} {...form.bind("summary")} maxLength={100} />}
      </Field>
      <Field label={t("tests.cases.priority")} error={form.error("priority")} optional className="max-w-80">
        {(control) => (
          <Select {...control} {...form.bind("priority")} options={[{ value: "", label: t("common.noneValue") }, ...priorities.map((one) => ({ value: one, label: label("testCasePriority", one) }))]} />
        )}
      </Field>
    </>
  );
}

/** How the case is run and what comes out, folded until it is asked for; a refused one of them opens the fold. */
export function DetailTexts({ form }: { form: Bound }) {
  return (
    <Disclosure plain title={t("tests.cases.details")} open={AREAS.some((area) => form.error(area.name))}>
      <div className="grid gap-5">
        {AREAS.map((area) => (
          <Field key={area.name} label={t(`tests.cases.${area.name}`)} error={form.error(area.name)} optional>
            {(control) => <Textarea {...control} {...form.bind(area.name)} maxLength={area.max} rows={area.rows} />}
          </Field>
        ))}
      </div>
    </Disclosure>
  );
}
