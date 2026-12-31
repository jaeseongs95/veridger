// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Field, FieldGroup, Input } from "@/ui/field";
import { Form, LeaveButton, usePageForm } from "@/ui/form";
import { type GrantPreset, type GrantsProps } from "./model";
import { ScopePicker } from "./scope-picker";

const DAYS = [
  { days: "7", key: "grants.expiry.7d" },
  { days: "30", key: "grants.expiry.30d" },
  { days: "90", key: "grants.expiry.90d" },
  { days: "", key: "grants.expiry.never" },
];

/** Creates a preset, with the permissions that are already chosen, or edits one. */
export function PresetForm({
  preset,
  chosen = [],
  onDone,
  onCancel,
}: {
  preset?: GrantPreset;
  chosen?: string[];
  onDone: () => void;
  onCancel: () => void;
}) {
  const props = useProps<GrantsProps>();
  const form = usePageForm(
    preset ? "/grants/presets/edit" : "/grants/presets",
    {
      name: preset?.name ?? "",
      description: preset?.description ?? "",
      defaultExpiryDays: preset?.defaultExpiryDays?.toString() ?? "",
      scopes: preset ? preset.scopes : chosen,
    },
    { onSaved: onDone, hidden: { presetId: preset?.id ?? "", version: preset?.version.toString() ?? "", returnTo: props.returnTo } },
  );
  return (
    <Form form={form} save={t(preset ? "grants.presets.submit.edit" : "grants.presets.submit.add")} extra={<LeaveButton then={onCancel} />}>
      <Field label={t("grants.presets.field.name")} error={form.error("presetName")}>
        {(control) => (
          <Input {...control} {...form.bind("name")} required maxLength={80} placeholder={t("grants.presets.field.namePlaceholder")} />
        )}
      </Field>
      <Field label={t("grants.presets.field.description")} error={form.error("presetDescription")}>
        {(control) => (
          <Input
            {...control}
            {...form.bind("description")}
            maxLength={240}
            placeholder={t("grants.presets.field.descriptionPlaceholder")}
          />
        )}
      </Field>
      <div className="grid gap-2">
        <Field
          label={t("grants.presets.field.defaultExpiryDays")}
          hint={t("grants.presets.field.defaultExpiryHint")}
          error={form.error("presetExpiryDays")}
        >
          {(control) => <Input {...control} {...form.bind("defaultExpiryDays")} type="number" inputMode="numeric" min={1} step={1} />}
        </Field>
        <div className="flex flex-wrap gap-2">
          {DAYS.map((one) => (
            <Button key={one.key} onClick={() => form.set("defaultExpiryDays", one.days)}>
              {t(one.key)}
            </Button>
          ))}
        </div>
      </div>
      <FieldGroup className="grid-cols-[minmax(0,1fr)] gap-2" legend={t("grants.presets.field.scopes")} error={form.error("presetScopes")}>
        <ScopePicker
          scopes={props.scopes}
          provided={props.providedPresets}
          presets={props.presets}
          value={form.data.scopes}
          onChange={(scopes) => form.set("scopes", scopes)}
        />
      </FieldGroup>
    </Form>
  );
}
