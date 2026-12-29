// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName } from "@/lib/labels";
import { Field, FieldGroup, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import type { AttributeDef } from "./types";

export interface AttributesProps {
  definitions: AttributeDef[];
  flags: AttributeDef[];
  types: string[];
  groups: string[];
  states: string[];
  attrForm?: object | null;
}

const LEGEND = "gap-4 [&>legend]:text-md [&>legend]:font-semibold";

/** Adds a definition, or changes `definition` as it was when the dialog opened. */
export function DefinitionForm({ definition, onSaved }: { definition: AttributeDef | null; onSaved: () => void }) {
  const { flags, types, groups, states } = useProps<AttributesProps>();
  const system = definition?.system ?? false;
  const form = usePageForm(
    "/project-attributes",
    {
      name: definition?.name ?? "",
      nameKo: definition?.nameKo ?? "",
      nameEn: definition?.nameEn ?? "",
      type: definition?.type ?? "TEXT",
      codeGroup: definition?.codeGroup ?? "",
      multi: String(definition?.multi ?? false),
      main: String(definition?.marksMainCode ?? false),
      required: String(definition?.required ?? false),
      maxCount: String(definition?.maxCount ?? ""),
      defaultValue: definition?.defaultValue ?? "",
      showWhen: definition?.showWhen ?? "",
      sortOrder: String(definition?.sortOrder ?? ""),
      state: definition?.state ?? "ACTIVE",
    },
    { onSaved, hidden: { version: definition ? String(definition.version) : "" } },
  );
  const yesNo = [
    { value: "false", label: t("projects.attributes.no") },
    { value: "true", label: t("projects.attributes.yes") },
  ];
  const select = (name: "type" | "codeGroup" | "multi" | "main" | "required" | "showWhen" | "state", text: string, options: { value: string; label: string }[], disabled?: boolean) => (
    <Field label={text} error={form.error(name)}>
      {(control) => <Select {...control} {...form.bind(name)} options={options} disabled={disabled} />}
    </Field>
  );
  return (
    <Form form={form} save={t("attrs.submit")}>
      <FieldGroup legend={t("attrs.label")} className={LEGEND}>
        <Field label={t("attrs.name")} hint={t("attrs.name.help")} error={form.error("name")}>
          {(control) => <Input {...control} {...form.bind("name")} required maxLength={30} readOnly={!!definition} className={definition ? "bg-sunken! text-muted!" : undefined} />}
        </Field>
        <Field label={t("attrs.nameKo")} error={form.error("nameKo")}>
          {(control) => <Input {...control} {...form.bind("nameKo")} required maxLength={200} />}
        </Field>
        <Field label={t("attrs.nameEn")} error={form.error("nameEn")}>
          {(control) => <Input {...control} {...form.bind("nameEn")} maxLength={200} />}
        </Field>
      </FieldGroup>
      <FieldGroup legend={t("attrs.type")} className={`${LEGEND} border-t pt-4`}>
        {select("type", t("attrs.type"), types.map((type) => ({ value: type, label: label("attrFormat", type) })), system)}
        {select("codeGroup", t("attrs.codeGroup"), [{ value: "", label: t("common.noneValue") }, ...groups.map((group) => ({ value: group, label: label("codeGroup", group) }))], system)}
        {select("multi", t("attrs.multiLabel"), yesNo)}
        <Field label={t("attrs.maxCount")} error={form.error("maxCount")}>
          {(control) => <Input {...control} {...form.bind("maxCount")} type="number" inputMode="numeric" min={1} />}
        </Field>
        {select("main", t("attrs.mainLabel"), yesNo)}
      </FieldGroup>
      <FieldGroup legend={t("attrs.rules")} className={`${LEGEND} border-t pt-4`}>
        {select("required", t("attrs.requiredLabel"), yesNo)}
        <Field label={t("attrs.default")} error={form.error("defaultValue")}>
          {(control) => <Input {...control} {...form.bind("defaultValue")} maxLength={200} />}
        </Field>
        {select("showWhen", t("attrs.showWhen"), [
          { value: "", label: t("attrs.showWhen.always") },
          ...flags.map((flag) => ({ value: flag.name, label: `${localName(flag.nameKo, flag.nameEn, flag.name)} = ${t("common.yes")}` })),
        ])}
        <Field label={t("attrs.sort")}>{(control) => <Input {...control} {...form.bind("sortOrder")} type="number" inputMode="numeric" min={0} max={100000} />}</Field>
        {select("state", t("common.state"), states.map((state) => ({ value: state, label: label("codeState", state) })))}
      </FieldGroup>
    </Form>
  );
}
