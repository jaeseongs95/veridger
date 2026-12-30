// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Field, FieldGroup, Input, Select, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Notice } from "@/ui/status";
import { AttributeFields } from "./attributes";
import type { Project, ProjectsProps } from "./types";
import { attributeData, type AttributeValues, attributeValues, storedAttributes } from "./values";

const LEGEND = "gap-4 [&>legend]:text-md [&>legend]:font-semibold";

/** Whether the attributes differ from those the form started with; the order in which boxes were ticked says nothing. */
const differs = (now: AttributeValues, start: AttributeValues) => {
  const read = (values: AttributeValues) => JSON.stringify(Object.entries(values).map(([name, value]): [string, string | string[]] => [name, Array.isArray(value) ? value.toSorted((a, b) => a.localeCompare(b)) : value]).sort(([a], [b]) => a.localeCompare(b)));
  return read(now) !== read(start);
};

export function AddProjectForm({ onSaved }: { onSaved: () => void }) {
  const { attributeFields, minWorkRuleHookVersion } = useProps<ProjectsProps>();
  const [start] = useState(() => attributeValues(attributeFields, {}));
  const [attributes, setAttributes] = useState(start);
  const form = usePageForm(
    "/projects",
    { id: "", code: "", displayName: "", title: "" },
    { onSaved, edited: differs(attributes, start), send: (data) => ({ ...data, ...attributeData(attributeFields, attributes, true) }) },
  );
  return (
    <Form form={form} save={t("projects.submit")}>
      <FieldGroup legend={t("projects.group.basic")} className={LEGEND}>
        <Field label={t("projects.id.label")} hint={t("projects.id.hint")} error={form.error("id")}>
          {(control) => <Input {...control} {...form.bind("id")} required maxLength={64} spellCheck={false} />}
        </Field>
        <Field label={t("projects.code.label")} hint={t("projects.code.hint")} error={form.error("code")}>
          {(control) => <Input {...control} {...form.bind("code")} required maxLength={32} spellCheck={false} />}
        </Field>
        <Field label={t("projects.name")} error={form.error("displayName")}>
          {(control) => <Input {...control} {...form.bind("displayName")} required maxLength={200} />}
        </Field>
        <Field label={t("projects.description")} error={form.error("title")}>
          {(control) => <Input {...control} {...form.bind("title")} required maxLength={200} />}
        </Field>
      </FieldGroup>
      <AttributeFields fields={attributeFields} values={attributes} onChange={setAttributes} rules={{ verifyRequired: true, unacked: 0, minHook: minWorkRuleHookVersion }} />
    </Form>
  );
}

/** `project` is the row as it was when the dialog opened, so a form that is outdated stays refused until the page is loaded anew. */
export function EditProjectForm({ project, onSaved }: { project: Project; onSaved: () => void }) {
  const { attributeFields, projectAttrJson, projectUnackedCounts, verificationOff, minWorkRuleHookVersion } = useProps<ProjectsProps>();
  const [stored] = useState(() => storedAttributes(projectAttrJson[project.id]));
  const [start] = useState<AttributeValues>(() => (stored ? attributeValues(attributeFields, stored) : {}));
  const [attributes, setAttributes] = useState(start);
  const [version] = useState(project.version);
  const verifyRequired = !verificationOff.includes(project.id);
  const form = usePageForm(
    "/projects/edit",
    { displayName: project.displayName, title: project.title, active: String(project.active) },
    { onSaved, edited: differs(attributes, start), send: (data) => ({ id: project.id, version, ...data, ...attributeData(attributeFields, attributes, verifyRequired) }) },
  );
  return (
    <Form form={form} save={t("common.save")} blocked={!stored}>
      {!stored && (
        <Notice tone="bad" alert>
          {t("form.storedUnreadable")}
        </Notice>
      )}
      <FieldGroup legend={t("projects.group.basic")} className={LEGEND}>
        <Field label={t("projects.name")} error={form.error("displayName")}>
          {(control) => <Input {...control} {...form.bind("displayName")} required maxLength={200} />}
        </Field>
        <Field label={t("projects.description")} error={form.error("title")}>
          {(control) => <Textarea {...control} {...form.bind("title")} required maxLength={200} rows={3} />}
        </Field>
        <Field label={t("projects.status")}>
          {(control) => (
            <Select
              {...control}
              {...form.bind("active")}
              options={[
                { value: "true", label: t("projects.active") },
                { value: "false", label: t("projects.inactive") },
              ]}
            />
          )}
        </Field>
      </FieldGroup>
      {stored && (
        <AttributeFields
          fields={attributeFields}
          values={attributes}
          onChange={setAttributes}
          rules={{ verifyRequired, unacked: projectUnackedCounts[project.id] ?? 0, minHook: minWorkRuleHookVersion }}
        />
      )}
    </Form>
  );
}
