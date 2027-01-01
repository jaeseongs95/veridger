// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName } from "@/lib/labels";
import { Choice, Field, FieldGroup, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Disclosure } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { codeKey, type CodesProps, type CommonCode, RELATION_KIND } from "./types";

const LEGEND = "gap-4 [&>legend]:text-md [&>legend]:font-semibold";

/** Adds a code to `group`, or changes `code` as it was when the dialog opened. */
export function CodeEditor({ code, group, onSaved }: { code: CommonCode | null; group: string; onSaved: () => void }) {
  const { groups, states, directions, attributeSlots, operationalGroups, codeAffectedProjects, codeVersions } = useProps<CodesProps>();
  const [opened] = useState(() => ({
    version: code ? String(codeVersions[codeKey(code)] ?? "") : "",
    affected: code ? (codeAffectedProjects[codeKey(code)] ?? 0) : 0,
  }));
  const [start] = useState(() => attributeSlots.map((slot) => code?.attributes[slot.column] ?? ""));
  const [attributes, setAttributes] = useState(start);
  const [reactivation, setReactivation] = useState(false);
  const [impact, setImpact] = useState(false);
  const reactivates = code?.state === "INACTIVE";

  const form = usePageForm(
    "/codes",
    {
      group: code?.group ?? group,
      code: code?.code ?? "",
      nameKo: code?.nameKo ?? "",
      nameEn: code?.nameEn ?? "",
      descriptionKo: code?.descriptionKo ?? "",
      descriptionEn: code?.descriptionEn ?? "",
      sortOrder: String(code?.sortOrder ?? ""),
      state: code?.state ?? "ACTIVE",
      direction: code?.group === RELATION_KIND ? code.direction : "",
    },
    {
      onSaved,
      edited: reactivation || impact || attributes.some((value, index) => value !== start[index]),
      // an unticked confirmation is not sent: the server takes any value as ticked
      send: (data) => ({
        ...data,
        version: opened.version,
        direction: data.group === RELATION_KIND ? data.direction : "",
        atrb: attributes,
        ...(reactivates && reactivation ? { confirmReactivation: "yes" } : {}),
        ...(impact ? { confirmImpact: "yes" } : {}),
      }),
    },
  );

  const selected = form.data.group;
  const operational = !!code && operationalGroups.includes(selected);
  const changed = attributeSlots.some(
    (slot, index) => !!slot.byGroup[selected] && (attributes[index] ?? "").trim() !== (code?.attributes[slot.column] ?? "").trim(),
  );
  const needsImpact = operational && (changed || !!form.error("confirmImpact"));

  // a column that the group gives a meaning is a field of its own; the others wait closed, unless one holds a value
  const slots = attributeSlots.map((slot, index) => ({ slot, index }));
  const meant = slots.filter(({ slot }) => !!slot.byGroup[selected]);
  const others = slots.filter(({ slot }) => !slot.byGroup[selected]);
  const attribute = ({ slot, index }: (typeof slots)[number]) => {
    const meaning = slot.byGroup[selected];
    const name = meaning
      ? `${localName(meaning.nameKo, meaning.nameEn)} (${label("attrFormat", meaning.format)})`
      : t("codes.attributes.other", index + 1);
    return (
      <Field key={slot.column} label={name} error={form.error(slot.column)}>
        {(control) => (
          <Input
            {...control}
            name="atrb"
            maxLength={200}
            value={attributes[index] ?? ""}
            onChange={(event) => setAttributes((before) => before.map((value, at) => (at === index ? event.target.value : value)))}
          />
        )}
      </Field>
    );
  };

  const text = (name: "nameKo" | "nameEn" | "descriptionKo" | "descriptionEn", key: string, max: number, required?: boolean) => (
    <Field label={t(key)} optional={!required} error={form.error(name)}>
      {(control) => <Input {...control} {...form.bind(name)} required={required} maxLength={max} />}
    </Field>
  );
  return (
    <Form form={form} save={t("codes.submit")}>
      <FieldGroup legend={t("codes.code")} className={LEGEND}>
        <Field label={t("codes.group")} error={form.error("group")}>
          {(control) => (
            <Select
              {...control}
              {...form.bind("group")}
              disabled={!!code}
              options={groups.map((one) => ({ value: one, label: label("codeGroup", one) }))}
            />
          )}
        </Field>
        <Field label={t("codes.code")} error={form.error("code")}>
          {(control) => <Input {...control} {...form.bind("code")} required readOnly={!!code} spellCheck={false} />}
        </Field>
        {text("nameKo", "codes.nameKo", 200, true)}
        {text("nameEn", "codes.nameEn", 200)}
        {text("descriptionKo", "codes.descriptionKo", 500)}
        {text("descriptionEn", "codes.descriptionEn", 500)}
      </FieldGroup>
      <FieldGroup legend={t("codes.display")} className={`${LEGEND} border-t pt-4`}>
        <Field label={t("common.state")} error={form.error("state")}>
          {(control) => (
            <Select
              {...control}
              {...form.bind("state")}
              options={states.map((state) => ({ value: state, label: label("codeState", state) }))}
            />
          )}
        </Field>
        <Field label={t("codes.sort")} optional error={form.error("sortOrder")}>
          {(control) => <Input {...control} {...form.bind("sortOrder")} type="number" inputMode="numeric" min={0} max={100000} />}
        </Field>
        {selected === RELATION_KIND && (
          <Field label={t("codes.direction")} hint={t("codes.direction.help")} error={form.error("direction")}>
            {(control) => (
              <Select
                {...control}
                {...form.bind("direction")}
                options={[
                  { value: "", label: t("codes.direction.keep") },
                  ...directions.map((one) => ({ value: one, label: label("codeDirection", one) })),
                ]}
              />
            )}
          </Field>
        )}
        {reactivates && (
          <div>
            <Choice
              name="confirmReactivation"
              label={t("codes.confirmReactivation")}
              checked={reactivation}
              onChange={(event) => setReactivation(event.target.checked)}
              error={form.error("confirmReactivation")}
            />
          </div>
        )}
      </FieldGroup>
      <FieldGroup legend={t("codes.attributes")} hint={t("codes.attributes.hint")} className={`${LEGEND} border-t pt-4`}>
        {operational && <p className="text-sm text-muted">{t("codes.affectedProjectsNotice", opened.affected)}</p>}
        {meant.map(attribute)}
        {others.length > 0 && (
          <Disclosure
            key={selected}
            plain
            title={t("codes.attributes.more", others.length)}
            open={others.some(({ slot }) => !!code?.attributes[slot.column] || !!form.error(slot.column))}
          >
            <div className="space-y-4">{others.map(attribute)}</div>
          </Disclosure>
        )}
        {needsImpact && (
          <Notice tone="warn" title={t("codes.impactSummary", opened.affected)}>
            <Choice
              name="confirmImpact"
              label={t("codes.confirmImpact")}
              required
              checked={impact}
              onChange={(event) => setImpact(event.target.checked)}
              error={form.error("confirmImpact")}
            />
          </Notice>
        )}
      </FieldGroup>
    </Form>
  );
}
