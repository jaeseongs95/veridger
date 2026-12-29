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
  { name: "preconditions", max: 2000, rows: 4 },
  { name: "inputs", max: 4000, rows: 4 },
  { name: "steps", max: 4000, rows: 8 },
  { name: "expectedResult", max: 2000, rows: 4 },
  { name: "postconditions", max: 2000, rows: 4 },
  { name: "environment", max: 1000, rows: 3 },
];

/** A box as high as its text, up to half of the screen: a text is read whole while it is changed. */
const GROWS = "field-sizing-content min-h-20 max-h-[50dvh]";

/** The fields that a case cannot be saved without. Only what may be left out is marked, so these have no mark. */
export function RequiredTexts({ form }: { form: Bound }) {
  return (
    <>
      <Field label={t("col.title")} error={form.error("title")}>
        {/* a long title is read whole while it is changed; it stays one line of text */}
        {(control) => <Textarea {...control} {...form.bind("title")} required maxLength={300} rows={2} className={GROWS} onKeyDown={(event) => event.key === "Enter" && event.preventDefault()} />}
      </Field>
      <Field label={t("tests.cases.purpose")} hint={t("tests.cases.purposeHelp")} error={form.error("purpose")}>
        {(control) => <Textarea {...control} {...form.bind("purpose")} required maxLength={2000} rows={3} className={GROWS} />}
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
      <Field label={t("tests.cases.priority")} error={form.error("priority")} optional className="sm:max-w-80">
        {(control) => (
          <Select {...control} {...form.bind("priority")} options={[{ value: "", label: t("tests.cases.priorityNone") }, ...priorities.map((one) => ({ value: one, label: label("testCasePriority", one) }))]} />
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
            {(control) => <Textarea {...control} {...form.bind(area.name)} maxLength={area.max} rows={area.rows} className={GROWS} />}
          </Field>
        ))}
      </div>
    </Disclosure>
  );
}
