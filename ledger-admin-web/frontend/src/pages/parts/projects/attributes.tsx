// SPDX-License-Identifier: AGPL-3.0-or-later
import type { Dispatch, SetStateAction } from "react";
import { t } from "@/lib/i18n";
import { localName } from "@/lib/labels";
import { Choice, Field, FieldGroup, Input, Select } from "@/ui/field";
import { Notice } from "@/ui/status";
import type { AttributeField } from "./types";
import { type AttributeValues, mainName, valueName } from "./values";

interface Props {
  fields: AttributeField[];
  values: AttributeValues;
  onChange: Dispatch<SetStateAction<AttributeValues>>;
  rules: { verifyRequired: boolean; unacked: number; minHook: string };
}

const TEST_FLAG = "test_cases";
const RULES = "rules_enforce";

/** One attribute as the input its format asks for. */
function Attribute({ field, values, onChange, rules }: { field: AttributeField } & Omit<Props, "fields">) {
  const { name, def, control, codes } = field;
  const key = valueName(name);
  const title = localName(def.nameKo, def.nameEn, name);
  const value = values[key] ?? "";
  const set = (changed: AttributeValues) => onChange((before) => ({ ...before, ...changed }));
  const options = codes.map((code) => ({ value: code.code.value, label: localName(code.nameKo, code.nameEn, code.code.value) }));

  if (control === "checkboxes") {
    const checked = Array.isArray(value) ? value : [];
    const toggle = (code: string, on: boolean) => {
      const next: AttributeValues = { [key]: on ? [...checked, code] : checked.filter((one) => one !== code) };
      // a kind that suggests test cases turns them on; the owner can still turn them off
      if (on && field.suggestTests.includes(code)) next[valueName(TEST_FLAG)] = "Y";
      set(next);
    };
    return (
      <>
        <FieldGroup legend={title} className="gap-1">
          <div className="grid grid-cols-2 gap-x-4">
            {options.map((option) => (
              <Choice key={option.value} label={option.label} name={key} value={option.value} checked={checked.includes(option.value)} onChange={(event) => toggle(option.value, event.target.checked)} />
            ))}
          </div>
        </FieldGroup>
        {def.marksMainCode && (
          <Field label={`${title} · ${t("projects.attributes.main")}`}>
            {(props) => (
              <Select
                {...props}
                name={mainName(name)}
                value={String(values[mainName(name)] ?? "")}
                onChange={(event) => set({ [mainName(name)]: event.target.value })}
                options={[{ value: "", label: t("projects.attributes.mainFirst") }, ...options]}
              />
            )}
          </Field>
        )}
      </>
    );
  }

  const enforce = name === RULES;
  const selected = enforce && !rules.verifyRequired && value === "CHECK" ? "NONE" : String(value);
  const select =
    control === "flag"
      ? [
          { value: "Y", label: t("projects.attributes.yes") },
          { value: "N", label: t("projects.attributes.no") },
        ]
      : [{ value: "", label: t("projects.attributes.none") }, ...options];
  return (
    <>
      <Field label={title}>
        {(props) =>
          control === "flag" || control === "select" ? (
            <Select
              {...props}
              name={key}
              value={selected}
              onChange={(event) => set({ [key]: event.target.value })}
              options={enforce && !rules.verifyRequired ? select.filter((option) => option.value !== "CHECK") : select}
            />
          ) : (
            <Input {...props} name={key} type={control} value={String(value)} maxLength={control === "text" ? 1000 : undefined} onChange={(event) => set({ [key]: event.target.value })} />
          )
        }
      </Field>
      {enforce && (selected === "ACK" || selected === "CHECK" || !rules.verifyRequired) && (
        <Notice tone="info">
          <p>{t("projects.rulesEnforce.info", rules.minHook, String(rules.unacked))}</p>
          {!rules.verifyRequired && <p className="text-sm text-muted">{t("projects.rulesEnforce.checkRequiresVerify")}</p>}
        </Notice>
      )}
    </>
  );
}

/** The attributes of a project in groups of one meaning. An attribute that depends on a flag shows only while the flag is on. */
export function AttributeFields({ fields, ...props }: Props) {
  const shown = fields.filter((field) => !field.def.showWhen || props.values[valueName(field.def.showWhen)] === "Y" || !(valueName(field.def.showWhen) in props.values));
  const isTest = (field: AttributeField) => field.name === TEST_FLAG || field.def.showWhen === TEST_FLAG;
  const groups = [
    { legend: t("projects.attributes"), fields: shown.filter((field) => !isTest(field) && field.name !== RULES) },
    { legend: t("projects.quick.tests"), hint: t("projects.attributes.hint"), fields: shown.filter(isTest) },
    { legend: t("projects.quick.workRules"), fields: shown.filter((field) => field.name === RULES) },
  ];
  return groups
    .filter((group) => group.fields.length > 0)
    .map((group) => (
      <FieldGroup key={group.legend} legend={group.legend} hint={group.hint} className="gap-4 border-t pt-4 [&>legend]:text-md [&>legend]:font-semibold">
        {group.fields.map((field) => (
          <Attribute key={field.name} field={field} {...props} />
        ))}
      </FieldGroup>
    ));
}
