// SPDX-License-Identifier: AGPL-3.0-or-later
import { type Dispatch, type SetStateAction, useState } from "react";
import { t } from "@/lib/i18n";
import { localName } from "@/lib/labels";
import { NoMatch } from "@/records/list";
import { Choice, Field, FieldGroup, Input, Select } from "@/ui/field";
import { Disclosure } from "@/ui/layout";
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

/** A choice of several codes: many of them are opened on request and found by name, so that the form is not screens long. */
function Many({ options, checked, name, title, onToggle }: { options: { value: string; label: string }[]; checked: string[]; name: string; title: string; onToggle: (code: string, on: boolean) => void }) {
  const [search, setSearch] = useState("");
  const many = options.length > 8;
  const query = search.trim().toLowerCase();
  const found = options.filter((option) => !query || option.label.toLowerCase().includes(query));
  const boxes = (
    <div className={many ? "grid grid-cols-1 gap-x-4 sm:grid-cols-2" : "grid grid-cols-2 gap-x-4"}>
      {found.map((option) => (
        <Choice
          key={option.value}
          className="min-w-0"
          label={
            <span className="line-clamp-1 break-all" title={option.label}>
              {option.label}
            </span>
          }
          name={name}
          value={option.value}
          checked={checked.includes(option.value)}
          onChange={(event) => onToggle(option.value, event.target.checked)}
        />
      ))}
    </div>
  );
  if (!many) return boxes;
  // closed, and without a scroll of its own: a box that scrolled inside a form that scrolls was two scrolls in one
  return (
    <Disclosure plain title={t("grants.filter.selected", checked.length)}>
      <div className="space-y-2">
        {/* a plain input: the search box of the lists is a form, and this is inside one already */}
        <Input
          type="search"
          aria-label={`${title} ${t("ui.findByName")}`}
          placeholder={t("ui.findByName")}
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          // Enter would send the form around the search
          onKeyDown={(event) => event.key === "Enter" && event.preventDefault()}
        />
        {found.length === 0 && <NoMatch onReset={() => setSearch("")} />}
        {boxes}
      </div>
    </Disclosure>
  );
}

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
          <Many options={options} checked={checked} name={key} title={title} onToggle={toggle} />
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
  // a long name of an attribute takes two lines, not a paragraph
  const one = (field: AttributeField) => (
    <div key={field.name} title={localName(field.def.nameKo, field.def.nameEn, field.name)} className="grid min-w-0 gap-4 [&_label]:line-clamp-2 [&_legend]:line-clamp-2">
      <Attribute field={field} {...props} />
    </div>
  );
  return groups
    .filter((group) => group.fields.length > 0)
    .map((group) => {
      // of the attributes of the project itself, what must be filled and what the product defines is in view; the others
      // wait, closed, so that the form is not screens long
      const front = group.fields.filter((field) => group !== groups[0] || field.def.required || field.def.system);
      const rest = group.fields.filter((field) => !front.includes(field));
      return (
        <FieldGroup key={group.legend} legend={group.legend} hint={group.hint} className="gap-4 border-t pt-4 [&>legend]:text-md [&>legend]:font-semibold">
          {front.map(one)}
          {rest.length > 0 && (
            // a value that the browser refuses can be shown only in an open part
            <div onInvalidCapture={(event) => event.currentTarget.querySelector("details")?.setAttribute("open", "")}>
              <Disclosure plain title={t("projects.attributes.more", rest.length)}>
                <div className="grid gap-4">{rest.map(one)}</div>
              </Disclosure>
            </div>
          )}
        </FieldGroup>
      );
    });
}
